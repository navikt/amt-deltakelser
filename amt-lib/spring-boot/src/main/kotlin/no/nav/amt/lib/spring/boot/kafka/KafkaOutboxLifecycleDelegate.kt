package no.nav.amt.lib.spring.boot.kafka

import org.springframework.context.SmartLifecycle
import java.time.Duration

/**
 * Felles lifecycle for Kafka outbox-prosessor i Spring.
 *
 * Klassen styrer oppstart/stopp av outbox-prosessoren med timeout-budsjett fra
 * `spring.lifecycle.timeout-per-shutdown-phase`, og støtter eksplisitt destroy-flyt når
 * applikasjonsoppstart feiler før `SmartLifecycle.stop()` blir kalt. Hvis stop() timeouter,
 * kan destroy gjøre ett ekstra avgrenset close-forsøk.
 *
 * @param shutdownPhaseTimeout timeout for Spring sin shutdown-fase.
 * @param startProcessor funksjon som starter outbox-prosessoren.
 * @param closeProcessor funksjon som lukker outbox-prosessoren med timeout.
 * @param isTimeoutException funksjon som identifiserer timeout-feil fra underliggende implementasjon.
 * @param logInfo funksjon for info-logging.
 * @param logWarn funksjon for warning-logging.
 * @param destroyRetryTimeout timeout for ett ekstra close-forsøk i destroy etter timeout i stop.
 */
class KafkaOutboxLifecycleDelegate(
    shutdownPhaseTimeout: Duration,
    private val startProcessor: () -> Unit,
    private val closeProcessor: (Duration) -> Unit,
    private val isTimeoutException: (Exception) -> Boolean,
    private val logInfo: (String) -> Unit,
    private val logWarn: (String, Throwable) -> Unit,
    private val destroyRetryTimeout: Duration = Duration.ofSeconds(5),
) : SmartLifecycle {
    /** Om prosessoren er startet i denne lifecycle-instansen. */
    private var running = false

    /** Om lukking allerede er forsøkt via stop() eller onDestroy(). */
    private var lukkingForsokt = false

    /** Om stop() fikk timeout og destroy derfor skal forsøke videre venting. */
    private var fikkTimeoutVedStopp = false

    /** Timeout brukt ved normal lukking i stop(). */
    private val processorCloseTimeout: Duration = calculateKafkaOutboxShutdownTimeout(shutdownPhaseTimeout)

    /** Starter outbox-prosessoren én gang og markerer lifecycle som kjørende. */
    override fun start() {
        if (running) return

        logInfo("Starting Kafka outbox processor...")
        startProcessor()
        running = true
    }

    /**
     * Starter normal nedstenging av prosessoren innen fasebudsjettet.
     *
     * Ved timeout logges warning og feilen kastes videre slik at caller kan håndtere utfallet.
     */
    override fun stop() {
        if (!running) return

        logInfo("Stopping Kafka outbox processor...")
        lukkVedStop()
    }

    /**
     * Kjører opprydding ved bean-destruksjon.
     *
     * Hvis stop() aldri ble kalt, eller stop() fikk timeout, forsøkes close på nytt
     * med et separat, avgrenset timeout-vindu.
     */
    fun onDestroy() {
        if (!skalLukkeVedDestroy()) return

        logInfo("Closing Kafka outbox processor during bean destroy")
        val timeout = if (fikkTimeoutVedStopp) destroyRetryTimeout else processorCloseTimeout
        lukkingForsokt = true
        fikkTimeoutVedStopp = false
        lukkMedTimeout(
            timeout = timeout,
            timeoutMelding = "Outbox processor did not stop in time during bean destroy",
        )
    }

    /** Returnerer om lifecycle anses som kjørende. */
    override fun isRunning() = running

    /** Utfører stop-flyt og markerer alltid lifecycle som stoppet etter forsøk. */
    private fun lukkVedStop() {
        lukkingForsokt = true
        try {
            lukkMedTimeout(
                timeout = processorCloseTimeout,
                timeoutMelding = "Outbox processor did not stop in time",
                vedTimeout = { fikkTimeoutVedStopp = true },
            )
        } finally {
            running = false
        }
    }

    /** Lukker prosessor med valgt timeout-vindu. */
    private fun lukkMedTimeout(
        timeout: Duration,
        timeoutMelding: String,
        vedTimeout: () -> Unit = {},
    ) {
        try {
            closeProcessor(timeout)
        } catch (e: Exception) {
            if (isTimeoutException(e)) {
                vedTimeout()
                logWarn(timeoutMelding, e)
            }
            throw e
        }
    }

    /** Angir om onDestroy() skal utføre close-forsøk. */
    private fun skalLukkeVedDestroy(): Boolean = !lukkingForsokt || fikkTimeoutVedStopp
}
