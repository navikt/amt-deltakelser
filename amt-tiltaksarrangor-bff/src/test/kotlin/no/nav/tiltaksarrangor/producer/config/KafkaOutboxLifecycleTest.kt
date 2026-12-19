package no.nav.tiltaksarrangor.producer.config

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.CapturingSlot
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import net.javacrumbs.shedlock.core.LockProvider
import no.nav.common.job.leader_election.LeaderElectionClient
import no.nav.common.kafka.producer.KafkaProducerClient
import no.nav.common.kafka.producer.feilhandtering.KafkaProducerRecordProcessor
import no.nav.common.kafka.producer.feilhandtering.util.KafkaProducerRecordProcessorBuilder
import no.nav.common.kafka.producer.util.KafkaProducerClientBuilder
import no.nav.common.kafka.spring.PostgresJdbcTemplateProducerRepository
import no.nav.common.kafka.util.KafkaPropertiesPreset
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.BeansException
import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import java.util.Properties
import java.util.function.Supplier

class KafkaOutboxLifecycleTest {
    private val processor = mockk<KafkaProducerRecordProcessor>(relaxUnitFun = true)
    private val lifecycle = KafkaOutboxLifecycle(processor)

    @Nested
    inner class Stop {
        @Test
        fun `bruker bekreftet lukking ved stopp`() {
            // Arrange
            lifecycle.start()

            // Act
            lifecycle.stop()

            // Assert
            lifecycle.isRunning shouldBe false
            verifyOrder {
                processor.start()
                processor.closeAndAwait()
            }
        }

        @ParameterizedTest
        @ValueSource(strings = ["default", "local"])
        fun `kobler profilens Kafka-innstillinger fra Spring til produsenten`(profile: String) {
            // Arrange
            val producer = mockk<KafkaProducerClient<ByteArray, ByteArray>>(relaxUnitFun = true)
            val properties = slot<Properties>()
            val context = AnnotationConfigApplicationContext()
            context.environment.setActiveProfiles(profile)
            context.environment.propertySources.addFirst(MapPropertySource("test", mapOf("KAFKA_BROKERS" to "local-test:9092")))
            context.beanFactory.registerSingleton("meterRegistry", SimpleMeterRegistry())
            context.beanFactory.registerSingleton("producerRepository", mockk<PostgresJdbcTemplateProducerRepository>())
            context.beanFactory.registerSingleton("lockProvider", mockk<LockProvider>())
            context.addBeanFactoryPostProcessor { beanFactory ->
                beanFactory.registerSingleton("kafkaProducerLeaderElectionClient", LeaderElectionClient { false })
            }
            context.register(KafkaOutboxProducerConfig::class.java, KafkaOutboxProcessorConfiguration::class.java)

            mockkStatic(KafkaPropertiesPreset::class) {
                every { KafkaPropertiesPreset.aivenDefaultProducerProperties("amt-tiltaksarrangor-bff-outbox") } returns
                    Properties().apply {
                        put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "aiven-test:9092")
                        put(ProducerConfig.CLIENT_ID_CONFIG, "amt-tiltaksarrangor-bff-outbox")
                        put(ProducerConfig.ACKS_CONFIG, "all")
                    }

                medProdusent(producer, properties) {
                    context.use {
                        // Act
                        context.refresh()

                        // Assert
                        val expectedBroker = if (profile == "local") "local-test:9092" else "aiven-test:9092"
                        properties.captured[ProducerConfig.BOOTSTRAP_SERVERS_CONFIG] shouldBe expectedBroker
                        properties.captured[ProducerConfig.CLIENT_ID_CONFIG] shouldBe "amt-tiltaksarrangor-bff-outbox"
                        properties.captured[ProducerConfig.ACKS_CONFIG] shouldBe "all"
                        properties.captured[ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG] shouldBe ByteArraySerializer::class.java
                        properties.captured[ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG] shouldBe ByteArraySerializer::class.java
                        if (profile == "local") {
                            verify(exactly = 0) {
                                KafkaPropertiesPreset.aivenDefaultProducerProperties(any())
                            }
                        } else {
                            verify(exactly = 1) {
                                KafkaPropertiesPreset.aivenDefaultProducerProperties("amt-tiltaksarrangor-bff-outbox")
                            }
                        }
                        context.getBean(KafkaProducerRecordProcessor::class.java)
                    }
                }
            }
        }

        @Test
        fun `setter status til stoppet selv om lukking feiler`() {
            // Arrange
            val failure = IllegalStateException("Simulert lukkefeil")
            every { processor.closeAndAwait() } throws failure
            lifecycle.start()

            // Act
            val exception = shouldThrow<IllegalStateException> { lifecycle.stop() }

            // Assert
            exception shouldBe failure
            lifecycle.isRunning shouldBe false
        }
    }

    @Test
    fun `lukker produsenten én gang ved stopp og destruksjon av Spring-konteksten`() {
        // Arrange
        val producer = mockk<KafkaProducerClient<ByteArray, ByteArray>>(relaxUnitFun = true)
        val context = AnnotationConfigApplicationContext()
        context.beanFactory.registerSingleton("kafkaOutboxProducerProperties", Properties())
        context.beanFactory.registerSingleton("meterRegistry", SimpleMeterRegistry())
        context.beanFactory.registerSingleton("producerRepository", mockk<PostgresJdbcTemplateProducerRepository>())
        context.beanFactory.registerSingleton("lockProvider", mockk<LockProvider>())
        context.addBeanFactoryPostProcessor { beanFactory ->
            beanFactory.registerSingleton("kafkaProducerLeaderElectionClient", LeaderElectionClient { false })
        }
        context.register(KafkaOutboxProcessorConfiguration::class.java, KafkaOutboxLifecycle::class.java)

        medProdusent(producer) {
            context.use {
                context.refresh()
                val outboxLifecycle = context.getBean(KafkaOutboxLifecycle::class.java)
                outboxLifecycle.isRunning shouldBe true
                context.beanFactory.getBeanDefinition("kafkaProducerRecordProcessor").destroyMethodName shouldBe "closeAndAwait"
                verify(exactly = 0) { producer.close() }

                // Act
                context.stop()

                // Assert
                outboxLifecycle.isRunning shouldBe false
                verify(exactly = 1) { producer.close() }
            }
        }

        verify(exactly = 1) { producer.close() }
    }

    @Test
    fun `lukker produsenten ved oppstartsfeil etter at prosessoren er opprettet`() {
        // Arrange
        val producer = mockk<KafkaProducerClient<ByteArray, ByteArray>>(relaxUnitFun = true)
        val context = AnnotationConfigApplicationContext()
        context.beanFactory.registerSingleton("kafkaOutboxProducerProperties", Properties())
        context.beanFactory.registerSingleton("meterRegistry", SimpleMeterRegistry())
        context.beanFactory.registerSingleton("producerRepository", mockk<PostgresJdbcTemplateProducerRepository>())
        context.addBeanFactoryPostProcessor { beanFactory ->
            beanFactory.registerSingleton("kafkaProducerLeaderElectionClient", LeaderElectionClient { true })
        }
        context.beanFactory.registerSingleton("lockProvider", mockk<LockProvider>())
        context.register(KafkaOutboxProcessorConfiguration::class.java)
        context.registerBean(
            "oppstartsfeil",
            String::class.java,
            Supplier { throw IllegalStateException("Simulert oppstartsfeil") },
            BeanDefinitionCustomizer { it.setDependsOn("kafkaProducerRecordProcessor") },
        )

        // Act
        val exception = medProdusent(producer) {
            context.use {
                shouldThrow<BeansException> { context.refresh() }
            }
        }

        // Assert
        exception.mostSpecificCause.message shouldBe "Simulert oppstartsfeil"
        verify(exactly = 1) { producer.close() }
    }

    @Test
    fun `lukker produsenten hvis opprettelse av prosessoren feiler`() {
        // Arrange
        val producer = mockk<KafkaProducerClient<ByteArray, ByteArray>>()
        val failure = IllegalStateException("Simulert oppstartsfeil")
        val closeFailure = IllegalStateException("Simulert lukkefeil")
        every { producer.close() } throws closeFailure

        medProdusent(producer) {
            mockkStatic(KafkaProducerRecordProcessorBuilder::class) {
                every { KafkaProducerRecordProcessorBuilder.builder() } throws failure

                // Act
                val exception = shouldThrow<IllegalStateException> {
                    KafkaOutboxProcessorConfiguration().kafkaProducerRecordProcessor(
                        producerRepository = mockk(),
                        kafkaOutboxProducerProperties = Properties(),
                        meterRegistry = SimpleMeterRegistry(),
                        kafkaProducerLeaderElectionClient = { true },
                    )
                }

                // Assert
                exception shouldBe failure
                exception.suppressed.toList() shouldBe listOf(closeFailure)
                verify(exactly = 1) { producer.close() }
            }
        }
    }

    private fun <T> medProdusent(
        producer: KafkaProducerClient<ByteArray, ByteArray>,
        properties: CapturingSlot<Properties> = slot(),
        block: () -> T,
    ): T {
        val builder = mockk<KafkaProducerClientBuilder<ByteArray, ByteArray>>()
        every { builder.withProperties(capture(properties)) } returns builder
        every { builder.withMetrics(any()) } returns builder
        every { builder.withShutdownHookEnabled(false) } returns builder
        every { builder.build() } returns producer
        mockkStatic(KafkaProducerClientBuilder::class)
        try {
            every { KafkaProducerClientBuilder.builder<ByteArray, ByteArray>() } returns builder
            val result = block()
            verify(exactly = 1) {
                builder.withShutdownHookEnabled(false)
                builder.build()
            }
            verifyOrder {
                builder.withShutdownHookEnabled(false)
                builder.build()
            }
            return result
        } finally {
            unmockkStatic(KafkaProducerClientBuilder::class)
        }
    }
}
