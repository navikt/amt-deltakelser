package no.nav.amt.deltaker.service

import no.nav.amt.deltaker.enkeltplass.GjennomforingProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.service.DeltakerService.Companion.validerIkkeFeilregistrert
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringService
import no.nav.amt.internapi.deltaker.request.EndretOpplaringKategoriseringRequest
import no.nav.amt.internapi.deltaker.request.EndretPrisinfoRequest
import no.nav.amt.internapi.deltaker.request.EndringRequest
import no.nav.amt.internapi.deltaker.request.ReaktiverDeltakelseRequest
import no.nav.amt.internapi.deltaker.request.TilbakekaltPrisendringRequest
import no.nav.amt.lib.ktor.clients.kodeverk.OpplaringKategoriseringClient
import no.nav.amt.lib.utils.unleash.CommonUnleashToggle
import java.util.UUID

class VeilederEndringService(
    private val deltakerService: DeltakerService,
    private val deltakerRepository: DeltakerRepository,
    private val deltakerEndringService: DeltakerEndringService,
    private val deltakerEndringBeregner: DeltakerEndringBeregner,
    private val navAnsattService: NavAnsattService,
    private val unleashToggle: CommonUnleashToggle,
    private val gjennomforingProducerService: GjennomforingProducerService,
    private val opplaringKategoriseringClient: OpplaringKategoriseringClient,
) {
    /**
     * Behandler en endrings-request fra veileder og persisterer resultatet.
     *
     * Flyten er:
     * 1. Validerer at deltakeren kan endres ([validerIkkeFeilregistrert], unleash-toggle, aktiv oppfølging)
     * 2. Beregner endringsresultatet via [DeltakerEndringBeregner.beregn], og returnerer tidlig hvis flyten skal stoppe
     * 3. Henter Nav-ansatt og eventuell opplæringskategorisering utenfor db-transaksjonen (suspend-kall)
     * 4. Persisterer endringen og produserer Kafka-melding via [DeltakerService.upsertAndProduceDeltaker]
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

        val updateResult = deltakerEndringBeregner.beregn(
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
            deltaker = updateResult.deltaker,
            erDeltakerSluttdatoEndret = eksisterendeDeltaker.sluttdato != updateResult.deltaker.sluttdato,
            nesteStatus = updateResult.nesteStatus,
            beforeUpsert = { deltaker ->

                // årsaken til when-uttrykket her er at prisendringer må påføres prisinformasjonId
                val endringsRequestForUpsert = when (endringRequest) {
                    is EndretOpplaringKategoriseringRequest -> {
                        gjennomforingProducerService.lagreOgProduserEnkeltplassEndreInnhold(
                            gjennomforingId = deltaker.gjennomforing.id,
                            kodeverkValg = endringRequest.kodeverkValg(),
                            sertifiseringValg = endringRequest.sertifiseringValg,
                            kategoriseringForTiltak = kategoriseringForTiltak ?: error("Kodeverk mangler"),
                            endretAvNavIdent = navAnsatt.navIdent,
                        )

                        endringRequest
                    }

                    is EndretPrisinfoRequest -> {
                        val prisinformasjonId = gjennomforingProducerService.lagreOgProduserPrisinfoEndring(
                            gjennomforingId = deltaker.gjennomforing.id,
                            prisinfo = endringRequest.prisinfo,
                            begrunnelse = requireNotNull(endringRequest.begrunnelse) {
                                "${endringRequest::class.simpleName} krever begrunnelse for deltaker ${deltaker.id}"
                            },
                            endretAvNavIdent = endringRequest.endretAv,
                            deltakerStatus = deltaker.status.type,
                        )

                        endringRequest.copy(prisinformasjonId = prisinformasjonId)
                    }

                    is TilbakekaltPrisendringRequest -> {
                        val prisinformasjonId = gjennomforingProducerService.produserTilbakekallPrisendring(
                            deltakerId = deltaker.id,
                            endretAvNavIdent = endringRequest.endretAv,
                        )

                        endringRequest.copy(prisinformasjonId = prisinformasjonId)
                    }

                    else -> endringRequest
                }

                deltakerEndringService.upsertEndring(
                    endringRequest = endringsRequestForUpsert,
                    endringResultat = updateResult,
                    endretAvNavAnsatt = navAnsatt,
                )

                deltaker
            },
            afterUpsert = {
                when (endringRequest) {
                    is ReaktiverDeltakelseRequest -> slettKladdIfExists(updateResult.deltaker)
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
