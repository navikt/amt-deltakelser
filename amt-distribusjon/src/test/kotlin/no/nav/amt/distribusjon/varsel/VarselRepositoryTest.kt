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
    inner class GetAktivtTests {
        @Test
        fun `flere aktive varsler - kaster unntak`() {
            // Arrange
            val deltakerId = UUID.randomUUID()
            varselRepository.upsert(
                Varselsdata.varsel(
                    type = Varsel.Type.BESKJED,
                    status = Varsel.Status.AKTIV,
                    deltakerId = deltakerId,
                ),
            )
            varselRepository.upsert(
                Varselsdata.varsel(
                    type = Varsel.Type.OPPGAVE,
                    status = Varsel.Status.AKTIV,
                    deltakerId = deltakerId,
                ),
            )

            // Act og assert
            shouldThrow<SQLException> {
                varselRepository.getAktivt(deltakerId)
            }
        }
    }

    @Nested
    inner class GetVentendeVarselTests {
        @Test
        fun `flere ventende varsler - kaster unntak`() {
            // Arrange
            val deltakerId = UUID.randomUUID()
            varselRepository.upsert(Varselsdata.beskjed(deltakerId = deltakerId))
            varselRepository.upsert(Varselsdata.beskjed(deltakerId = deltakerId))

            // Act og assert
            shouldThrow<SQLException> {
                varselRepository.getVentendeVarsel(deltakerId)
            }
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
