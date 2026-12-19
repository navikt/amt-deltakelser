package no.nav.amt.lib.spring.boot.kafka

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration

class KafkaOutboxShutdownTimeoutsTest {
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

    @Test
    fun `beholder null-sekunders timeout uendret`() {
        // Arrange
        val shutdownPhaseTimeout = Duration.ZERO

        // Act
        val result = calculateKafkaOutboxShutdownTimeout(
            shutdownPhaseTimeout = shutdownPhaseTimeout,
        )

        // Assert
        result shouldBe Duration.ZERO
    }
}
