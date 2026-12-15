package no.nav.amt.deltaker.repository

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.deltaker.repository.dbo.Priskomponent
import no.nav.amt.lib.models.deltaker.ANSKAFFELSE_SUB_TYPE
import no.nav.amt.lib.models.deltaker.INGENKOSTNADER_SUB_TYPE
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Anskaffelse
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.IngenKostnader
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Tilskudd
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Tilskudd.TilskuddInfo
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Tilskudd.Tilskuddstype
import no.nav.amt.lib.models.deltaker.TILSKUDD_SUB_TYPE
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.util.UUID

class PrisinfoMapperTest {
    @Nested
    inner class PrisinfoDboTilPrisinformasjonDtoTests {
        @Test
        fun `konverterer anskaffelse med begrunnelse`() {
            // Arrange
            val prisinfo = PrisinfoDbo(
                gjennomforingId = UUID.randomUUID(),
                prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
                anskaffelsePris = 12000,
                begrunnelse = "Prisjustering",
            )

            // Act
            val resultat = prisinfo.toPrisinformasjonDto(belop = emptyList())

            // Assert
            resultat shouldBe Anskaffelse(pris = 12000, begrunnelse = "Prisjustering")
        }

        @Test
        fun `konverterer tilskudd sortert etter type`() {
            // Arrange
            val prisinfo = PrisinfoDbo(
                gjennomforingId = UUID.randomUUID(),
                prisinfoJsonSubtype = TILSKUDD_SUB_TYPE,
                tilleggsopplysninger = "Tilleggsinfo",
                begrunnelse = "Begrunnelse",
            )
            val belop = listOf(
                Priskomponent(type = Tilskuddstype.EKSAMENSGEBYR, pris = 300),
                Priskomponent(type = Tilskuddstype.SKOLEPENGER, pris = 100),
            )

            // Act
            val resultat = prisinfo.toPrisinformasjonDto(belop = belop)

            // Assert
            resultat shouldBe Tilskudd(
                tilskudd = listOf(
                    TilskuddInfo(type = Tilskuddstype.SKOLEPENGER, pris = 100),
                    TilskuddInfo(type = Tilskuddstype.EKSAMENSGEBYR, pris = 300),
                ),
                tilleggsopplysninger = "Tilleggsinfo",
                begrunnelse = "Begrunnelse",
            )
        }

        @Test
        fun `konverterer ingen kostnader med tomme standardverdier`() {
            // Arrange
            val prisinfo = PrisinfoDbo(
                gjennomforingId = UUID.randomUUID(),
                prisinfoJsonSubtype = INGENKOSTNADER_SUB_TYPE,
            )

            // Act
            val resultat = prisinfo.toPrisinformasjonDto(belop = emptyList())

            // Assert
            resultat shouldBe IngenKostnader(tilleggsopplysninger = "", begrunnelse = "")
        }

        @Test
        fun `kaster feil når anskaffelsespris mangler`() {
            // Arrange
            val prisinfo = PrisinfoDbo(
                gjennomforingId = UUID.randomUUID(),
                prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
            )

            // Act
            val feil = shouldThrow<IllegalStateException> {
                prisinfo.toPrisinformasjonDto(belop = emptyList())
            }

            // Assert
            feil.message shouldBe "Anskaffelsepris kan ikke være null"
        }

        @Test
        fun `kaster feil for ukjent undertype`() {
            // Arrange
            val prisinfo = PrisinfoDbo(
                gjennomforingId = UUID.randomUUID(),
                prisinfoJsonSubtype = "Ukjent",
            )

            // Act
            val feil = shouldThrow<IllegalStateException> {
                prisinfo.toPrisinformasjonDto(belop = emptyList())
            }

            // Assert
            feil.message shouldBe "Ukjent prisinfoJsonSubtype: Ukjent"
        }
    }

    @Nested
    inner class TilskuddTilPriskomponentSetTests {
        @Test
        fun `konverterer tilskudd til priskomponenter`() {
            // Arrange
            val tilskudd = Tilskudd(
                tilskudd = listOf(
                    TilskuddInfo(type = Tilskuddstype.SKOLEPENGER, pris = 100),
                    TilskuddInfo(type = Tilskuddstype.EKSAMENSGEBYR, pris = 300),
                ),
                tilleggsopplysninger = null,
            )

            // Act
            val resultat = tilskudd.toPriskomponentSet()

            // Assert
            resultat shouldBe setOf(
                Priskomponent(type = Tilskuddstype.SKOLEPENGER, pris = 100),
                Priskomponent(type = Tilskuddstype.EKSAMENSGEBYR, pris = 300),
            )
        }

        @Test
        fun `returnerer tomt sett når tilskudd mangler beløp`() {
            // Arrange
            val tilskudd = Tilskudd(tilskudd = emptyList(), tilleggsopplysninger = null)

            // Act
            val resultat = tilskudd.toPriskomponentSet()

            // Assert
            resultat shouldBe emptySet()
        }
    }

    @Nested
    inner class PrisinformasjonDtoTilPrisinfoDboTests {
        @Test
        fun `konverterer anskaffelse med oppgitt status og begrunnelse`() {
            // Arrange
            val prisinfoId = UUID.randomUUID()
            val gjennomforingId = UUID.randomUUID()
            val anskaffelse = Anskaffelse(pris = 12000)

            // Act
            val resultat = anskaffelse.toPrisinfoDbo(
                prisinfoId = prisinfoId,
                gjennomforingId = gjennomforingId,
                status = PrisinfoDbo.TotrinnskontrollStatus.SENDT,
                begrunnelse = "Prisjustering",
            )

            // Assert
            resultat shouldBe PrisinfoDbo(
                id = prisinfoId,
                gjennomforingId = gjennomforingId,
                status = PrisinfoDbo.TotrinnskontrollStatus.SENDT,
                prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
                anskaffelsePris = 12000,
                begrunnelse = "Prisjustering",
            )
        }

        @Test
        fun `konverterer tilskudd og lagrer tilleggsopplysninger`() {
            // Arrange
            val prisinfoId = UUID.randomUUID()
            val gjennomforingId = UUID.randomUUID()
            val tilskudd = Tilskudd(
                tilskudd = listOf(TilskuddInfo(type = Tilskuddstype.SKOLEPENGER, pris = 100)),
                tilleggsopplysninger = "Tilleggsinfo",
                begrunnelse = "Begrunnelse",
            )

            // Act
            val resultat = tilskudd.toPrisinfoDbo(
                prisinfoId = prisinfoId,
                gjennomforingId = gjennomforingId,
            )

            // Assert
            resultat shouldBe PrisinfoDbo(
                id = prisinfoId,
                gjennomforingId = gjennomforingId,
                prisinfoJsonSubtype = TILSKUDD_SUB_TYPE,
                tilleggsopplysninger = "Tilleggsinfo",
            )
        }

        @Test
        fun `konverterer ingen kostnader`() {
            // Arrange
            val prisinfoId = UUID.randomUUID()
            val gjennomforingId = UUID.randomUUID()
            val ingenKostnader = IngenKostnader(
                tilleggsopplysninger = "Gratis opplæring",
                begrunnelse = "Oppgitt i avtalen",
            )

            // Act
            val resultat = ingenKostnader.toPrisinfoDbo(
                prisinfoId = prisinfoId,
                gjennomforingId = gjennomforingId,
            )

            // Assert
            resultat shouldBe PrisinfoDbo(
                id = prisinfoId,
                gjennomforingId = gjennomforingId,
                prisinfoJsonSubtype = INGENKOSTNADER_SUB_TYPE,
                tilleggsopplysninger = "Gratis opplæring",
            )
        }
    }
}
