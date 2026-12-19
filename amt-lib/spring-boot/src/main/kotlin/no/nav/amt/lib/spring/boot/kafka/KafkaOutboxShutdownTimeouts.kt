package no.nav.amt.lib.spring.boot.kafka

import java.time.Duration

/**
 * Eksponerer timeout-budsjett for stopp av Kafka outbox.
 *
 * @param shutdownPhaseTimeout total timeout for én shutdown-fase.
 * @return beregnet timeout-verdi for outbox-prosessor.
 */
fun calculateKafkaOutboxShutdownTimeout(shutdownPhaseTimeout: Duration): Duration {
    return Duration.ofMillis(shutdownPhaseTimeout.toMillis())
}
