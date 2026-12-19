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
        fun `bruker hele shutdown-timeout for prosessor`() {
            // Arrange
            val shutdownPhaseTimeout = Duration.ofSeconds(25)

            // Act
            val result = calculateKafkaOutboxShutdownTimeout(
                shutdownPhaseTimeout = shutdownPhaseTimeout,
            )

            // Assert
            result shouldBe Duration.ofSeconds(25)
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
                calculateKafkaOutboxShutdownTimeout(
                    shutdownPhaseTimeout = shutdownPhaseTimeout,
                )
            }

            // Assert
            exception.message shouldBe "spring.lifecycle.timeout-per-shutdown-phase must be greater than 0"
        }
    }
}
