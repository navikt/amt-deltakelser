package no.nav.amt.deltaker.service

import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.service.DeltakerService.Companion.validerIkkeFeilregistrert
import no.nav.amt.internapi.deltaker.request.EndretOpplaringKategoriseringRequest
import no.nav.amt.internapi.deltaker.request.EndringRequest
import no.nav.amt.internapi.deltaker.request.ReaktiverDeltakelseRequest
import no.nav.amt.lib.ktor.clients.kodeverk.OpplaringKategoriseringClient
import no.nav.amt.lib.utils.unleash.CommonUnleashToggle
import java.util.UUID

class VeilederEndringService(
    private val deltakerService: DeltakerService,
    private val deltakerRepository: DeltakerRepository,
    private val deltakerEndringBeregner: DeltakerEndringBeregner,
    private val navAnsattService: NavAnsattService,
    private val unleashToggle: CommonUnleashToggle,
    private val veilederEndringLagringService: VeilederEndringLagringService,
    private val opplaringKategoriseringClient: OpplaringKategoriseringClient,
) {
    /**
     * Behandler en endrings-request fra veileder og persisterer resultatet.
     *
     * Flyten er:
     * 1. Validerer at deltakeren kan endres ([validerIkkeFeilregistrert], unleash-toggle, aktiv oppfølging)
     * 2. Beregner endringsresultatet via [DeltakerEndringBeregner.beregn], og returnerer tidlig hvis flyten skal stoppe
     * 3. Henter Nav-ansatt og eventuell opplæringskategorisering utenfor db-transaksjonen (suspend-kall)
     * 4. Lagrer endringen via [VeilederEndringLagringService] inne i transaksjonen til [DeltakerService.upsertAndProduceDeltaker]
     *
     * @param deltakerId id på deltakeren som skal endres
     * @param endringRequest requesten som beskriver ønsket endring
     * @return oppdatert [Deltaker], eller uendret deltaker hvis endringen ikke førte til noen diff
     */
    suspend fun upsertEndretDeltaker(
        deltakerId: UUID,
        endringRequest: EndringRequest,
    ): Deltaker {
        val eksisterendeDeltaker = deltakerService.getOrThrow(deltakerId)
        validerIkkeFeilregistrert(eksisterendeDeltaker)

        require(unleashToggle.erKometMasterForTiltakstype(eksisterendeDeltaker.gjennomforing.tiltakstype.tiltakskode)) {
            "Kan ikke utføre endring på deltaker $deltakerId på tiltakstype ${eksisterendeDeltaker.gjennomforing.tiltakstype.tiltakskode} som komet ikke eier"
        }

        require(eksisterendeDeltaker.navBruker.harAktivOppfolgingsperiode || endringRequest.kanIverksettesUtenAktivOppfolging()) {
            "Kan ikke utføre endring ${endringRequest.javaClass.simpleName} på deltaker $deltakerId uten aktiv oppfølgingsperiode"
        }

        val beregnetDeltakerEtterEndring = deltakerEndringBeregner.beregn(
            endringRequest = endringRequest,
            eksisterendeDeltaker = eksisterendeDeltaker,
        ) ?: return eksisterendeDeltaker

        // hent eller opprett Nav-ansatt før transaksjonen starter
        val navAnsatt = navAnsattService.hentEllerOpprettNavAnsatt(endringRequest.endretAv)

        // hentOpplaringKategorisering er suspend og må kjøres før db-transaksjon
        val kategoriseringForTiltak = if (endringRequest is EndretOpplaringKategoriseringRequest) {
            opplaringKategoriseringClient.hentOpplaringKategorisering(
                eksisterendeDeltaker.gjennomforing.tiltakstype.tiltakskode,
            )
        } else {
            null
        }

        return deltakerService.upsertAndProduceDeltaker(
            deltaker = beregnetDeltakerEtterEndring.deltaker,
            erDeltakerSluttdatoEndret = eksisterendeDeltaker.sluttdato != beregnetDeltakerEtterEndring.deltaker.sluttdato,
            nesteStatus = beregnetDeltakerEtterEndring.nesteStatus,
            beforeUpsert = { deltaker ->
                veilederEndringLagringService.lagreEndring(
                    deltaker = deltaker,
                    endringRequest = endringRequest,
                    endringResultat = beregnetDeltakerEtterEndring,
                    navAnsatt = navAnsatt,
                    kategoriseringForTiltak = kategoriseringForTiltak,
                )

                deltaker
            },
            afterUpsert = {
                when (endringRequest) {
                    is ReaktiverDeltakelseRequest -> slettKladdIfExists(beregnetDeltakerEtterEndring.deltaker)
                    else -> Unit
                }
            },
        )
    }

    private fun slettKladdIfExists(deltaker: Deltaker) {
        val kladd = deltakerRepository.getKladdForDeltakerliste(
            gjennomforingId = deltaker.gjennomforing.id,
            personident = deltaker.navBruker.personident,
        ) ?: return
        deltakerService.deleteDeltaker(kladd.id)
    }
}
