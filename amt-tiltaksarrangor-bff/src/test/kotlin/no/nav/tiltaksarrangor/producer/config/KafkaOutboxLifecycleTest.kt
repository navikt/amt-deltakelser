package no.nav.tiltaksarrangor.producer.config

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import no.nav.common.kafka.producer.feilhandtering.KafkaProducerRecordProcessor
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.Duration

class KafkaOutboxLifecycleTest {
    private val processor = mockk<KafkaProducerRecordProcessor>(relaxUnitFun = true)
    private val lifecycle = KafkaOutboxLifecycle(processor, Duration.ofSeconds(25))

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
                processor.closeAndAwait(any())
            }
        }

        @Test
        fun `setter status til stoppet selv om lukking feiler`() {
            // Arrange
            val failure = IllegalStateException("Simulert lukkefeil")
            every { processor.closeAndAwait(any()) } throws failure
            lifecycle.start()

            // Act
            val exception = shouldThrow<IllegalStateException> { lifecycle.stop() }

            // Assert
            exception shouldBe failure
            lifecycle.isRunning shouldBe false
        }
    }

    @Nested
    inner class Destroy {
        @Test
        fun `lukker prosessor ved bean-destroy nar stop ikke er kalt`() {
            // Arrange

            // Act
            lifecycle.onDestroy()

            // Assert
            verify(exactly = 1) {
                processor.closeAndAwait(Duration.ofSeconds(25))
            }
        }

        @Test
        fun `lukker ikke prosessor pa nytt ved bean-destroy etter stop`() {
            // Arrange
            lifecycle.start()
            lifecycle.stop()

            // Act
            lifecycle.onDestroy()

            // Assert
            verify(exactly = 1) {
                processor.closeAndAwait(Duration.ofSeconds(25))
            }
        }
    }
}
