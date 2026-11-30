package no.nav.amt.deltaker.job

import io.ktor.util.Attributes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import no.nav.amt.deltaker.service.DeltakerProgresjonService
import no.nav.amt.lib.ktor.routing.isReadyKey
import no.nav.amt.lib.utils.leaderelection.LeaderElectionClient
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.temporal.ChronoUnit
import java.util.Timer
import kotlin.concurrent.fixedRateTimer

class StatusUpdateJob(
    private val leaderElection: LeaderElectionClient,
    private val attributes: Attributes,
    private val deltakerProgresjonService: DeltakerProgresjonService,
) {
    private val log: Logger = LoggerFactory.getLogger(javaClass)
    private val job = Job()
    private val scope = CoroutineScope(Dispatchers.IO + job)

    fun startJob(): Timer = fixedRateTimer(
        name = this.javaClass.simpleName,
        initialDelay = Duration.of(5, ChronoUnit.MINUTES).toMillis(),
        period = Duration.of(1, ChronoUnit.HOURS).toMillis(),
    ) {
        scope.launch {
            if (leaderElection.isLeader() && attributes.getOrNull(isReadyKey) == true) {
                try {
                    log.info("Kjører jobb for å oppdatere deltakerstatuser")
                    deltakerProgresjonService.oppdaterDeltakerStatuser()
                    log.info("Ferdig med å oppdatere deltakerstatuser")
                } catch (e: Exception) {
                    log.error("Noe gikk galt ved oppdatering av deltakerstatus", e)
                }
            }
        }
    }
}
