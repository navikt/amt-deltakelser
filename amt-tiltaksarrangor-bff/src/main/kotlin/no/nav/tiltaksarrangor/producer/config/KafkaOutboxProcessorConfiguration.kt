package no.nav.tiltaksarrangor.producer.config

import io.micrometer.core.instrument.MeterRegistry
import net.javacrumbs.shedlock.core.LockProvider
import no.nav.common.job.leader_election.LeaderElectionClient
import no.nav.common.job.leader_election.ShedLockLeaderElectionClient
import no.nav.common.kafka.producer.feilhandtering.KafkaProducerRecordProcessor
import no.nav.common.kafka.producer.feilhandtering.publisher.BatchedKafkaProducerRecordPublisher
import no.nav.common.kafka.producer.feilhandtering.util.KafkaProducerRecordProcessorBuilder
import no.nav.common.kafka.producer.util.KafkaProducerClientBuilder
import no.nav.common.kafka.spring.PostgresJdbcTemplateProducerRepository
import no.nav.tiltaksarrangor.melding.MELDING_TOPIC
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.Properties

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("kafka.enabled", havingValue = "true", matchIfMissing = true)
class KafkaOutboxProcessorConfiguration {
    @Bean
    fun kafkaProducerLeaderElectionClient(lockProvider: LockProvider): LeaderElectionClient = ShedLockLeaderElectionClient(lockProvider)

    @Bean(destroyMethod = "closeAndAwait")
    fun kafkaProducerRecordProcessor(
        producerRepository: PostgresJdbcTemplateProducerRepository,
        @Qualifier("kafkaOutboxProducerProperties")
        kafkaOutboxProducerProperties: Properties,
        meterRegistry: MeterRegistry,
        kafkaProducerLeaderElectionClient: LeaderElectionClient,
    ): KafkaProducerRecordProcessor {
        val producer = KafkaProducerClientBuilder
            .builder<ByteArray, ByteArray>()
            .withProperties(kafkaOutboxProducerProperties)
            .withMetrics(meterRegistry)
            .withShutdownHookEnabled(false)
            .build()

        try {
            return KafkaProducerRecordProcessorBuilder
                .builder()
                .withProducerRepository(producerRepository)
                .withRecordPublisher(BatchedKafkaProducerRecordPublisher(producer))
                .withLeaderElectionClient(kafkaProducerLeaderElectionClient)
                .withTopicWhitelist(listOf(MELDING_TOPIC))
                .withRecordsBatchSize(100)
                .withShutdownHookEnabled(false)
                .build()
        } catch (failure: Throwable) {
            try {
                producer.close()
            } catch (closeFailure: Throwable) {
                if (closeFailure !== failure) failure.addSuppressed(closeFailure)
            }
            throw failure
        }
    }
}
