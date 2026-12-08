package no.nav.amt.deltaker.service

import no.nav.amt.deltaker.extensions.getForslagId
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.repository.OpplaringKategoriseringRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringService
import no.nav.amt.deltaker.veileder.endring.VellykketEndring
import no.nav.amt.deltaker.veileder.endring.extensions.anvendPaaDeltaker
import no.nav.amt.deltaker.veileder.endring.extensions.validerGyldigFra
import no.nav.amt.internapi.deltaker.request.EndretOpplaringKategoriseringRequest
import no.nav.amt.internapi.deltaker.request.EndretPrisinfoRequest
import no.nav.amt.internapi.deltaker.request.EndringRequest
import no.nav.amt.internapi.deltaker.request.TilbakekaltPrisendringRequest
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengder
import org.slf4j.LoggerFactory

class DeltakerEndringBeregner(
    private val deltakerEndringService: DeltakerEndringService,
    private val deltakerHistorikkService: DeltakerHistorikkService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Beregner resultatet av en endringsrequest mot eksisterende deltaker.
     *
     * For requests som endrer gjennomføringen direkte ([EndretOpplaringKategoriseringRequest],
     * [EndretPrisinfoRequest]) returneres `null` hvis requesten ikke endrer noe.
     * [TilbakekaltPrisendringRequest] endrer ikke deltakerobjektet direkte, men skal fortsatt
     * gi historikk og melding, derfor returneres uendret deltaker som vellykket endring.
     * For kategorisering der kun kodeverk-valg er endret (men ikke beskrivelse), fortsetter
     * flyten med uendret deltaker slik at beforeUpsert lagrer de nye valgene.
     *
     * For øvrige endringstyper anvendes endringen på deltakeren. Hvis deltakeren er uendret
     * og forespørselen inneholder en forslag-ID, godkjennes forslaget uten å oppdatere deltaker.
     * Metoden har dermed sideeffekter og er ikke en ren beregning.
     *
     * @param endringRequest requesten som beskriver ønsket endring
     * @param eksisterendeDeltaker deltakerens nåværende tilstand
     * @return [VellykketEndring] med beregnet deltaker, eller null hvis flyten skal stoppe
     * @throws IllegalArgumentException hvis gyldigFra for deltakelsesmengden er utenfor deltakerens datointervall
     */
    fun beregn(
        endringRequest: EndringRequest,
        eksisterendeDeltaker: Deltaker,
    ): VellykketEndring? {
        when (vurderGjennomforingsendring(endringRequest, eksisterendeDeltaker)) {
            VidereBehandling.INGEN -> return null
            VidereBehandling.FORTSETT_MED_UENDRET_DELTAKER -> return VellykketEndring(eksisterendeDeltaker)
            VidereBehandling.BEREGN_DELTAKERENDRING -> Unit
        }

        val endring = deltakerEndringService.opprettModellFraRequest(
            endringRequest = endringRequest,
            deltaker = eksisterendeDeltaker,
        )

        // Valider gyldigFra utenfor runCatching slik at ugyldige datoer gir 400 Bad Request
        if (endring is DeltakerEndring.Endring.EndreDeltakelsesmengde) {
            endring.validerGyldigFra(eksisterendeDeltaker)
        }

        val updateResult = endring.anvendPaaDeltaker(
            deltaker = eksisterendeDeltaker,
            getDeltakelsemengder = { deltakerId -> deltakerHistorikkService.getForDeltaker(deltakerId).toDeltakelsesmengder() },
        ) ?: run {
            log.warn(
                "Deltaker ${eksisterendeDeltaker.id} med ${endring.javaClass.simpleName} ikke endret, request skulle ikke blitt sendt",
            )

            // Hvis forslag er godkjent uten at det påvirker deltakertabellen
            endringRequest.getForslagId()?.let {
                deltakerEndringService.godkjennForslagForUendretDeltaker(endringRequest)
            }

            return null
        }

        log.info("Endret deltaker ${eksisterendeDeltaker.id} med ${endring.javaClass.simpleName}")
        return updateResult
    }

    /**
     * Avgjør om en gjennomføringsendring stopper flyten, fortsetter uten deltakerendring
     * eller krever videre beregning. Endrede valg og tilbakekall må lagres selv om deltakeren er uendret.
     */
    private fun vurderGjennomforingsendring(
        endringRequest: EndringRequest,
        eksisterendeDeltaker: Deltaker,
    ): VidereBehandling = when (endringRequest) {
        is EndretOpplaringKategoriseringRequest -> {
            val valgErUendret = OpplaringKategoriseringRepoAdapter.erUendretValg(
                gjennomforingId = eksisterendeDeltaker.gjennomforing.id,
                endringRequest = endringRequest,
            )
            val beskrivelseErUendret =
                eksisterendeDeltaker.deltakelsesinnhold?.getAnnetFritekstBeskrivelse() == endringRequest.beskrivelse

            when {
                valgErUendret && beskrivelseErUendret -> VidereBehandling.INGEN
                !valgErUendret && beskrivelseErUendret -> VidereBehandling.FORTSETT_MED_UENDRET_DELTAKER
                else -> VidereBehandling.BEREGN_DELTAKERENDRING
            }
        }

        is EndretPrisinfoRequest -> if (PrisinfoRepoAdapter.erUendretPrisinfo(
                gjennomforingId = eksisterendeDeltaker.gjennomforing.id,
                endringRequest = endringRequest,
            )
        ) {
            VidereBehandling.INGEN
        } else {
            VidereBehandling.BEREGN_DELTAKERENDRING
        }

        is TilbakekaltPrisendringRequest -> VidereBehandling.FORTSETT_MED_UENDRET_DELTAKER

        else -> VidereBehandling.BEREGN_DELTAKERENDRING
    }

    private enum class VidereBehandling {
        INGEN,
        FORTSETT_MED_UENDRET_DELTAKER,
        BEREGN_DELTAKERENDRING,
    }
}
