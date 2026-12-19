package no.nav.tiltaksarrangor.producer.config

import no.nav.common.kafka.util.KafkaPropertiesBuilder
import no.nav.common.kafka.util.KafkaPropertiesPreset
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import java.util.Properties

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("kafka.enabled", havingValue = "true", matchIfMissing = true)
class KafkaOutboxProducerConfig {
    @Bean("kafkaOutboxProducerProperties")
    @Profile("default")
    fun kafkaOutboxProducerProperties(): Properties = KafkaPropertiesPreset.aivenDefaultProducerProperties(PRODUCER_ID).apply {
        put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer::class.java)
        put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer::class.java)
    }

    @Bean("kafkaOutboxProducerProperties")
    @Profile("local")
    fun localKafkaOutboxProducerProperties(
        @Value($$"${KAFKA_BROKERS:localhost:9092}") kafkaBrokers: String,
    ): Properties = KafkaPropertiesBuilder
        .producerBuilder()
        .withBrokerUrl(kafkaBrokers)
        .withBaseProperties()
        .withProducerId(PRODUCER_ID)
        .withSerializers(ByteArraySerializer::class.java, ByteArraySerializer::class.java)
        .build()

    companion object {
        private const val PRODUCER_ID = "amt-tiltaksarrangor-bff-outbox"
    }
}
