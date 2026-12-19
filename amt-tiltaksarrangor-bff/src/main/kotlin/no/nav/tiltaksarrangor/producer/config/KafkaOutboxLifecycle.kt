package no.nav.tiltaksarrangor.producer.config

import no.nav.amt.lib.spring.boot.kafka.KafkaOutboxShutdownTimeouts
import no.nav.amt.lib.spring.boot.kafka.calculateKafkaOutboxShutdownTimeouts
import no.nav.common.kafka.producer.KafkaProducerClient
import no.nav.common.kafka.producer.feilhandtering.KafkaProducerRecordProcessor
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component
import java.time.Duration

@Component
@ConditionalOnProperty("kafka.enabled", havingValue = "true", matchIfMissing = true)
class KafkaOutboxLifecycle(
    private val producerRecordProcessor: KafkaProducerRecordProcessor,
    private val kafkaOutboxProducer: KafkaProducerClient<ByteArray, ByteArray>,
    @Value($$"${spring.lifecycle.timeout-per-shutdown-phase}") shutdownPhaseTimeout: Duration,
) : SmartLifecycle {
    private val log = LoggerFactory.getLogger(javaClass)

    private var running = false
    private val shutdownTimeouts: KafkaOutboxShutdownTimeouts = calculateKafkaOutboxShutdownTimeouts(shutdownPhaseTimeout)

    override fun start() {
        if (running) return

        log.info("Starting Kafka outbox processor...")
        producerRecordProcessor.start()
        running = true
    }

    override fun stop() {
        if (!running) return

        log.info("Stopping Kafka outbox processor...")
        try {
            producerRecordProcessor.closeAndAwait(shutdownTimeouts.processorCloseTimeout)
        } catch (e: IllegalStateException) {
            log.warn("Outbox processor did not stop in time, forcing bounded producer close", e)
            kafkaOutboxProducer.getProducer().close(shutdownTimeouts.producerCloseTimeout)
            throw e
        } finally {
            running = false
        }
    }

    override fun isRunning() = running
}
