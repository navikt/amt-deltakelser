package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.navenhet.NavEnhetService
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorService
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingDecoratedRequest
import no.nav.amt.internapi.enkeltplass.OppdaterEnkeltplassKladdRequest
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.ktor.clients.kodeverk.OpplaringKategoriseringClient
import no.nav.amt.lib.models.deltaker.Arrangor
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.utils.database.Database
import java.util.UUID

/**
 * Oppdaterer kladd og utkast for enkeltplass uten å endre deltakerstatus.
 *
 * @param deltakerRepository lagrer oppdateringer til deltakeren
 * @param deltakerService henter deltakeren før og etter oppdateringen
 * @param gjennomforingRepository lagrer arrangør på gjennomføringen
 * @param navEnhetService henter Nav-enheten som utfører endringen
 * @param navAnsattService henter Nav-ansatt som utfører endringen
 * @param enkeltplassLagringService lagrer vedtak, kategorisering og prisinformasjon
 * @param arrangorService henter arrangøren hvis den er endret
 * @param opplaringKategoriseringClient henter kodeverket for tiltaket
 * @param deltakerProducerService publiserer den oppdaterte deltakeren ved utkastendring
 * @param distribuerEndringService publiserer hendelse ved utkastendring
 */
class EnkeltplassOppdateringService(
    private val deltakerRepository: DeltakerRepository,
    private val deltakerService: DeltakerService,
    private val gjennomforingRepository: GjennomforingRepository,
    private val navEnhetService: NavEnhetService,
    private val navAnsattService: NavAnsattService,
    private val enkeltplassLagringService: EnkeltplassLagringService,
    private val arrangorService: ArrangorService,
    private val opplaringKategoriseringClient: OpplaringKategoriseringClient,
    private val deltakerProducerService: DeltakerProducerService,
    private val distribuerEndringService: DistribuerEndringService,
) {
    /**
     * Oppdaterer en deltaker med status KLADD uten å validere rekkefølgen på datoene.
     *
     * @param deltakerId deltakeren kladden gjelder
     * @param oppdaterKladdRequest feltene som skal oppdateres
     */
    suspend fun oppdaterKladd(
        deltakerId: UUID,
        oppdaterKladdRequest: OppdaterEnkeltplassKladdRequest,
    ) {
        // Deltakeren hentes for å få tak i ledeteksten fra tiltakstypen
        val deltaker = deltakerService.getOrThrow(deltakerId)

        require(deltaker.status.type == DeltakerStatus.Type.KLADD) {
            "Kladd oppdatering kan kun brukes på deltaker med status ${DeltakerStatus.Type.KLADD}. Deltaker med id $deltakerId har status ${deltaker.status.type}"
        }

        oppdaterKladdEllerUtkast(
            deltaker = deltaker,
            oppdaterKladdRequest = oppdaterKladdRequest,
            validerDatoer = false,
        )
    }

    /**
     * Oppdaterer utkast, vedtaksinformasjon og publiserer endringen uten å endre deltakerstatus.
     *
     * @param deltakerId deltakeren utkastet gjelder
     * @param decoratedRequest påmeldingsdata og Nav-ansatt og Nav-enhet som utfører endringen
     * @return den oppdaterte deltakeren med vedtaksinformasjon
     */
    suspend fun oppdaterUtkast(
        deltakerId: UUID,
        decoratedRequest: EnkeltplassPameldingDecoratedRequest,
    ): Deltaker {
        val deltaker = deltakerService.getOrThrow(deltakerId)

        require(deltaker.status.type == DeltakerStatus.Type.UTKAST_TIL_PAMELDING) {
            "Oppdatering av utkast kan kun benyttes for deltaker med status ${DeltakerStatus.Type.UTKAST_TIL_PAMELDING}. " +
                "Deltaker $deltakerId har status ${deltaker.status.type}"
        }

        val navEnhet = navEnhetService.hentEllerOpprettNavEnhet(decoratedRequest.endretAvEnhet)
        val navAnsatt = navAnsattService.hentEllerOpprettNavAnsatt(decoratedRequest.endretAv)

        return oppdaterKladdEllerUtkast(
            deltaker = deltaker,
            validerDatoer = true,
            oppdaterKladdRequest = with(decoratedRequest.wrappedRequest) {
                OppdaterEnkeltplassKladdRequest(
                    beskrivelse = beskrivelse,
                    prisinformasjon = prisinformasjon,
                    arrangorUnderenhet = arrangorUnderenhet,
                    startdato = startdato,
                    sluttdato = sluttdato,
                    kodeverkValg = kodeverkValg,
                    sertifiseringValg = sertifiseringValg,
                    dagerPerUke = dagerPerUke,
                )
            },
            afterUpdate = { oppdatertDeltaker ->
                // Gjør det mulig for Utkast-siden å vise riktig endringstidspunkt
                val oppdatertDeltakerMedVedtak = enkeltplassLagringService.lagreVedtakIkkeFattet(
                    deltaker = oppdatertDeltaker,
                    endretAv = navAnsatt,
                    endretAvEnhet = navEnhet,
                )
                distribuerEndringService.produceHendelseForUtkast(oppdatertDeltakerMedVedtak, navAnsatt, navEnhet) {
                    HendelseType.EndreUtkast(it)
                }

                deltakerProducerService.produce(oppdatertDeltakerMedVedtak)
                oppdatertDeltakerMedVedtak
            },
        )
    }

    /**
     * Henter arrangør og kodeverk før oppdateringen lagres i én transaksjon.
     *
     * @param deltaker deltakeren før oppdateringen
     * @param oppdaterKladdRequest feltene som skal oppdateres. Null dato beholder eksisterende dato.
     * @param validerDatoer om sluttdato skal valideres mot startdato
     * @param afterUpdate eventuell etterbehandling som kjøres inne i samme transaksjon
     * @return deltakeren etter lagring og eventuell etterbehandling
     */
    private suspend fun oppdaterKladdEllerUtkast(
        deltaker: Deltaker,
        oppdaterKladdRequest: OppdaterEnkeltplassKladdRequest,
        validerDatoer: Boolean,
        afterUpdate: ((Deltaker) -> Deltaker)? = null,
    ): Deltaker {
        require(deltaker.gjennomforing.erEnkeltplassOpplaring) {
            "oppdaterKladd/utkast kan kun brukes på enkeltplass-deltakere. Deltaker med id ${deltaker.id} har gjennomforingstype ${deltaker.gjennomforing.gjennomforingstype} og tiltakskode ${deltaker.gjennomforing.tiltakstype.tiltakskode}"
        }

        // Arrangøren oppdateres bare hvis den er endret i requesten
        val arrangor = oppdaterKladdRequest.arrangorUnderenhet?.let {
            hentArrangorHvisEndret(
                organisasjonsnummer = it,
                eksisterendeArrangor = deltaker.gjennomforing.arrangor,
            )
        }

        val kategoriseringResponse = opplaringKategoriseringClient.hentOpplaringKategorisering(
            deltaker.gjennomforing.tiltakstype.tiltakskode,
        )
        // Datoene er valgfrie ved utkastoppdatering og skal ikke nullstille allerede lagrede datoer.
        val startdato = oppdaterKladdRequest.startdato ?: deltaker.startdato
        val sluttdato = oppdaterKladdRequest.sluttdato ?: deltaker.sluttdato

        if (validerDatoer && startdato != null && sluttdato != null) {
            require(!sluttdato.isBefore(startdato)) { "Sluttdato kan ikke være før startdato" }
        }

        return Database.transaction {
            gjennomforingRepository.update(
                EnkeltplassGjennomforingUpdateDbo(
                    id = deltaker.gjennomforing.id,
                    arrangorId = arrangor?.id,
                ),
            )

            deltakerRepository.updateEnkeltplass(
                lagDeltakerUpdateDbo(
                    deltaker = deltaker,
                    startdato = startdato,
                    sluttdato = sluttdato,
                    beskrivelse = oppdaterKladdRequest.beskrivelse,
                    dagerPerUke = oppdaterKladdRequest.dagerPerUke,
                ),
            )

            enkeltplassLagringService.lagreKategoriseringOgPrisinfo(
                gjennomforingId = deltaker.gjennomforing.id,
                kodeverkValg = oppdaterKladdRequest.kodeverkValg,
                sertifiseringValg = oppdaterKladdRequest.sertifiseringValg,
                prisinformasjon = oppdaterKladdRequest.prisinformasjon,
                kategoriseringForTiltak = kategoriseringResponse,
            )

            val oppdatertDeltaker = deltakerService.getOrThrow(deltaker.id)
            afterUpdate?.invoke(oppdatertDeltaker) ?: oppdatertDeltaker
        }
    }

    /**
     * Gjenbruker eksisterende arrangør hvis organisasjonsnummeret er uendret.
     *
     * @param organisasjonsnummer arrangøren som er valgt i oppdateringen
     * @param eksisterendeArrangor arrangøren som allerede er knyttet til gjennomføringen, eller null
     * @return eksisterende arrangør eller arrangøren hentet fra [ArrangorService]
     */
    private suspend fun hentArrangorHvisEndret(
        organisasjonsnummer: String,
        eksisterendeArrangor: Arrangor?,
    ): Arrangor? = if (eksisterendeArrangor?.organisasjonsnummer == organisasjonsnummer) {
        eksisterendeArrangor
    } else {
        arrangorService.hentArrangor(organisasjonsnummer)
    }
}
