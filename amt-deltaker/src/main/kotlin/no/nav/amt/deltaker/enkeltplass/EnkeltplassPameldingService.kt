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
import no.nav.amt.deltaker.utils.DeltakerUtils.nyDeltakerStatus
import no.nav.amt.deltaker.veileder.InnsokService
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingDecoratedRequest
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.ktor.clients.kodeverk.OpplaringKategoriseringClient
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.utils.database.Database
import java.util.UUID

/**
 * Håndterer deling av utkast og direkte påmelding til enkeltplass.
 *
 * @param deltakerRepository lagrer oppdateringer til deltakeren
 * @param deltakerService henter deltakere og lagrer deltakerstatus
 * @param gjennomforingRepository lagrer arrangør på gjennomføringen
 * @param navEnhetService henter Nav-enheten som utfører endringen
 * @param navAnsattService henter Nav-ansatt som utfører endringen
 * @param enkeltplassLagringService lagrer vedtak, kategorisering og prisinformasjon
 * @param arrangorService henter arrangøren fra påmeldingen
 * @param opplaringKategoriseringClient henter kodeverket for tiltaket
 * @param deltakerProducerService publiserer den oppdaterte deltakeren
 * @param innsokService oppretter innsøk ved direkte påmelding
 * @param distribuerEndringService publiserer hendelser for utkastet
 * @param gjennomforingProducerService publiserer gjennomføringsrequest til Mulighetsrommet
 */
class EnkeltplassPameldingService(
    private val deltakerRepository: DeltakerRepository,
    private val deltakerService: DeltakerService,
    private val gjennomforingRepository: GjennomforingRepository,
    private val navEnhetService: NavEnhetService,
    private val navAnsattService: NavAnsattService,
    private val enkeltplassLagringService: EnkeltplassLagringService,
    private val arrangorService: ArrangorService,
    private val opplaringKategoriseringClient: OpplaringKategoriseringClient,
    private val deltakerProducerService: DeltakerProducerService,
    private val innsokService: InnsokService,
    private val distribuerEndringService: DistribuerEndringService,
    private val gjennomforingProducerService: GjennomforingProducerService,
) {
    /**
     * Lagrer utkastet med status UTKAST_TIL_PAMELDING for deling med innbygger.
     *
     * @param deltakerId deltakeren utkastet gjelder
     * @param decoratedRequest påmeldingsdata og Nav-ansatt og Nav-enhet som utfører endringen
     * @return den oppdaterte deltakeren med vedtaksinformasjon
     */
    suspend fun delUtkastMedInnbygger(
        deltakerId: UUID,
        decoratedRequest: EnkeltplassPameldingDecoratedRequest,
    ): Deltaker = lagreOgPubliser(
        deltakerId = deltakerId,
        decoratedRequest = decoratedRequest,
        nyStatus = DeltakerStatus.Type.UTKAST_TIL_PAMELDING,
    )

    /**
     * Melder deltakeren direkte på med status SOKT_INN og oppretter innsøk godkjent av Nav.
     *
     * @param deltakerId deltakeren som skal meldes på
     * @param decoratedRequest påmeldingsdata og Nav-ansatt og Nav-enhet som utfører endringen
     */
    suspend fun meldPaaDirekte(
        deltakerId: UUID,
        decoratedRequest: EnkeltplassPameldingDecoratedRequest,
    ) {
        lagreOgPubliser(
            deltakerId = deltakerId,
            decoratedRequest = decoratedRequest,
            nyStatus = DeltakerStatus.Type.SOKT_INN,
        )
    }

    /**
     * Henter eksterne opplysninger før statusendring, lagring og publisering utføres i én transaksjon.
     * Brukes bare ved deling av utkast og direkte påmelding.
     *
     * @param deltakerId deltakeren som skal oppdateres
     * @param decoratedRequest påmeldingsdata og Nav-ansatt og Nav-enhet som utfører endringen
     * @param nyStatus UTKAST_TIL_PAMELDING ved deling eller SOKT_INN ved direkte påmelding
     * @return den oppdaterte deltakeren med vedtaksinformasjon
     */
    private suspend fun lagreOgPubliser(
        deltakerId: UUID,
        decoratedRequest: EnkeltplassPameldingDecoratedRequest,
        nyStatus: DeltakerStatus.Type,
    ): Deltaker {
        val deltaker = deltakerService.getOrThrow(deltakerId)
        val gjennomforing = deltaker.gjennomforing
        val request = decoratedRequest.wrappedRequest

        require(gjennomforing.gjennomforingstype == GjennomforingType.Enkeltplass) {
            "Kan ikke opprette gjennomforing hos Mulighetsrommet for " +
                "gjennomforingstype ${gjennomforing.gjennomforingstype} for deltaker $deltakerId"
        }
        require(deltaker.status.type == DeltakerStatus.Type.KLADD || deltaker.status.type == DeltakerStatus.Type.UTKAST_TIL_PAMELDING) {
            "Kan ikke opprette gjennomforing hos Mulighetsrommet fordi deltaker $deltakerId i ${deltaker.status.type}"
        }

        val arrangor = arrangorService.hentArrangor(request.arrangorUnderenhet)
        val navEnhet = navEnhetService.hentEllerOpprettNavEnhet(decoratedRequest.endretAvEnhet)
        val navAnsatt = navAnsattService.hentEllerOpprettNavAnsatt(decoratedRequest.endretAv)
        val kategoriseringForTiltak = opplaringKategoriseringClient.hentOpplaringKategorisering(gjennomforing.tiltakstype.tiltakskode)

        return Database.transaction {
            gjennomforingRepository.update(
                EnkeltplassGjennomforingUpdateDbo(
                    id = gjennomforing.id,
                    arrangorId = arrangor.id,
                ),
            )

            deltakerService.lagreDeltakerStatus(
                deltakerId = deltaker.id,
                nyDeltakerStatus = nyDeltakerStatus(type = nyStatus),
                erDeltakerSluttdatoEndret = deltaker.sluttdato != request.sluttdato,
            )

            deltakerRepository.updateEnkeltplass(
                lagDeltakerUpdateDbo(
                    deltaker = deltaker,
                    startdato = request.startdato,
                    sluttdato = request.sluttdato,
                    beskrivelse = request.beskrivelse,
                    dagerPerUke = request.dagerPerUke,
                ),
            )

            enkeltplassLagringService.lagreKategoriseringOgPrisinfo(
                gjennomforingId = gjennomforing.id,
                kodeverkValg = request.kodeverkValg,
                sertifiseringValg = request.sertifiseringValg,
                prisinformasjon = request.prisinformasjon,
                kategoriseringForTiltak = kategoriseringForTiltak,
            )

            val oppdatertDeltaker = deltakerService.getOrThrow(deltakerId)
            val deltakerMedVedtak = enkeltplassLagringService.lagreVedtakIkkeFattet(
                deltaker = oppdatertDeltaker,
                endretAv = navAnsatt,
                endretAvEnhet = navEnhet,
            )
            if (nyStatus == DeltakerStatus.Type.SOKT_INN) {
                innsokService.nyttInnsokUtkastGodkjentAvNav(deltakerMedVedtak, deltaker.status)
            }

            gjennomforingProducerService.produserGjennomforingUpsert(
                deltaker = deltakerMedVedtak,
                endretAvNavIdent = decoratedRequest.endretAv,
                endretAvEnhet = decoratedRequest.endretAvEnhet,
            )

            distribuerEndringService.produceHendelseForUtkast(
                deltaker = deltakerMedVedtak,
                navAnsatt = navAnsatt,
                enhet = navEnhet,
            ) { utkastDto ->
                when {
                    nyStatus == DeltakerStatus.Type.SOKT_INN -> HendelseType.NavGodkjennUtkast(utkastDto)
                    deltaker.status.type == DeltakerStatus.Type.KLADD -> HendelseType.OpprettUtkast(utkastDto)
                    else -> HendelseType.EndreUtkast(utkastDto)
                }
            }

            // Vi kan ikke dele deltakelse med eksterne før Valp kjenner til den.
            // Vi må dog dele internt for å opprette aktivitetskort
            // GjennomforingConsumer vil håndtere publisering for slike.
            val skalPubliseresEksternt = deltakerMedVedtak.gjennomforing.erDeltMedValp
            deltakerProducerService.produce(
                deltaker = deltakerMedVedtak,
                publiserTilDeltakerV1 = skalPubliseresEksternt,
                publiserTilDeltakerEksternV1 = skalPubliseresEksternt,
                publiserTilDeltakerV2 = true,
            )
            deltakerMedVedtak
        }
    }
}
