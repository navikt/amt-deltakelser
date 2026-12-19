package no.nav.amt.lib.spring.boot.kafka

import java.time.Duration

/**
 * Validerer og eksponerer timeout-budsjett for stopp av Kafka outbox.
 *
 * @param shutdownPhaseTimeout total timeout for én shutdown-fase.
 * @return beregnet timeout-verdi for outbox-prosessor.
 */
fun calculateKafkaOutboxShutdownTimeout(shutdownPhaseTimeout: Duration): Duration {
    val totalMs = shutdownPhaseTimeout.toMillis()
    require(totalMs > 0) { "spring.lifecycle.timeout-per-shutdown-phase must be greater than 0" }

    return Duration.ofMillis(totalMs)
}
