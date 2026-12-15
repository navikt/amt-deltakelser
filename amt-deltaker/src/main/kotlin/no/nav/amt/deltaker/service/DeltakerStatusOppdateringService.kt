package no.nav.amt.deltaker.service

import kotlinx.coroutines.CancellationException
import no.nav.amt.deltaker.extensions.tilVedtaksInformasjon
import no.nav.amt.deltaker.job.DeltakerProgresjonHandler
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.repository.DELTAKER_STATUS_UPDATE_BATCH_SIZE
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.utils.DeltakerUtils.nyDeltakerStatus
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.utils.database.Database
import org.slf4j.LoggerFactory
import java.time.LocalDateTime
import java.util.UUID

/**
 * Oppdaterer deltakere automatisk ved oppstart og avslutning.
 *
 * Bruker oppslags- og statuslagringstjenestene direkte for å unngå avhengighet til [DeltakerService].
 */
class DeltakerStatusOppdateringService(
    private val deltakerRepository: DeltakerRepository,
    private val deltakerOppslagService: DeltakerOppslagService,
    private val deltakerStatusLagringService: DeltakerStatusLagringService,
    private val deltakerProducerService: DeltakerProducerService,
    private val vedtakService: VedtakService,
    private val distribuerEndringService: DistribuerEndringService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Kjører statusoppdateringene i samme rekkefølge som [no.nav.amt.deltaker.job.StatusUpdateJob].
     */
    fun oppdaterDeltakerStatuser() {
        val deltakereSomFeiletVedSluttdato = oppdaterDeltakereHvorSluttdatoHarPassert()
        val deltakereSomFeiletVedAvsluttetDeltakerliste =
            oppdaterDeltakereSomDeltarPaAvsluttetDeltakerliste(deltakereSomFeiletVedSluttdato)

        oppdaterDeltakereSomSkalHaStatusDeltar(deltakereSomFeiletVedAvsluttetDeltakerliste)
    }

    fun oppdaterDeltakereHvorSluttdatoHarPassert(batchSize: Int = DELTAKER_STATUS_UPDATE_BATCH_SIZE): Set<UUID> {
        requireBatchSize(batchSize)
        val deltakereSomFeilet = mutableSetOf<UUID>()

        do {
            val deltakere = deltakerRepository.getDeltakereHvorSluttdatoHarPassert(
                ekskluderteDeltakerIder = deltakereSomFeilet,
                batchSize = batchSize,
            )
            oppdaterAvsluttendeStatus(deltakere, deltakereSomFeilet)
        } while (deltakere.size == batchSize)

        return deltakereSomFeilet
    }

    fun oppdaterDeltakereSomDeltarPaAvsluttetDeltakerliste(
        ekskluderteDeltakerIder: Set<UUID>,
        batchSize: Int = DELTAKER_STATUS_UPDATE_BATCH_SIZE,
    ): Set<UUID> {
        requireBatchSize(batchSize)
        val deltakereSomFeilet = ekskluderteDeltakerIder.toMutableSet()

        do {
            val deltakere = deltakerRepository.getDeltakereSomDeltarPaAvsluttetDeltakerliste(
                ekskluderteDeltakerIder = deltakereSomFeilet,
                batchSize = batchSize,
            )
            oppdaterAvsluttendeStatus(deltakere, deltakereSomFeilet)
        } while (deltakere.size == batchSize)

        return deltakereSomFeilet
    }

    internal fun oppdaterAvsluttendeStatus(
        deltakere: List<Deltaker>,
        deltakereSomFeilet: MutableSet<UUID>,
    ) {
        deltakere.forEach { deltaker ->
            try {
                Database.transaction {
                    DeltakerProgresjonHandler
                        .getAvsluttendeStatusUtfall(listOf(deltaker))
                        .forEach(::avsluttDeltaker)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                deltakereSomFeilet.add(deltaker.id)
                log.error("Feil ved avslutning av deltaker ${deltaker.id}", e)
            }
        }
    }

    fun oppdaterDeltakereSomSkalHaStatusDeltar(
        ekskluderteDeltakerIder: Set<UUID>,
        batchSize: Int = DELTAKER_STATUS_UPDATE_BATCH_SIZE,
    ) {
        requireBatchSize(batchSize)
        val deltakereSomFeilet = ekskluderteDeltakerIder.toMutableSet()
        var antallTotalt = 0
        var antallOppdatert = 0

        do {
            val deltakereMedStatusDeltar = deltakerRepository.skalHaStatusDeltar(
                ekskluderteDeltakerIder = deltakereSomFeilet,
                batchSize = batchSize,
            )

            deltakereMedStatusDeltar.forEach { deltaker ->
                try {
                    Database.transaction {
                        val nyStatus = nyDeltakerStatus(DeltakerStatus.Type.DELTAR)
                        val gjeldendeStatus = deltakerStatusLagringService.lagreDeltakerStatus(
                            deltakerId = deltaker.id,
                            nyDeltakerStatus = nyStatus,
                            erDeltakerSluttdatoEndret = true,
                        )

                        deltakerProducerService.produce(deltaker.copy(status = gjeldendeStatus))
                    }
                    antallOppdatert++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    deltakereSomFeilet.add(deltaker.id)
                    log.error("Feil ved oppdatering av deltaker ${deltaker.id} til DELTAR", e)
                }

                antallTotalt++
            }
        } while (deltakereMedStatusDeltar.size == batchSize)

        log.info("Endret status til DELTAR for $antallOppdatert av $antallTotalt")
    }

    /**
     * Beregner avsluttende statuser, oppdaterer eventuelle utkastvedtak og lagrer og publiserer deltakerne.
     * Starter ingen transaksjon. Kalleren eier transaksjonsgrensen, og feil kastes videre.
     *
     * @param deltakereSomSkalAvsluttes deltakerne som skal vurderes for avsluttende status
     */
    fun avsluttDeltakere(deltakereSomSkalAvsluttes: List<Deltaker>) {
        DeltakerProgresjonHandler
            .getAvsluttendeStatusUtfall(deltakereSomSkalAvsluttes)
            .forEach(::avsluttDeltaker)
    }

    fun avsluttDeltaker(deltakerMedAvsluttendeStatus: Deltaker) {
        val deltaker = oppdaterVedtakForAvbruttUtkast(deltakerMedAvsluttendeStatus)
        val nyStatus = deltaker.status.copy(gyldigFra = LocalDateTime.now())
        deltakerRepository.upsert(deltaker.copy(sistEndret = LocalDateTime.now()))
        deltakerStatusLagringService.lagreDeltakerStatus(
            deltakerId = deltaker.id,
            nyDeltakerStatus = nyStatus,
            erDeltakerSluttdatoEndret = true,
        )

        val deltakerFromDb = deltakerOppslagService.getOrThrow(deltaker.id)
        deltakerProducerService.produce(deltakerFromDb)
    }

    /**
     * Avbryter vedtak og oppretter systemhendelse bare for avbrutte utkast.
     *
     * @param deltaker deltakeren med beregnet avsluttende status
     * @return deltakeren med oppdatert vedtaksinformasjon, eller uendret deltaker
     */
    private fun oppdaterVedtakForAvbruttUtkast(deltaker: Deltaker) = if (deltaker.status.type == DeltakerStatus.Type.AVBRUTT_UTKAST) {
        val vedtak = vedtakService.avbrytVedtakVedAvsluttetDeltakerliste(deltaker)

        distribuerEndringService.hendelseFraSystem(deltaker) { HendelseType.AvbrytUtkast(it) }
        deltaker.copy(vedtaksinformasjon = vedtak.tilVedtaksInformasjon())
    } else {
        deltaker
    }

    private fun requireBatchSize(batchSize: Int) {
        require(batchSize > 0) { "batchSize must be greater than zero" }
    }
}
