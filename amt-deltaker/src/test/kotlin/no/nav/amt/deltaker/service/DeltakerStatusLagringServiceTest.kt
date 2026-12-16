package no.nav.amt.deltaker.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verifySequence
import no.nav.amt.deltaker.repository.DeltakerStatusRepository
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID

class DeltakerStatusLagringServiceTest {
    private val service = DeltakerStatusLagringService()
    private val deltakerId = UUID.randomUUID()

    @BeforeEach
    fun setup() {
        mockkObject(DeltakerStatusRepository)
        every { DeltakerStatusRepository.getGjeldendeDeltakerStatus(any()) } returns null
        every { DeltakerStatusRepository.lagreStatus(any(), any()) } just Runs
        every { DeltakerStatusRepository.deaktiverTidligereStatuser(any(), any(), any()) } just Runs
        every { DeltakerStatusRepository.slettTidligereFremtidigeStatuser(any(), any()) } just Runs
    }

    @AfterEach
    fun cleanup() {
        unmockkObject(DeltakerStatusRepository)
    }

    @Nested
    inner class LagreDeltakerStatusTests {
        @Test
        fun `lagrer ny status og deaktiverer tidligere statuser når gjeldende status mangler`() {
            // Arrange
            val nyStatus = lagDeltakerStatus(gyldigFra = LocalDateTime.now().minusDays(1))

            // Act
            val resultat = service.lagreDeltakerStatus(deltakerId, nyStatus, true)

            // Assert
            resultat shouldBe nyStatus
            verifySequence {
                DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
                DeltakerStatusRepository.lagreStatus(deltakerId, nyStatus)
                DeltakerStatusRepository.deaktiverTidligereStatuser(deltakerId, nyStatus.id, true)
            }
        }

        @Test
        fun `regner status senere i dag som aktiv og viderefører uendret sluttdatoflagg`() {
            // Arrange
            val nyStatus = lagDeltakerStatus(gyldigFra = LocalDate.now().atTime(LocalTime.MAX))

            // Act
            val resultat = service.lagreDeltakerStatus(deltakerId, nyStatus, false)

            // Assert
            resultat shouldBe nyStatus
            verifySequence {
                DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
                DeltakerStatusRepository.lagreStatus(deltakerId, nyStatus)
                DeltakerStatusRepository.deaktiverTidligereStatuser(deltakerId, nyStatus.id, false)
            }
        }

        @Test
        fun `lagrer fremtidig status og sletter tidligere fremtidige statuser uten deaktivering`() {
            // Arrange
            val nyStatus = lagDeltakerStatus(gyldigFra = LocalDateTime.now().plusDays(3))

            // Act
            val resultat = service.lagreDeltakerStatus(deltakerId, nyStatus, true)

            // Assert
            resultat shouldBe nyStatus
            verifySequence {
                DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
                DeltakerStatusRepository.lagreStatus(deltakerId, nyStatus)
                DeltakerStatusRepository.slettTidligereFremtidigeStatuser(deltakerId, nyStatus.id)
            }
        }

        @Test
        fun `gjenbruker eksisterende status ved likt innhold selv om ID og tidspunkter er ulike`() {
            // Arrange
            val eksisterendeStatus = lagDeltakerStatus(gyldigFra = LocalDateTime.now().minusDays(3))
            val nyStatus = eksisterendeStatus.copy(
                id = UUID.randomUUID(),
                gyldigFra = eksisterendeStatus.gyldigFra.plusDays(1),
                opprettet = eksisterendeStatus.opprettet.plusMinutes(1),
            )
            every { DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId) } returns eksisterendeStatus

            // Act
            val resultat = service.lagreDeltakerStatus(deltakerId, nyStatus, true)

            // Assert
            resultat shouldBe eksisterendeStatus
            verifySequence {
                DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
                DeltakerStatusRepository.deaktiverTidligereStatuser(deltakerId, eksisterendeStatus.id, true)
            }
        }

        @Test
        fun `bruker innkommende dato og eksisterende ID når lik status er fremtidig`() {
            // Arrange
            val eksisterendeStatus = lagDeltakerStatus(gyldigFra = LocalDateTime.now().minusDays(3))
            val nyStatus = eksisterendeStatus.copy(
                id = UUID.randomUUID(),
                gyldigFra = LocalDateTime.now().plusDays(3),
            )
            every { DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId) } returns eksisterendeStatus

            // Act
            val resultat = service.lagreDeltakerStatus(deltakerId, nyStatus, false)

            // Assert
            resultat shouldBe eksisterendeStatus
            verifySequence {
                DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
                DeltakerStatusRepository.slettTidligereFremtidigeStatuser(deltakerId, eksisterendeStatus.id)
            }
        }

        @Test
        fun `lagrer ny status når bare statustypen er endret`() {
            // Arrange
            val eksisterendeStatus = lagDeltakerStatus(DeltakerStatus.Type.SOKT_INN)
            val nyStatus = eksisterendeStatus.copy(id = UUID.randomUUID(), type = DeltakerStatus.Type.VENTELISTE)
            every { DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId) } returns eksisterendeStatus

            // Act
            val resultat = service.lagreDeltakerStatus(deltakerId, nyStatus, false)

            // Assert
            resultat shouldBe nyStatus
            verifySequence {
                DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
                DeltakerStatusRepository.lagreStatus(deltakerId, nyStatus)
                DeltakerStatusRepository.deaktiverTidligereStatuser(deltakerId, nyStatus.id, false)
            }
        }

        @Test
        fun `lagrer ny status når bare årsakstypen er endret`() {
            // Arrange
            val eksisterendeStatus = lagDeltakerStatus(
                statusType = DeltakerStatus.Type.HAR_SLUTTET,
                aarsakType = DeltakerStatus.Aarsak.Type.FATT_JOBB,
            )
            val nyStatus = eksisterendeStatus.copy(
                id = UUID.randomUUID(),
                aarsak = DeltakerStatus.Aarsak(DeltakerStatus.Aarsak.Type.UTDANNING, null),
            )
            every { DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId) } returns eksisterendeStatus

            // Act
            val resultat = service.lagreDeltakerStatus(deltakerId, nyStatus, false)

            // Assert
            resultat shouldBe nyStatus
            verifySequence {
                DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
                DeltakerStatusRepository.lagreStatus(deltakerId, nyStatus)
                DeltakerStatusRepository.deaktiverTidligereStatuser(deltakerId, nyStatus.id, false)
            }
        }

        @Test
        fun `lagrer ny status når bare årsaksbeskrivelsen er endret`() {
            // Arrange
            val eksisterendeStatus = lagDeltakerStatus(
                statusType = DeltakerStatus.Type.HAR_SLUTTET,
                aarsakType = DeltakerStatus.Aarsak.Type.ANNET,
                beskrivelse = "Tidligere begrunnelse",
            )
            val nyStatus = eksisterendeStatus.copy(
                id = UUID.randomUUID(),
                aarsak = DeltakerStatus.Aarsak(DeltakerStatus.Aarsak.Type.ANNET, "Ny begrunnelse"),
            )
            every { DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId) } returns eksisterendeStatus

            // Act
            val resultat = service.lagreDeltakerStatus(deltakerId, nyStatus, false)

            // Assert
            resultat shouldBe nyStatus
            verifySequence {
                DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
                DeltakerStatusRepository.lagreStatus(deltakerId, nyStatus)
                DeltakerStatusRepository.deaktiverTidligereStatuser(deltakerId, nyStatus.id, false)
            }
        }

        @Test
        fun `viderefører feil fra statusoppslaget uten å lagre eller rydde statuser`() {
            // Arrange
            val nyStatus = lagDeltakerStatus()
            val forventetFeil = IllegalStateException("Kunne ikke hente gjeldende status")
            every { DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId) } throws forventetFeil

            // Act
            val feil = shouldThrow<IllegalStateException> {
                service.lagreDeltakerStatus(deltakerId, nyStatus, false)
            }

            // Assert
            feil shouldBe forventetFeil
            verifySequence {
                DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
            }
        }

        @Test
        fun `viderefører feil fra lagring uten å rydde tidligere statuser`() {
            // Arrange
            val nyStatus = lagDeltakerStatus()
            val forventetFeil = IllegalStateException("Kunne ikke lagre status")
            every { DeltakerStatusRepository.lagreStatus(deltakerId, nyStatus) } throws forventetFeil

            // Act
            val feil = shouldThrow<IllegalStateException> {
                service.lagreDeltakerStatus(deltakerId, nyStatus, false)
            }

            // Assert
            feil shouldBe forventetFeil
            verifySequence {
                DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
                DeltakerStatusRepository.lagreStatus(deltakerId, nyStatus)
            }
        }

        @Test
        fun `viderefører feil fra deaktivering av tidligere statuser`() {
            // Arrange
            val nyStatus = lagDeltakerStatus()
            val forventetFeil = IllegalStateException("Kunne ikke deaktivere tidligere statuser")
            every {
                DeltakerStatusRepository.deaktiverTidligereStatuser(deltakerId, nyStatus.id, true)
            } throws forventetFeil

            // Act
            val feil = shouldThrow<IllegalStateException> {
                service.lagreDeltakerStatus(deltakerId, nyStatus, true)
            }

            // Assert
            feil shouldBe forventetFeil
            verifySequence {
                DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
                DeltakerStatusRepository.lagreStatus(deltakerId, nyStatus)
                DeltakerStatusRepository.deaktiverTidligereStatuser(deltakerId, nyStatus.id, true)
            }
        }

        @Test
        fun `viderefører feil fra sletting av tidligere fremtidige statuser`() {
            // Arrange
            val nyStatus = lagDeltakerStatus(gyldigFra = LocalDateTime.now().plusDays(3))
            val forventetFeil = IllegalStateException("Kunne ikke slette fremtidige statuser")
            every {
                DeltakerStatusRepository.slettTidligereFremtidigeStatuser(deltakerId, nyStatus.id)
            } throws forventetFeil

            // Act
            val feil = shouldThrow<IllegalStateException> {
                service.lagreDeltakerStatus(deltakerId, nyStatus, false)
            }

            // Assert
            feil shouldBe forventetFeil
            verifySequence {
                DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
                DeltakerStatusRepository.lagreStatus(deltakerId, nyStatus)
                DeltakerStatusRepository.slettTidligereFremtidigeStatuser(deltakerId, nyStatus.id)
            }
        }
    }
}
