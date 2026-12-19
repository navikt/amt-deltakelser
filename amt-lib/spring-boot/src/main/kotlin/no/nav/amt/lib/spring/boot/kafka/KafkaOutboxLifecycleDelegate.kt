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
 * @param nowNanos monotont klokkegrunnlag for delt close-budsjett mellom stop og destroy.
 */
class KafkaOutboxLifecycleDelegate(
    shutdownPhaseTimeout: Duration,
    private val startProcessor: () -> Unit,
    private val closeProcessor: (Duration) -> Unit,
    private val isTimeoutException: (Exception) -> Boolean,
    private val logInfo: (String) -> Unit,
    private val logWarn: (String, Throwable) -> Unit,
    private val nowNanos: () -> Long = System::nanoTime,
) : SmartLifecycle {
    /** Om prosessoren er startet i denne lifecycle-instansen. */
    private var running = false

    /** Om lukking allerede er forsøkt via stop() eller onDestroy(). */
    private var lukkingForsokt = false

    /** Om stop() fikk timeout og destroy derfor skal forsøke videre venting. */
    private var fikkTimeoutVedStopp = false

    /** Konfigurert totalbudsjett for outbox-lukking i én shutdown-fase. */
    private val processorCloseTimeout: Duration = calculateKafkaOutboxShutdownTimeout(shutdownPhaseTimeout)

    /** Samme budsjett i nanosekunder for presis beregning av gjenstående tid. */
    private val processorCloseTimeoutNanos = processorCloseTimeout.toNanos()

    /** Absolutt deadline for delt close-budsjett mellom stop() og onDestroy(). */
    private var closeDeadlineNanos: Long? = null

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
     * med resterende tid fra samme budsjett.
     */
    fun onDestroy() {
        if (!skalLukkeVedDestroy()) return

        logInfo("Closing Kafka outbox processor during bean destroy")
        lukkingForsokt = true
        fikkTimeoutVedStopp = false
        lukkMedDeltBudsjett(timeoutMelding = "Outbox processor did not stop in time during bean destroy")
    }

    /** Returnerer om lifecycle anses som kjørende. */
    override fun isRunning() = running

    /**
     * Beregner timeout for neste close-kall innen ett delt budsjett.
     *
     * Første kall oppretter en deadline basert på `shutdownPhaseTimeout`.
     * Senere kall returnerer kun gjenstående tid frem til samme deadline.
     */
    private fun nesteCloseTimeout(): Duration {
        val now = nowNanos()
        val deadline = closeDeadlineNanos ?: (now + processorCloseTimeoutNanos).also { closeDeadlineNanos = it }
        val remainingNanos = (deadline - now).coerceAtLeast(0)
        return Duration.ofNanos(remainingNanos)
    }

    /** Utfører stop-flyt og markerer alltid lifecycle som stoppet etter forsøk. */
    private fun lukkVedStop() {
        lukkingForsokt = true
        try {
            lukkMedDeltBudsjett(
                timeoutMelding = "Outbox processor did not stop in time",
                vedTimeout = { fikkTimeoutVedStopp = true },
            )
        } finally {
            running = false
        }
    }

    /**
     * Lukker prosessor med delt tidsbudsjett.
     *
     * @param timeoutMelding melding som logges dersom feilen klassifiseres som timeout.
     * @param vedTimeout callback som kjøres når timeout oppdages.
     */
    private fun lukkMedDeltBudsjett(
        timeoutMelding: String,
        vedTimeout: () -> Unit = {},
    ) {
        try {
            closeProcessor(nesteCloseTimeout())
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
