package no.nav.amt.deltaker.enkeltplass.kafka

import no.nav.amt.deltaker.Environment
import no.nav.amt.deltaker.enkeltplass.EnkeltplassPrisinformasjonService
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload
import no.nav.amt.deltaker.utils.buildManagedKafkaConsumer
import no.nav.amt.lib.kafka.Consumer
import no.nav.amt.lib.utils.objectMapper
import tools.jackson.module.kotlin.readValue
import java.util.UUID

/**
 * Leser enkeltplasshendelser fra Mulighetsrommet og deserialiserer dem med Jackson.
 * Delegerer behandlingen til tjenestelaget og lar feil gå videre til Kafka-consumerens feilhåndtering.
 *
 * @param enkeltplassPrisinformasjonService Behandler statusendringer og godkjent prisinformasjon.
 */
class EnkeltplassHendelseConsumer(
    private val enkeltplassPrisinformasjonService: EnkeltplassPrisinformasjonService,
) : Consumer<UUID, String?> {
    private val consumer = buildManagedKafkaConsumer(
        topic = Environment.ENKELTPLASS_HENDELSE_TOPIC,
        consumeFunc = ::consume,
    )

    /**
     * Deserialiserer og behandler én enkeltplasshendelse. Feil sendes videre til Kafka-consumeren.
     *
     * @param key Kafka-nøkkelen som tas med i feilmeldingen ved tombstone.
     * @param value Hendelsen som JSON, eller `null` ved tombstone.
     * @throws IllegalArgumentException hvis meldingen er en tombstone.
     */
    suspend fun consume(
        key: UUID,
        value: String?,
    ) {
        requireNotNull(value) { "Tombstone er ikke støttet. Key: $key" }

        enkeltplassPrisinformasjonService.behandleHendelse(
            hendelse = objectMapper.readValue<EnkeltplassHendelsePayload>(content = value),
        )
    }

    override fun start() = consumer.start()

    override suspend fun close() = consumer.close()
}
