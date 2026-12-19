package no.nav.tiltaksarrangor.producer.config

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import net.javacrumbs.shedlock.core.LockProvider
import no.nav.common.job.leader_election.LeaderElectionClient
import no.nav.common.kafka.producer.KafkaProducerClient
import no.nav.common.kafka.producer.feilhandtering.KafkaProducerRecordProcessor
import no.nav.common.kafka.producer.feilhandtering.util.KafkaProducerRecordProcessorBuilder
import no.nav.common.kafka.spring.PostgresJdbcTemplateProducerRepository
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.BeansException
import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.context.annotation.AnnotationConfigApplicationContext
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
    fun `lukker produsenten ved oppstartsfeil etter at prosessoren er opprettet`() {
        // Arrange
        val producer = mockk<KafkaProducerClient<ByteArray, ByteArray>>(relaxUnitFun = true)
        val context = AnnotationConfigApplicationContext()
        context.beanFactory.registerSingleton("kafkaOutboxProducerFactory", { producer })
        context.beanFactory.registerSingleton("producerRepository", mockk<PostgresJdbcTemplateProducerRepository>())
        context.beanFactory.registerSingleton("kafkaProducerLeaderElectionClient", LeaderElectionClient { true })
        context.beanFactory.registerSingleton("lockProvider", mockk<LockProvider>())
        context.register(KafkaOutboxProcessorConfiguration::class.java)
        context.registerBean(
            "oppstartsfeil",
            String::class.java,
            Supplier { throw IllegalStateException("Simulert oppstartsfeil") },
            BeanDefinitionCustomizer { it.setDependsOn("kafkaProducerRecordProcessor") },
        )

        // Act
        val exception = context.use { context ->
            shouldThrow<BeansException> { context.refresh() }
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

        mockkStatic(KafkaProducerRecordProcessorBuilder::class) {
            every { KafkaProducerRecordProcessorBuilder.builder() } throws failure

            // Act
            val exception = shouldThrow<IllegalStateException> {
                KafkaOutboxProcessorConfiguration().kafkaProducerRecordProcessor(
                    producerRepository = mockk(),
                    kafkaOutboxProducerFactory = { producer },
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
