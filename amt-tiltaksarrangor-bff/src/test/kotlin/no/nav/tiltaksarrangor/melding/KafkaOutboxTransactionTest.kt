package no.nav.tiltaksarrangor.melding

import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.MeterRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifySequence
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.common.kafka.producer.KafkaProducerClient
import no.nav.common.kafka.producer.feilhandtering.KafkaProducerRecordProcessor
import no.nav.common.kafka.producer.feilhandtering.StoredProducerRecord
import no.nav.common.kafka.producer.util.KafkaProducerClientBuilder
import no.nav.common.kafka.spring.PostgresJdbcTemplateProducerRepository
import no.nav.tiltaksarrangor.IntegrationTestBase
import no.nav.tiltaksarrangor.melding.endring.EndringService
import no.nav.tiltaksarrangor.melding.endring.request.LeggTilOppstartsdatoRequest
import no.nav.tiltaksarrangor.melding.forslag.forlengDeltakelseForslag
import no.nav.tiltaksarrangor.producer.config.KafkaOutboxProcessorConfiguration
import no.nav.tiltaksarrangor.testutils.DeltakerContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.queryForObject
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.module.kotlin.readValue
import java.time.LocalDate
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class KafkaOutboxTransactionTest(
    private val endringService: EndringService,
    private val meldingProducer: MeldingProducer,
    private val transactionTemplate: TransactionTemplate,
    private val meterRegistry: MeterRegistry,
    private val producerRepository: PostgresJdbcTemplateProducerRepository,
) : IntegrationTestBase() {
    @Test
    fun `produsent krever en aktiv database transaksjon`() {
        // Arrange
        val forslag = forlengDeltakelseForslag()

        // Act
        assertThrows<IllegalTransactionStateException> {
            meldingProducer.produce(forslag)
        }

        // Assert
        jdbcTemplate.queryForObject<Int>("SELECT count(*) FROM kafka_producer_record") shouldBe 0
    }

    @Test
    fun `lagrer melding med eksisterende topic nøkkel og payload i outbox`() {
        // Arrange
        val forslag = forlengDeltakelseForslag()

        // Act
        transactionTemplate.executeWithoutResult {
            meldingProducer.produce(forslag)
        }

        // Assert
        val record = jdbcTemplate
            .query(
                "SELECT topic, key, value FROM kafka_producer_record",
            ) { rs, _ ->
                Triple(
                    rs.getString("topic"),
                    rs.getBytes("key").toString(Charsets.UTF_8),
                    objectMapper.readValue<ForslagFraTiltaksarrangor>(rs.getBytes("value").toString(Charsets.UTF_8)),
                )
            }.single()

        record.first shouldBe MELDING_TOPIC
        record.second shouldBe forslag.id.toString()
        record.third shouldBe forslag
        meterRegistry.get("amt_tiltaksarrangor_bff_kafka_outbox_ventende").gauge().value() shouldBe 1.0
    }

    @Test
    fun `sender ikke neste melding med samme nøkkel før ny sending av den første lykkes`() {
        // Arrange
        listOf("A", "B").forEach { value ->
            producerRepository.storeRecord(
                StoredProducerRecord(MELDING_TOPIC, "samme-nøkkel".toByteArray(), value.toByteArray(), "[]"),
            )
        }
        val producerClient = mockk<KafkaProducerClient<ByteArray, ByteArray>>(relaxUnitFun = true)
        val firstAttempt = AtomicBoolean(true)
        val retryStarted = CountDownLatch(1)
        val allowRetryToSucceed = CountDownLatch(1)
        every { producerClient.sendSync(match { it.value().toString(Charsets.UTF_8) == "A" }) } answers {
            if (firstAttempt.getAndSet(false)) {
                throw IllegalStateException("Simulert sendefeil")
            }
            retryStarted.countDown()
            check(allowRetryToSucceed.await(10, TimeUnit.SECONDS))
            mockk()
        }
        every { producerClient.sendSync(match { it.value().toString(Charsets.UTF_8) == "B" }) } returns mockk()

        val processor = createOutboxProcessor(producerClient)
        try {
            // Act
            processor.start()

            // Assert
            check(retryStarted.await(15, TimeUnit.SECONDS)) { "Melding A ble ikke forsøkt sendt på nytt" }
            verify(exactly = 0) { producerClient.sendSync(match { it.value().toString(Charsets.UTF_8) == "B" }) }
            jdbcTemplate.queryForObject<Int>("SELECT count(*) FROM kafka_producer_record") shouldBe 2

            allowRetryToSucceed.countDown()
            awaitOutboxCount(0) shouldBe true

            verifySequence {
                producerClient.sendSync(match { it.value().toString(Charsets.UTF_8) == "A" })
                producerClient.sendSync(match { it.value().toString(Charsets.UTF_8) == "A" })
                producerClient.sendSync(match { it.value().toString(Charsets.UTF_8) == "B" })
            }
        } finally {
            allowRetryToSucceed.countDown()
            processor.closeAndAwait()
        }
    }

    @Test
    fun `databaseendring og outboxmelding rulles tilbake sammen`() {
        with(DeltakerContext(applicationContext)) {
            // Arrange
            setVenterPaOppstart()
            val original = deltakerRepository.getDeltaker(deltaker.id)
            val request = LeggTilOppstartsdatoRequest(
                startdato = LocalDate.now().plusWeeks(7),
                sluttdato = LocalDate.now().plusWeeks(42),
            )
            jdbcTemplate.execute(
                "ALTER TABLE kafka_producer_record ADD CONSTRAINT test_outbox_insert_failure CHECK (false)",
            )

            try {
                // Act
                assertThrows<DataIntegrityViolationException> {
                    endringService.endreDeltaker(deltaker, deltakerliste, koordinator, request)
                }
            } finally {
                jdbcTemplate.execute("ALTER TABLE kafka_producer_record DROP CONSTRAINT test_outbox_insert_failure")
            }

            // Assert
            deltakerRepository.getDeltaker(deltaker.id) shouldBe original
            jdbcTemplate.queryForObject<Int>("SELECT count(*) FROM kafka_producer_record") shouldBe 0
        }
    }

    private fun createOutboxProcessor(producerClient: KafkaProducerClient<ByteArray, ByteArray>): KafkaProducerRecordProcessor {
        val producerBuilder = mockk<KafkaProducerClientBuilder<ByteArray, ByteArray>>()
        every { producerBuilder.withProperties(any()) } returns producerBuilder
        every { producerBuilder.withMetrics(any()) } returns producerBuilder
        every { producerBuilder.withShutdownHookEnabled(false) } returns producerBuilder
        every { producerBuilder.build() } returns producerClient
        mockkStatic(KafkaProducerClientBuilder::class)
        return try {
            every { KafkaProducerClientBuilder.builder<ByteArray, ByteArray>() } returns producerBuilder
            KafkaOutboxProcessorConfiguration().kafkaProducerRecordProcessor(
                producerRepository = producerRepository,
                kafkaOutboxProducerProperties = Properties(),
                meterRegistry = meterRegistry,
                kafkaProducerLeaderElectionClient = { true },
            )
        } finally {
            unmockkStatic(KafkaProducerClientBuilder::class)
        }
    }

    private fun awaitOutboxCount(expectedCount: Int): Boolean {
        repeat(500) {
            if (jdbcTemplate.queryForObject<Int>("SELECT count(*) FROM kafka_producer_record") == expectedCount) {
                return true
            }
            Thread.sleep(10)
        }
        return false
    }
}
