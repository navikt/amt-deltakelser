package no.nav.amt.deltaker.job

import io.ktor.util.Attributes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import no.nav.amt.deltaker.service.DeltakerStatusOppdateringService
import no.nav.amt.lib.ktor.routing.isReadyKey
import no.nav.amt.lib.utils.leaderelection.LeaderElectionClient
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Timer
import kotlin.concurrent.fixedRateTimer

class StatusUpdateJob(
    private val leaderElection: LeaderElectionClient,
    private val attributes: Attributes,
    private val deltakerStatusOppdateringService: DeltakerStatusOppdateringService,
) {
    private val log: Logger = LoggerFactory.getLogger(javaClass)
    private val job = Job()
    private val scope = CoroutineScope(Dispatchers.IO + job)

    fun startJob(): Timer = fixedRateTimer(
        name = this.javaClass.simpleName,
        startAt = Date.from(nesteKjoring().toInstant()),
        period = Duration.of(1, ChronoUnit.HOURS).toMillis(),
    ) {
        scope.launch {
            if (leaderElection.isLeader() && attributes.getOrNull(isReadyKey) == true) {
                try {
                    log.info("Kjører jobb for å oppdatere deltakerstatuser")
                    val deltakereSomFeiletVedSluttdato =
                        deltakerStatusOppdateringService.oppdaterDeltakereHvorSluttdatoHarPassert()
                    val deltakereSomFeiletVedAvsluttetDeltakerliste =
                        deltakerStatusOppdateringService.oppdaterDeltakereSomDeltarPaAvsluttetDeltakerliste(
                            deltakereSomFeiletVedSluttdato,
                        )

                    deltakerStatusOppdateringService.oppdaterDeltakereSomSkalHaStatusDeltar(
                        deltakereSomFeiletVedAvsluttetDeltakerliste,
                    )

                    log.info("Ferdig med å oppdatere deltakerstatuser")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.error("Noe gikk galt ved oppdatering av deltakerstatus", e)
                }
            }
        }
    }

    companion object {
        internal fun nesteKjoring(naa: ZonedDateTime = ZonedDateTime.now()): ZonedDateTime {
            val ettMinuttOverTimen = naa.truncatedTo(ChronoUnit.HOURS).plusMinutes(1)
            return if (ettMinuttOverTimen.isBefore(naa)) ettMinuttOverTimen.plusHours(1) else ettMinuttOverTimen
        }
    }
}
