package no.nav.amt.lib.spring.boot.kafka

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.Duration

class KafkaOutboxShutdownTimeoutsTest {
    @Nested
    inner class GyldigInput {
        @Test
        fun `beregner timeout-budsjett med standard andel`() {
            // Arrange
            val shutdownPhaseTimeout = Duration.ofSeconds(25)

            // Act
            val result = calculateKafkaOutboxShutdownTimeouts(
                shutdownPhaseTimeout = shutdownPhaseTimeout,
            )

            // Assert
            result.processorCloseTimeout shouldBe Duration.ofSeconds(20)
            result.producerCloseTimeout shouldBe Duration.ofSeconds(5)
        }

        @Test
        fun `beregner timeout-budsjett med eksplisitt andel`() {
            // Arrange
            val shutdownPhaseTimeout = Duration.ofSeconds(30)

            // Act
            val result = calculateKafkaOutboxShutdownTimeouts(
                shutdownPhaseTimeout = shutdownPhaseTimeout,
                producerClosePercent = 10,
            )

            // Assert
            result.processorCloseTimeout shouldBe Duration.ofSeconds(27)
            result.producerCloseTimeout shouldBe Duration.ofSeconds(3)
        }
    }

    @Nested
    inner class UgyldigInput {
        @Test
        fun `kaster feil når shutdown-fase-timeout ikke er positiv`() {
            // Arrange
            val shutdownPhaseTimeout = Duration.ZERO

            // Act
            val exception = shouldThrow<IllegalArgumentException> {
                calculateKafkaOutboxShutdownTimeouts(
                    shutdownPhaseTimeout = shutdownPhaseTimeout,
                )
            }

            // Assert
            exception.message shouldBe "spring.lifecycle.timeout-per-shutdown-phase must be greater than 0"
        }

        @Test
        fun `kaster feil når prosentandel er utenfor gyldig intervall`() {
            // Arrange
            val shutdownPhaseTimeout = Duration.ofSeconds(25)

            // Act
            val lowerBoundException = shouldThrow<IllegalArgumentException> {
                calculateKafkaOutboxShutdownTimeouts(
                    shutdownPhaseTimeout = shutdownPhaseTimeout,
                    producerClosePercent = 0,
                )
            }
            val upperBoundException = shouldThrow<IllegalArgumentException> {
                calculateKafkaOutboxShutdownTimeouts(
                    shutdownPhaseTimeout = shutdownPhaseTimeout,
                    producerClosePercent = 100,
                )
            }

            // Assert
            lowerBoundException.message shouldBe "producerClosePercent must be in range 1..99"
            upperBoundException.message shouldBe "producerClosePercent must be in range 1..99"
        }
    }
}
