package no.nav.amt.distribusjon.arrangormelding

import no.nav.amt.distribusjon.Environment
import no.nav.amt.distribusjon.tiltakshendelse.TiltakshendelseService
import no.nav.amt.lib.kafka.Consumer
import no.nav.amt.lib.kafka.ManagedKafkaConsumer
import no.nav.amt.lib.kafka.config.KafkaConfig
import no.nav.amt.lib.kafka.config.KafkaConfigImpl
import no.nav.amt.lib.kafka.config.LocalKafkaConfig
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.amt.lib.models.arrangor.melding.Melding
import no.nav.amt.lib.utils.objectMapper
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.UUIDDeserializer
import org.slf4j.LoggerFactory
import tools.jackson.module.kotlin.readValue
import java.util.UUID

class ArrangorMeldingConsumer(
    private val tiltakshendelseService: TiltakshendelseService,
    groupId: String = Environment.KAFKA_CONSUMER_GROUP_ID,
    kafkaConfig: KafkaConfig = if (Environment.isLocal()) LocalKafkaConfig() else KafkaConfigImpl(),
) : Consumer<UUID, String?> {
    private val log = LoggerFactory.getLogger(javaClass)

    private val consumer = ManagedKafkaConsumer(
        topic = Environment.ARRANGOR_MELDING_TOPIC,
        config = kafkaConfig.consumerConfig(
            keyDeserializer = UUIDDeserializer(),
            valueDeserializer = StringDeserializer(),
            groupId = groupId,
        ),
        consume = ::consume,
    )

    suspend fun consume(
        key: UUID,
        value: String?,
    ) {
        val melding = value?.let { objectMapper.readValue<Melding>(value) }
        if (melding is ForslagFraTiltaksarrangor) {
            log.info("Mottok forslag som skal distribueres på tiltakhendelse topic. deltakerId:${melding.deltakerId}")
            tiltakshendelseService.handleForslag(melding)
        }
    }

    override fun start() = consumer.start()

    override suspend fun close() = consumer.close()
}
