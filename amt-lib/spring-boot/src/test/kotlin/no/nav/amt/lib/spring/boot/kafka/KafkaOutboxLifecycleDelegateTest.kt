package no.nav.amt.lib.spring.boot.kafka

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.Duration

class KafkaOutboxLifecycleDelegateTest {
    @Nested
    inner class Start {
        @Test
        fun `starter prosessor kun en gang`() {
            // Arrange
            var startCount = 0
            val delegate = KafkaOutboxLifecycleDelegate(
                shutdownPhaseTimeout = Duration.ofSeconds(20),
                startProcessor = { startCount++ },
                closeProcessor = {},
                isTimeoutException = { false },
                logInfo = {},
                logWarn = { _, _ -> },
            )

            // Act
            delegate.start()
            delegate.start()

            // Assert
            startCount shouldBe 1
            delegate.isRunning shouldBe true
        }
    }

    @Nested
    inner class Stop {
        @Test
        fun `lukker prosessor med hele shutdown-timeout`() {
            // Arrange
            val closeTimeouts = mutableListOf<Duration>()
            val delegate = KafkaOutboxLifecycleDelegate(
                shutdownPhaseTimeout = Duration.ofSeconds(20),
                startProcessor = {},
                closeProcessor = { timeout -> closeTimeouts.add(timeout) },
                isTimeoutException = { false },
                logInfo = {},
                logWarn = { _, _ -> },
            )
            delegate.start()

            // Act
            delegate.stop()

            // Assert
            closeTimeouts shouldContainExactly listOf(Duration.ofSeconds(20))
            delegate.isRunning shouldBe false
        }

        @Test
        fun `logger warning og kaster videre ved timeout`() {
            // Arrange
            val timeoutFailure = IllegalStateException("timeout")
            var warningCount = 0
            val delegate = KafkaOutboxLifecycleDelegate(
                shutdownPhaseTimeout = Duration.ofSeconds(20),
                startProcessor = {},
                closeProcessor = { throw timeoutFailure },
                isTimeoutException = { it === timeoutFailure },
                logInfo = {},
                logWarn = { _, _ -> warningCount++ },
            )
            delegate.start()

            // Act
            val exception = shouldThrow<IllegalStateException> {
                delegate.stop()
            }

            // Assert
            exception shouldBe timeoutFailure
            warningCount shouldBe 1
            delegate.isRunning shouldBe false
        }
    }

    @Nested
    inner class Destroy {
        @Test
        fun `lukker prosessor ved destroy nar stop ikke er kalt`() {
            // Arrange
            val closeTimeouts = mutableListOf<Duration>()
            val delegate = KafkaOutboxLifecycleDelegate(
                shutdownPhaseTimeout = Duration.ofSeconds(20),
                startProcessor = {},
                closeProcessor = { timeout -> closeTimeouts.add(timeout) },
                isTimeoutException = { false },
                logInfo = {},
                logWarn = { _, _ -> },
            )

            // Act
            delegate.onDestroy()

            // Assert
            closeTimeouts shouldContainExactly listOf(Duration.ofSeconds(20))
        }

        @Test
        fun `lukker ikke pa nytt ved destroy etter stop`() {
            // Arrange
            var closeCount = 0
            val delegate = KafkaOutboxLifecycleDelegate(
                shutdownPhaseTimeout = Duration.ofSeconds(20),
                startProcessor = {},
                closeProcessor = { closeCount++ },
                isTimeoutException = { false },
                logInfo = {},
                logWarn = { _, _ -> },
            )
            delegate.start()
            delegate.stop()

            // Act
            delegate.onDestroy()

            // Assert
            closeCount shouldBe 1
        }

        @Test
        fun `venter videre ved destroy nar stop fikk timeout`() {
            // Arrange
            var closeCount = 0
            val closeTimeouts = mutableListOf<Duration>()
            val timeoutFailure = IllegalStateException("timeout")
            var now = 0L
            val delegate = KafkaOutboxLifecycleDelegate(
                shutdownPhaseTimeout = Duration.ofSeconds(20),
                startProcessor = {},
                closeProcessor = { timeout ->
                    closeCount++
                    closeTimeouts.add(timeout)
                    if (closeCount == 1) throw timeoutFailure
                },
                isTimeoutException = { it === timeoutFailure },
                logInfo = {},
                logWarn = { _, _ -> },
                nowNanos = { now },
            )
            delegate.start()
            shouldThrow<IllegalStateException> {
                delegate.stop()
            }
            now = Duration.ofSeconds(5).toNanos()

            // Act
            delegate.onDestroy()

            // Assert
            closeCount shouldBe 2
            closeTimeouts shouldContainExactly listOf(Duration.ofSeconds(20), Duration.ofSeconds(15))
        }

        @Test
        fun `bruker null timeout ved destroy nar budsjettet er oppbrukt`() {
            // Arrange
            val closeTimeouts = mutableListOf<Duration>()
            val timeoutFailure = IllegalStateException("timeout")
            var now = 0L
            val delegate = KafkaOutboxLifecycleDelegate(
                shutdownPhaseTimeout = Duration.ofSeconds(20),
                startProcessor = {},
                closeProcessor = { timeout ->
                    closeTimeouts.add(timeout)
                    if (closeTimeouts.size == 1) throw timeoutFailure
                },
                isTimeoutException = { it === timeoutFailure },
                logInfo = {},
                logWarn = { _, _ -> },
                nowNanos = { now },
            )
            delegate.start()
            shouldThrow<IllegalStateException> {
                delegate.stop()
            }
            now = Duration.ofSeconds(25).toNanos()

            // Act
            delegate.onDestroy()

            // Assert
            closeTimeouts shouldContainExactly listOf(Duration.ofSeconds(20), Duration.ZERO)
        }

        @Test
        fun `forsoker ikke ny destroy-lukking etter timeout i destroy`() {
            // Arrange
            var closeCount = 0
            val timeoutFailure = IllegalStateException("timeout")
            var now = 0L
            val delegate = KafkaOutboxLifecycleDelegate(
                shutdownPhaseTimeout = Duration.ofSeconds(20),
                startProcessor = {},
                closeProcessor = {
                    closeCount++
                    throw timeoutFailure
                },
                isTimeoutException = { it === timeoutFailure },
                logInfo = {},
                logWarn = { _, _ -> },
                nowNanos = { now },
            )
            delegate.start()
            shouldThrow<IllegalStateException> {
                delegate.stop()
            }
            now = Duration.ofSeconds(5).toNanos()

            // Act
            shouldThrow<IllegalStateException> {
                delegate.onDestroy()
            }
            delegate.onDestroy()

            // Assert
            closeCount shouldBe 2
        }
    }
}
