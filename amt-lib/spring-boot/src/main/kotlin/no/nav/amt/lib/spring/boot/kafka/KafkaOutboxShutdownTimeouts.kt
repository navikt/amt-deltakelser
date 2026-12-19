package no.nav.amt.lib.spring.boot.kafka

import java.time.Duration

/**
 * Timeout-budsjett for stopp av Kafka outbox.
 *
 * @param processorCloseTimeout brukes for `closeAndAwait` på outbox-prosessoren.
 * @param producerCloseTimeout reserveres til eksplisitt `Producer.close(Duration)` når prosessoren timeouter.
 */
data class KafkaOutboxShutdownTimeouts(
    val processorCloseTimeout: Duration,
    val producerCloseTimeout: Duration,
)

/**
 * Deler én Spring shutdown-fase i to timeout-budsjett for Kafka outbox-stopp.
 *
 * @param shutdownPhaseTimeout total timeout for én shutdown-fase.
 * @param producerClosePercent andel av total timeout som reserveres til producer-close.
 * @return beregnede timeout-verdier for prosessor og producer.
 */
fun calculateKafkaOutboxShutdownTimeouts(
    shutdownPhaseTimeout: Duration,
    producerClosePercent: Long = 20,
): KafkaOutboxShutdownTimeouts {
    val totalMs = shutdownPhaseTimeout.toMillis()
    require(totalMs > 0) { "spring.lifecycle.timeout-per-shutdown-phase must be greater than 0" }
    require(producerClosePercent in 1..99) { "producerClosePercent must be in range 1..99" }

    val producerMs = totalMs * producerClosePercent / 100
    val processorMs = totalMs - producerMs

    return KafkaOutboxShutdownTimeouts(
        processorCloseTimeout = Duration.ofMillis(processorMs),
        producerCloseTimeout = Duration.ofMillis(producerMs),
    )
}
