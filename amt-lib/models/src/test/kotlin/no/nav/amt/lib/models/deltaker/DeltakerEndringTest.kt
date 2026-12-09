package no.nav.amt.lib.models.deltaker

import io.kotest.matchers.shouldBe
import no.nav.amt.lib.models.deltaker.DeltakerEndring.Endring
import no.nav.amt.lib.utils.objectMapper
import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.readValue
import java.time.LocalDateTime
import java.util.UUID

class DeltakerEndringTest {
    @Test
    fun `hovedvedtak og endringsvedtak serialiseres som ulike varianter`() {
        // Arrange
        val prisinformasjonId = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 5000)
        val endringer = listOf(
            Endring.GodkjennPrisinfoHovedvedtak(
                prisinformasjonId = prisinformasjonId,
                prisinformasjon = prisinformasjon,
                vedtak = vedtak(),
            ),
            Endring.GodkjennPrisinfoEndringsvedtak(
                prisinformasjonId = prisinformasjonId,
                prisinformasjon = prisinformasjon,
            ),
        )

        // Act
        val deserialiserte = endringer.map { endring ->
            objectMapper.readValue<Endring>(objectMapper.writeValueAsString(endring))
        }

        // Assert
        deserialiserte shouldBe endringer
    }

    private fun vedtak(): Vedtak {
        val id = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val ansattId = UUID.fromString("00000000-0000-0000-0000-000000000003")
        val enhetId = UUID.fromString("00000000-0000-0000-0000-000000000004")
        val now = LocalDateTime.of(2026, 1, 2, 10, 15, 30)

        return Vedtak(
            id = id,
            deltakerId = UUID.fromString("00000000-0000-0000-0000-000000000005"),
            fattet = now,
            gyldigTil = null,
            deltakerVedVedtak = DeltakerVedVedtak(
                id = UUID.fromString("00000000-0000-0000-0000-000000000006"),
                startdato = null,
                sluttdato = null,
                dagerPerUke = null,
                deltakelsesprosent = null,
                bakgrunnsinformasjon = null,
                deltakelsesinnhold = null,
                status = DeltakerStatus(
                    id = UUID.fromString("00000000-0000-0000-0000-000000000007"),
                    type = DeltakerStatus.Type.SOKT_INN,
                    aarsak = null,
                    gyldigFra = now,
                    gyldigTil = null,
                    opprettet = now,
                ),
            ),
            fattetAvNav = true,
            opprettet = now,
            opprettetAv = ansattId,
            opprettetAvEnhet = enhetId,
            sistEndret = now,
            sistEndretAv = ansattId,
            sistEndretAvEnhet = enhetId,
        )
    }
}
