package no.nav.tiltaksarrangor.producer.config

import jakarta.annotation.PreDestroy
import no.nav.amt.lib.spring.boot.kafka.KafkaOutboxLifecycleDelegate
import no.nav.common.kafka.producer.feilhandtering.KafkaProducerRecordProcessor
import no.nav.common.kafka.util.WorkerLifecycle.CloseTimeoutException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component
import java.time.Duration

@Component
@ConditionalOnProperty("kafka.enabled", havingValue = "true", matchIfMissing = true)
class KafkaOutboxLifecycle(
    producerRecordProcessor: KafkaProducerRecordProcessor,
    @Value($$"${spring.lifecycle.timeout-per-shutdown-phase}") shutdownPhaseTimeout: Duration,
) : SmartLifecycle {
    private val log = LoggerFactory.getLogger(javaClass)
    private val delegate = KafkaOutboxLifecycleDelegate(
        shutdownPhaseTimeout = shutdownPhaseTimeout,
        startProcessor = producerRecordProcessor::start,
        closeProcessor = producerRecordProcessor::closeAndAwait,
        isTimeoutException = { it is CloseTimeoutException },
        logInfo = log::info,
        logWarn = log::warn,
    )

    override fun start() = delegate.start()

    override fun stop() = delegate.stop()

    @PreDestroy
    fun onDestroy() = delegate.onDestroy()

    override fun isRunning() = delegate.isRunning
}
