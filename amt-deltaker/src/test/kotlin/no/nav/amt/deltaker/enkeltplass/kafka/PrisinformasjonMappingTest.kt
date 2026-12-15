package no.nav.amt.deltaker.enkeltplass.kafka

import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.Prisinformasjon
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.toDto
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Tilskudd.TilskuddInfo
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Tilskudd.Tilskuddstype
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class PrisinformasjonMappingTest {
    @Nested
    inner class ToDto {
        @Test
        fun `anskaffelse bevarer pris og behandlingsbegrunnelse`() {
            // Arrange
            val pris = Prisinformasjon.Anskaffelse(pris = 12000)

            // Act
            val medBegrunnelse = pris.toDto(begrunnelse = "Endret pris")
            val utenBegrunnelse = pris.toDto(begrunnelse = null)

            // Assert
            medBegrunnelse shouldBe PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Endret pris")
            utenBegrunnelse shouldBe PrisinformasjonDto.Anskaffelse(pris = 12000)
        }

        @Test
        fun `tilskudd blir sortert liste med uendrede beløp og opplysninger`() {
            // Arrange
            val pris = Prisinformasjon.Tilskudd(
                tilskudd = mapOf(Tilskuddstype.EKSAMENSGEBYR to 200, Tilskuddstype.SKOLEPENGER to 1000),
                tilleggsopplysninger = "Opplysninger",
            )

            // Act
            val dto = pris.toDto(begrunnelse = "Begrunnelse")

            // Assert
            dto shouldBe PrisinformasjonDto.Tilskudd(
                tilskudd = listOf(
                    TilskuddInfo(type = Tilskuddstype.SKOLEPENGER, pris = 1000),
                    TilskuddInfo(type = Tilskuddstype.EKSAMENSGEBYR, pris = 200),
                ),
                tilleggsopplysninger = "Opplysninger",
                begrunnelse = "Begrunnelse",
            )
        }

        @Test
        fun `tilskudd uten valgfrie opplysninger beholder null`() {
            // Arrange
            val pris = Prisinformasjon.Tilskudd(
                tilskudd = mapOf(Tilskuddstype.SKOLEPENGER to 1000),
                tilleggsopplysninger = null,
            )

            // Act
            val dto = pris.toDto(begrunnelse = null)

            // Assert
            dto shouldBe PrisinformasjonDto.Tilskudd(
                tilskudd = listOf(TilskuddInfo(type = Tilskuddstype.SKOLEPENGER, pris = 1000)),
                tilleggsopplysninger = null,
            )
        }

        @Test
        fun `ingen kostnader bevarer tekst og bruker eksisterende DTO-standard for manglende begrunnelse`() {
            // Arrange
            val gratis = Prisinformasjon.IngenKostnader(tilleggsopplysninger = "Gratis")
            val utenOpplysninger = Prisinformasjon.IngenKostnader(tilleggsopplysninger = "")

            // Act
            val medBegrunnelse = gratis.toDto(begrunnelse = "Begrunnelse")
            val utenBegrunnelse = utenOpplysninger.toDto(begrunnelse = null)

            // Assert
            medBegrunnelse shouldBe PrisinformasjonDto.IngenKostnader(tilleggsopplysninger = "Gratis", begrunnelse = "Begrunnelse")
            utenBegrunnelse shouldBe PrisinformasjonDto.IngenKostnader(tilleggsopplysninger = "")
        }
    }
}
