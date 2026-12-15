package no.nav.amt.distribusjon.varsel

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import no.nav.amt.distribusjon.IntegrationTestBase
import no.nav.amt.distribusjon.utils.data.Varselsdata
import no.nav.amt.distribusjon.varsel.model.Varsel
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.sql.SQLException
import java.util.UUID

class VarselRepositoryTest : IntegrationTestBase() {
    @Nested
    inner class UpsertTests {
        @Test
        fun `flere aktive varsler for samme deltaker - avvises ved lagring`() {
            // Arrange
            val deltakerId = UUID.randomUUID()
            varselRepository.upsert(
                Varselsdata.varsel(
                    type = Varsel.Type.BESKJED,
                    status = Varsel.Status.AKTIV,
                    deltakerId = deltakerId,
                ),
            )
            val oppgave = Varselsdata.varsel(
                type = Varsel.Type.OPPGAVE,
                status = Varsel.Status.AKTIV,
                deltakerId = deltakerId,
            )

            // Act og assert
            val feil = shouldThrow<SQLException> { varselRepository.upsert(oppgave) }
            feil.sqlState shouldBe "23505"
        }
    }

    @Nested
    inner class GetVentendeVarselTests {
        @Test
        fun `returnerer ventende beskjed`() {
            // Arrange
            val deltakerId = UUID.randomUUID()
            val beskjed = Varselsdata.beskjed(deltakerId = deltakerId)
            varselRepository.upsert(beskjed)

            // Act
            val funnet = varselRepository.getVentendeVarsel(deltakerId)

            // Assert
            funnet?.id shouldBe beskjed.id
        }

        @Test
        fun `ignorerer ventende oppgave`() {
            // Arrange
            val deltakerId = UUID.randomUUID()
            varselRepository.upsert(
                Varselsdata.varsel(
                    type = Varsel.Type.OPPGAVE,
                    status = Varsel.Status.VENTER_PA_UTSENDELSE,
                    deltakerId = deltakerId,
                ),
            )

            // Act
            val funnet = varselRepository.getVentendeVarsel(deltakerId)

            // Assert
            funnet shouldBe null
        }
    }

    @Nested
    inner class VentendeVarselConstraintTests {
        @Test
        fun `flere ventende varsler uansett type for samme deltaker avvises ved lagring`() {
            // Arrange
            val deltakerId = UUID.randomUUID()
            varselRepository.upsert(Varselsdata.beskjed(deltakerId = deltakerId))
            val oppgave = Varselsdata.varsel(
                type = Varsel.Type.OPPGAVE,
                status = Varsel.Status.VENTER_PA_UTSENDELSE,
                deltakerId = deltakerId,
            )

            // Act & Assert
            shouldThrow<SQLException> { varselRepository.upsert(oppgave) }
        }
    }

    @Nested
    inner class ExistsByHendelseIdTests {
        @Test
        fun `returnerer false hvis hendelse ikke finnes`() {
            // Act
            val finnes = varselRepository.existsByHendelseId(UUID.randomUUID())

            // Assert
            finnes shouldBe false
        }

        @Test
        fun `returnerer true selv om hendelse finnes i flere varsler`() {
            // Arrange
            val hendelseId = UUID.randomUUID()
            varselRepository.upsert(Varselsdata.beskjed(hendelser = listOf(hendelseId)))
            varselRepository.upsert(Varselsdata.beskjed(hendelser = listOf(hendelseId)))

            // Act
            val finnes = varselRepository.existsByHendelseId(hendelseId)

            // Assert
            finnes shouldBe true
        }
    }
}
