package no.nav.amt.deltaker.api

import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.api.response.PrisinformasjonResponseBuilder
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Anskaffelse
import org.junit.jupiter.api.Test

class GjennomforingPrisinformasjonTest {
    private val gjeldendePrisinfo = Anskaffelse(pris = 10000)
    private val endringPrisinfo = Anskaffelse(pris = 12000)

    @Test
    fun `ingen prisinfo - returnerer null`() {
        // Act
        val funnet = PrisinformasjonResponseBuilder.velgPrisinfo(emptyMap())

        // Assert
        funnet shouldBe null
    }

    @Test
    fun `kun ENDRING finnes med status UTKAST_TIL_PAMELDING - returnerer endringen som aktiv prisinfo`() {
        // Arrange
        val prisinfoMap = mapOf(PrisinfoDbo.Rolle.ENDRING to endringPrisinfo)

        // Act
        val funnet = PrisinformasjonResponseBuilder.velgPrisinfo(
            prisinfoMap,
            DeltakerStatus.Type.UTKAST_TIL_PAMELDING,
        )

        // Assert
        funnet.shouldNotBeNull().aktiv shouldBe endringPrisinfo
        funnet.tilGodkjenning shouldBe null
    }

    @Test
    fun `kun ENDRING finnes med status KLADD - returnerer endringen som aktiv prisinfo`() {
        // Arrange
        val prisinfoMap = mapOf(PrisinfoDbo.Rolle.ENDRING to endringPrisinfo)

        // Act
        val funnet = PrisinformasjonResponseBuilder.velgPrisinfo(prisinfoMap, DeltakerStatus.Type.KLADD)

        // Assert
        funnet.shouldNotBeNull().aktiv shouldBe endringPrisinfo
        funnet.tilGodkjenning shouldBe null
    }

    @Test
    fun `kun ENDRING finnes med status IKKE_AKTUELL - returnerer endringen som aktiv prisinfo`() {
        // Arrange
        val prisinfoMap = mapOf(PrisinfoDbo.Rolle.ENDRING to endringPrisinfo)

        // Act
        val funnet = PrisinformasjonResponseBuilder.velgPrisinfo(
            prisinfoMap,
            DeltakerStatus.Type.IKKE_AKTUELL,
        )

        // Assert
        funnet.shouldNotBeNull().aktiv shouldBe endringPrisinfo
        funnet.tilGodkjenning shouldBe null
    }

    @Test
    fun `kun ENDRING finnes med status SOKT_INN - returnerer endringen som aktiv prisinfo`() {
        // Arrange
        val prisinfoMap = mapOf(PrisinfoDbo.Rolle.ENDRING to endringPrisinfo)

        // Act
        val funnet = PrisinformasjonResponseBuilder.velgPrisinfo(prisinfoMap, DeltakerStatus.Type.SOKT_INN)

        // Assert
        funnet.shouldNotBeNull().aktiv shouldBe endringPrisinfo
        funnet.tilGodkjenning shouldBe null
    }

    @Test
    fun `kun ENDRING finnes, deltakerstatus DELTAR - returnerer endringen til godkjenning`() {
        // Arrange
        val prisinfoMap = mapOf(PrisinfoDbo.Rolle.ENDRING to endringPrisinfo)

        // Act
        val funnet = PrisinformasjonResponseBuilder.velgPrisinfo(prisinfoMap, DeltakerStatus.Type.DELTAR)

        // Assert
        funnet.shouldNotBeNull().aktiv shouldBe null
        funnet.tilGodkjenning shouldBe endringPrisinfo
    }

    @Test
    fun `kun GJELDENDE finnes - returnerer Funnet(gjeldende, null)`() {
        // Arrange
        val prisinfoMap = mapOf(PrisinfoDbo.Rolle.GJELDENDE to gjeldendePrisinfo)

        // Act
        val funnet = PrisinformasjonResponseBuilder.velgPrisinfo(prisinfoMap)

        // Assert
        funnet.shouldNotBeNull().aktiv shouldBe gjeldendePrisinfo
        funnet.tilGodkjenning shouldBe null
    }

    @Test
    fun `GJELDENDE og ENDRING finnes - returnerer Funnet(gjeldende, endring)`() {
        // Arrange
        val prisinfoMap = mapOf(
            PrisinfoDbo.Rolle.GJELDENDE to gjeldendePrisinfo,
            PrisinfoDbo.Rolle.ENDRING to endringPrisinfo,
        )

        // Act
        val funnet = PrisinformasjonResponseBuilder.velgPrisinfo(prisinfoMap)

        // Assert
        funnet.shouldNotBeNull().aktiv shouldBe gjeldendePrisinfo
        funnet.tilGodkjenning shouldBe endringPrisinfo
    }
}
