package no.nav.amt.lib.spring.boot.kafka

import org.springframework.context.SmartLifecycle
import java.time.Duration

/**
 * Felles lifecycle for Kafka outbox-prosessor i Spring.
 *
 * Klassen styrer oppstart/stopp av outbox-prosessoren med samme timeout-budsjett som
 * `spring.lifecycle.timeout-per-shutdown-phase`, og støtter eksplisitt destroy-flyt når
 * applikasjonsoppstart feiler før `SmartLifecycle.stop()` blir kalt.
 *
 * @param shutdownPhaseTimeout timeout for Spring sin shutdown-fase.
 * @param startProcessor funksjon som starter outbox-prosessoren.
 * @param closeProcessor funksjon som lukker outbox-prosessoren med timeout.
 * @param isTimeoutException funksjon som identifiserer timeout-feil fra underliggende implementasjon.
 * @param logInfo funksjon for info-logging.
 * @param logWarn funksjon for warning-logging.
 */
class KafkaOutboxLifecycleDelegate(
    shutdownPhaseTimeout: Duration,
    private val startProcessor: () -> Unit,
    private val closeProcessor: (Duration) -> Unit,
    private val isTimeoutException: (Exception) -> Boolean,
    private val logInfo: (String) -> Unit,
    private val logWarn: (String, Throwable) -> Unit,
) : SmartLifecycle {
    private var running = false
    private var lukkingForsokt = false
    private var fikkTimeoutVedStopp = false
    private val processorCloseTimeout: Duration = calculateKafkaOutboxShutdownTimeout(shutdownPhaseTimeout)

    override fun start() {
        if (running) return

        logInfo("Starting Kafka outbox processor...")
        startProcessor()
        running = true
    }

    override fun stop() {
        if (!running) return

        logInfo("Stopping Kafka outbox processor...")
        lukkingForsokt = true
        try {
            closeProcessor(processorCloseTimeout)
        } catch (e: Exception) {
            if (isTimeoutException(e)) {
                fikkTimeoutVedStopp = true
                logWarn("Outbox processor did not stop in time", e)
            }
            throw e
        } finally {
            running = false
        }
    }

    fun onDestroy() {
        if (lukkingForsokt && !fikkTimeoutVedStopp) return

        logInfo("Closing Kafka outbox processor during bean destroy")
        lukkingForsokt = true
        fikkTimeoutVedStopp = false
        try {
            closeProcessor(processorCloseTimeout)
        } catch (e: Exception) {
            if (isTimeoutException(e)) {
                logWarn("Outbox processor did not stop in time during bean destroy", e)
            }
            throw e
        }
    }

    override fun isRunning() = running
}
