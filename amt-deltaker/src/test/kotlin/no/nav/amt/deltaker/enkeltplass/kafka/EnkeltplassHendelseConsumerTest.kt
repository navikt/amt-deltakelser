package no.nav.amt.deltaker.enkeltplass.kafka

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.enkeltplass.EnkeltplassPrisinformasjonService
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelseV1
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tools.jackson.databind.exc.InvalidTypeIdException
import tools.jackson.databind.exc.MismatchedInputException
import java.util.UUID

class EnkeltplassHendelseConsumerTest {
    private val service = mockk<EnkeltplassPrisinformasjonService>(relaxed = true)
    private val consumer = EnkeltplassHendelseConsumer(enkeltplassPrisinformasjonService = service)
    private val hendelseId = UUID.randomUUID()
    private val gjennomforingId = UUID.randomUUID()
    private val prisinfoId = UUID.randomUUID()

    @Nested
    inner class Consume {
        @Test
        fun `avviser tombstone uten delegering`() = runTest {
            // Arrange
            val tombstone: String? = null

            // Act
            shouldThrow<IllegalArgumentException> { consumer.consume(key = gjennomforingId, value = tombstone) }

            // Assert
            coVerify(exactly = 0) { service.behandleHendelse(hendelse = any()) }
        }

        @Test
        fun `avviser ukjent type med deserialiseringsfeil uten delegering`() = runTest {
            // Arrange
            val ukjent = """{"type":"AnnenHendelse","payload":{"ukjent":true}}"""

            // Act
            shouldThrow<InvalidTypeIdException> {
                consumer.consume(key = gjennomforingId, value = ukjent)
            }

            // Assert
            coVerify(exactly = 0) { service.behandleHendelse(hendelse = any()) }
        }

        @ParameterizedTest
        @ValueSource(
            strings = [
                "PrisinformasjonTilBehandling",
                "PrisinformasjonOpprettet",
                "PrisinformasjonSattPaVent",
                "PrisinformasjonReturnert",
                "PrisinformasjonGodkjent",
            ],
        )
        fun `avviser kjent type med manglende påkrevde felter uten delegering`(type: String) = runTest {
            // Arrange
            val mangelfull = """{"type":"$type"}"""

            // Act
            shouldThrow<MismatchedInputException> { consumer.consume(key = gjennomforingId, value = mangelfull) }

            // Assert
            coVerify(exactly = 0) { service.behandleHendelse(hendelse = any()) }
        }

        @ParameterizedTest
        @ValueSource(
            strings = [
                "PrisinformasjonTilBehandling",
                "PrisinformasjonOpprettet",
                "PrisinformasjonSattPaVent",
                "PrisinformasjonReturnert",
                "PrisinformasjonGodkjent",
            ],
        )
        fun `deserialiserer kjent hendelse og delegerer én gang`(type: String) = runTest {
            // Arrange
            val innkommende = hendelse(type = type)
            val levert = slot<EnkeltplassHendelseV1>()

            // Act
            consumer.consume(key = UUID.randomUUID(), value = innkommende)

            // Assert
            coVerify(exactly = 1) { service.behandleHendelse(hendelse = capture(levert)) }
            levert.captured::class.simpleName shouldBe type
            levert.captured.hendelseId shouldBe hendelseId
            levert.captured.gjennomforingId shouldBe gjennomforingId
        }

        @Test
        fun `feil fra service propagerer for retry`() = runTest {
            // Arrange
            val feil = IllegalStateException("Feil i behandling")
            coEvery { service.behandleHendelse(hendelse = any()) } throws feil

            // Act
            val kastet = shouldThrow<IllegalStateException> {
                consumer.consume(key = gjennomforingId, value = hendelse(type = "PrisinformasjonGodkjent"))
            }

            // Assert
            kastet shouldBe feil
        }
    }

    private fun hendelse(type: String): String {
        val payload = when (type) {
            "PrisinformasjonTilBehandling" ->
                """
                "behandletAv":"Z123456",
                "behandletBegrunnelse":"Endret pris"
                """.trimIndent()

            "PrisinformasjonOpprettet" ->
                """
                "opprettetAv":"Z123456",
                "opprettetBegrunnelse":"Overført fra Arena"
                """.trimIndent()

            "PrisinformasjonReturnert" ->
                """
                "behandletAv":"Z123456",
                "behandletBegrunnelse":"Endret pris",
                "besluttetAv":{"type":"NAV_ANSATT","navIdent":"Z654321"},
                "besluttetBegrunnelse":null
                """.trimIndent()

            else ->
                """
                "behandletAv":"Z123456",
                "behandletBegrunnelse":"Endret pris",
                "besluttetAv":"Z654321",
                "besluttetBegrunnelse":null
                """.trimIndent()
        }
        return """
            {
              "type":"$type",
              "hendelseId":"$hendelseId",
              "gjennomforingId":"$gjennomforingId",
              "tidspunkt":"2026-11-30T12:00:00Z",
              "payload":{
                "totrinnskontrollId":"$prisinfoId",
                "prisinformasjon":{"type":"Anskaffelse","pris":12000},
                $payload
              }
            }
            """.trimIndent()
    }
}
