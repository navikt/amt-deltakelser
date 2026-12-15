package no.nav.amt.deltaker.navtiltakskoordinator

import no.nav.amt.deltaker.api.tiltakskoordinator.DeltakerOppdateringResult
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.deltaker.utils.DeltakerUtils.sjekkEndringUtfall
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.person.NavAnsatt
import no.nav.amt.lib.models.person.NavEnhet
import no.nav.amt.lib.models.tiltakskoordinator.EndringFraTiltakskoordinator
import java.time.LocalDateTime
import java.util.UUID

/**
 * Behandler endringen av én deltaker fra tiltakskoordinator.
 *
 * @param deltakerService lagrer deltakeren og avgrenser transaksjonen
 * @param endringFraTiltakskoordinatorRepository lagrer endringshistorikken
 * @param deltakerProducerService publiserer den oppdaterte deltakeren
 * @param distribuerEndringService publiserer hendelsen for endringen
 * @param vedtakService fatter vedtak ved tildeling av plass til deltakere med kilde Komet
 */
class TiltakskoordinatorEndringService(
    private val deltakerService: DeltakerService,
    private val endringFraTiltakskoordinatorRepository: EndringFraTiltakskoordinatorRepository,
    private val deltakerProducerService: DeltakerProducerService,
    private val distribuerEndringService: DistribuerEndringService,
    private val vedtakService: VedtakService,
) {
    /**
     * Beregner endringsutfallet og lagrer deltakeren, historikken og publikasjonene i samme transaksjon.
     *
     * Ugyldige endringer og feil returnert fra transaksjonen gir et feilresultat.
     * Oppslag, batchvalidering og låsesjekk utføres av [TiltakskoordinatorService] før dette kallet.
     *
     * @param deltaker deltakeren som skal endres
     * @param endringsType endringen tiltakskoordinator ønsker å utføre
     * @param endretAv Nav-ansatt som utfører endringen
     * @param endretAvEnhet Nav-enheten den ansatte tilhører
     * @return resultatet av oppdateringen for deltakeren
     * @throws IllegalStateException ved tildeling av plass når gjennomføringen mangler startdato
     */
    fun oppdaterDeltaker(
        deltaker: Deltaker,
        endringsType: EndringFraTiltakskoordinator.Endring,
        endretAv: NavAnsatt,
        endretAvEnhet: NavEnhet,
    ): DeltakerOppdateringResult {
        val endring = lagEndring(
            deltakerId = deltaker.id,
            endringsType = endringsType,
            endretAv = endretAv,
            endretAvEnhet = endretAvEnhet,
        )

        val deltakerToUpdate = sjekkEndringUtfall(deltaker, endring.endring).getOrElse { error ->
            return DeltakerOppdateringResult(deltaker.id, false, error)
        }

        val oppdatertDeltaker = lagreOgPubliser(
            deltaker = deltakerToUpdate,
            erDeltakerSluttdatoEndret = (deltaker.sluttdato != deltakerToUpdate.sluttdato),
            endring = endring,
            endretAv = endretAv,
            endretAvEnhet = endretAvEnhet,
        ).getOrElse { throwable ->
            return DeltakerOppdateringResult(
                deltakerId = deltaker.id,
                isSuccess = false,
                exception = throwable,
            )
        }

        return DeltakerOppdateringResult(
            deltakerId = oppdatertDeltaker.id,
            isSuccess = true,
            exception = null,
        )
    }

    /**
     * Oppretter endringsobjektet før utfallsberegningen og transaksjonen starter.
     *
     * @param deltakerId ID-en til deltakeren som skal endres
     * @param endringsType endringen tiltakskoordinator ønsker å utføre
     * @param endretAv Nav-ansatt som utfører endringen
     * @param endretAvEnhet Nav-enheten den ansatte tilhører
     * @return endringen med ny ID, tidspunkt og opplysninger om hvem som utfører den
     */
    private fun lagEndring(
        deltakerId: UUID,
        endringsType: EndringFraTiltakskoordinator.Endring,
        endretAv: NavAnsatt,
        endretAvEnhet: NavEnhet,
    ): EndringFraTiltakskoordinator = EndringFraTiltakskoordinator(
        id = UUID.randomUUID(),
        deltakerId = deltakerId,
        endring = endringsType,
        endretAv = endretAv.id,
        endretAvEnhet = endretAvEnhet.id,
        endret = LocalDateTime.now(),
    )

    /**
     * Lagrer deltakeren, historikken, eventuelt vedtak og publikasjonene i samme transaksjon.
     *
     * Vedtaksfatting og publisering bruker deltakeren som leses inn igjen etter lagringen.
     *
     * @param deltaker deltakeren med beregnet endring
     * @param erDeltakerSluttdatoEndret om endringen gir deltakeren en annen sluttdato
     * @param endring endringen som skal lagres i historikken og publiseres som hendelse
     * @param endretAv Nav-ansatt som utfører endringen
     * @param endretAvEnhet Nav-enheten den ansatte tilhører
     * @return innlest deltaker ved vellykket transaksjon, eller feil fra transaksjonen
     */
    private fun lagreOgPubliser(
        deltaker: Deltaker,
        erDeltakerSluttdatoEndret: Boolean,
        endring: EndringFraTiltakskoordinator,
        endretAv: NavAnsatt,
        endretAvEnhet: NavEnhet,
    ): Result<Deltaker> = deltakerService.transactionalDeltakerUpsert(
        deltaker = deltaker,
        erDeltakerSluttdatoEndret = erDeltakerSluttdatoEndret,
        afterDeltakerUpsert = { deltaker ->
            endringFraTiltakskoordinatorRepository.insert(listOf(endring))
            if (endring.endring is EndringFraTiltakskoordinator.TildelPlass && deltaker.kilde == Kilde.KOMET) {
                vedtakService.navFattVedtak(deltaker, endretAv, endretAvEnhet)
            }

            deltakerProducerService.produce(deltaker)
            distribuerEndringService.produserHendelseFraTiltaksansvarlig(
                deltaker = deltaker,
                navAnsatt = endretAv,
                navEnhet = endretAvEnhet,
                endringsType = endring.endring,
            )

            deltaker
        },
    )
}
