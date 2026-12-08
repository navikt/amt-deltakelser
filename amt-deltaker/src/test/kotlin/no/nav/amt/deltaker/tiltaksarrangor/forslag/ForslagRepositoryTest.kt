package no.nav.amt.deltaker.tiltaksarrangor.forslag

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.utils.data.TestData
import no.nav.amt.deltaker.utils.data.TestRepository
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.amt.lib.testing.DatabaseTestExtension
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.time.LocalDateTime
import java.util.UUID

class ForslagRepositoryTest {
    private val forslagRepository = ForslagRepository()

    companion object {
        @RegisterExtension
        val dbExtension = DatabaseTestExtension()
    }

    @Nested
    inner class Upsert {
        @Test
        fun `upsert - nytt forslag - inserter`() {
            // Arrange
            val deltaker = TestData.lagDeltaker()
            TestRepository.insert(deltaker)
            val forslag = TestData.lagForslag(deltakerId = deltaker.id)

            // Act
            forslagRepository.upsert(forslag)

            // Assert
            val resultat = forslagRepository.getForDeltaker(deltaker.id)
            resultat.size shouldBe 1
            resultat.single().id shouldBe forslag.id
        }

        @Test
        fun `upsert - eksisterende forslag med avgjort status - oppdaterer`() {
            // Arrange
            val deltaker = TestData.lagDeltaker()
            TestRepository.insert(deltaker)
            val forslag = TestData.lagForslag(
                deltakerId = deltaker.id,
                begrunnelse = "Gammel",
                status = ForslagFraTiltaksarrangor.Status.Godkjent(
                    godkjentAv = ForslagFraTiltaksarrangor.NavAnsatt(UUID.randomUUID(), UUID.randomUUID()),
                    godkjent = LocalDateTime.now(),
                ),
            )
            forslagRepository.upsert(forslag)

            val oppdatert = forslag.copy(begrunnelse = "Ny begrunnelse")

            // Act
            forslagRepository.upsert(oppdatert)

            // Assert
            val resultat = forslagRepository.getForDeltaker(deltaker.id)
            resultat.size shouldBe 1
            resultat.single().begrunnelse shouldBe "Ny begrunnelse"
        }

        @Test
        fun `upsert - duplikat VenterPaSvar med samme id - oppdaterer ikke eksisterende rad`() {
            // Arrange
            // Et forslag får alltid en ny, unik ID når det opprettes (se ForslagService.opprettForslag
            // i amt-tiltaksarrangor-bff), så en innkommende VenterPaSvar med en ID som allerede finnes
            // er alltid en duplikatlevering fra Kafka eller BFF-ens outbox, uansett lagret status.
            val deltaker = TestData.lagDeltaker()
            TestRepository.insert(deltaker)
            val forslag = TestData.lagForslag(deltakerId = deltaker.id, begrunnelse = "Opprinnelig")
            forslagRepository.upsert(forslag)
            val lagretForslagFraDb = forslagRepository.getOrThrow(forslag.id)

            val duplikat = forslag.copy(begrunnelse = "Duplikatlevering med annen tekst")

            // Act
            val erOppdatert = forslagRepository.upsert(duplikat)

            // Assert
            erOppdatert shouldBe false
            forslagRepository.getOrThrow(forslag.id) shouldBe lagretForslagFraDb
        }

        @Test
        fun `upsert - foreldet VenterPaSvar etter annen status - beholder lagret forslag uendret`() {
            val avgjorteStatuser = listOf(
                ForslagFraTiltaksarrangor.Status.Godkjent(
                    godkjentAv = ForslagFraTiltaksarrangor.NavAnsatt(UUID.randomUUID(), UUID.randomUUID()),
                    godkjent = LocalDateTime.now(),
                ),
                ForslagFraTiltaksarrangor.Status.Avvist(
                    avvistAv = ForslagFraTiltaksarrangor.NavAnsatt(UUID.randomUUID(), UUID.randomUUID()),
                    avvist = LocalDateTime.now(),
                    begrunnelseFraNav = "Avslått",
                ),
                ForslagFraTiltaksarrangor.Status.Erstattet(
                    erstattetMedForslagId = UUID.randomUUID(),
                    erstattet = LocalDateTime.now(),
                ),
                ForslagFraTiltaksarrangor.Status.Tilbakekalt(
                    tilbakekaltAvArrangorAnsattId = UUID.randomUUID(),
                    tilbakekalt = LocalDateTime.now(),
                ),
            )

            avgjorteStatuser.forEach { status ->
                val deltaker = TestData.lagDeltaker()
                TestRepository.insert(deltaker)
                val lagretForslag = TestData.lagForslag(deltakerId = deltaker.id, status = status)
                forslagRepository.upsert(lagretForslag)
                val lagretForslagFraDb = forslagRepository.getOrThrow(lagretForslag.id)

                val foreldetForslag = lagretForslag.copy(
                    begrunnelse = "Foreldet melding",
                    status = ForslagFraTiltaksarrangor.Status.VenterPaSvar,
                )

                forslagRepository.upsert(foreldetForslag)

                forslagRepository.getOrThrow(lagretForslag.id) shouldBe lagretForslagFraDb
            }
        }

        @Test
        fun `upsert - VenterPaSvar endres til avgjort status - oppdaterer`() {
            val deltaker = TestData.lagDeltaker()
            TestRepository.insert(deltaker)
            val ventendeForslag = TestData.lagForslag(deltakerId = deltaker.id)
            forslagRepository.upsert(ventendeForslag)
            val ventendeForslagFraDb = forslagRepository.getOrThrow(ventendeForslag.id)

            val godkjentForslag = ventendeForslag.copy(
                status = ForslagFraTiltaksarrangor.Status.Godkjent(
                    godkjentAv = ForslagFraTiltaksarrangor.NavAnsatt(UUID.randomUUID(), UUID.randomUUID()),
                    godkjent = LocalDateTime.now(),
                ),
            )

            forslagRepository.upsert(godkjentForslag)

            forslagRepository.getOrThrow(ventendeForslag.id) shouldBe
                ventendeForslagFraDb.copy(status = godkjentForslag.status)
        }
    }

    @Nested
    inner class Get {
        @Test
        fun `get - finnes - returnerer forslag`() {
            // Arrange
            val deltaker = TestData.lagDeltaker()
            TestRepository.insert(deltaker)
            val forslag = TestData.lagForslag(deltakerId = deltaker.id)
            forslagRepository.upsert(forslag)

            // Act
            val resultat = forslagRepository.getOrThrow(forslag.id)

            // Assert
            resultat.id shouldBe forslag.id
        }

        @Test
        fun `get - finnes ikke - kaster exception`() {
            // Arrange / Act
            shouldThrow<NoSuchElementException> {
                forslagRepository.getOrThrow(UUID.randomUUID())
            }
        }
    }

    @Nested
    inner class GetForDeltaker {
        @Test
        fun `getForDeltaker - ingen forslag - returnerer tom liste`() {
            // Arrange
            val deltaker = TestData.lagDeltaker()
            TestRepository.insert(deltaker)

            // Act
            val resultat = forslagRepository.getForDeltaker(deltaker.id)

            // Assert
            resultat shouldBe emptyList()
        }

        @Test
        fun `getForDeltaker - flere forslag - returnerer alle uavhengig av status`() {
            // Arrange
            val deltaker = TestData.lagDeltaker()
            TestRepository.insert(deltaker)
            val venter = TestData.lagForslag(deltakerId = deltaker.id, status = ForslagFraTiltaksarrangor.Status.VenterPaSvar)
            val godkjent = TestData.lagForslag(
                deltakerId = deltaker.id,
                status = ForslagFraTiltaksarrangor.Status.Godkjent(
                    godkjentAv = ForslagFraTiltaksarrangor.NavAnsatt(UUID.randomUUID(), UUID.randomUUID()),
                    godkjent = LocalDateTime.now(),
                ),
            )
            forslagRepository.upsert(venter)
            forslagRepository.upsert(godkjent)

            // Act
            val resultat = forslagRepository.getForDeltaker(deltaker.id)

            // Assert
            resultat.size shouldBe 2
        }

        @Test
        fun `getForDeltaker - filtrerer på deltakerId`() {
            // Arrange
            val deltaker1 = TestData.lagDeltaker()
            val deltaker2 = TestData.lagDeltaker()
            TestRepository.insert(deltaker1)
            TestRepository.insert(deltaker2)
            forslagRepository.upsert(TestData.lagForslag(deltakerId = deltaker1.id))
            forslagRepository.upsert(TestData.lagForslag(deltakerId = deltaker2.id))

            // Act
            val resultat = forslagRepository.getForDeltaker(deltaker1.id)

            // Assert
            resultat.size shouldBe 1
            resultat.single().deltakerId shouldBe deltaker1.id
        }
    }

    @Nested
    inner class Delete {
        @Test
        fun `delete - sletter forslaget`() {
            // Arrange
            val deltaker = TestData.lagDeltaker()
            TestRepository.insert(deltaker)
            val forslag = TestData.lagForslag(deltakerId = deltaker.id)
            forslagRepository.upsert(forslag)

            // Act
            forslagRepository.delete(forslag.id)

            // Assert
            forslagRepository.getForDeltaker(deltaker.id) shouldBe emptyList()
        }
    }

    @Nested
    inner class DeleteForDeltaker {
        @Test
        fun `deleteForDeltaker - sletter alle forslag for deltaker`() {
            // Arrange
            val deltaker = TestData.lagDeltaker()
            TestRepository.insert(deltaker)
            forslagRepository.upsert(TestData.lagForslag(deltakerId = deltaker.id))
            forslagRepository.upsert(TestData.lagForslag(deltakerId = deltaker.id))

            // Act
            forslagRepository.deleteForDeltaker(deltaker.id)

            // Assert
            forslagRepository.getForDeltaker(deltaker.id) shouldBe emptyList()
        }

        @Test
        fun `deleteForDeltaker - sletter ikke forslag for andre deltakere`() {
            // Arrange
            val deltaker1 = TestData.lagDeltaker()
            val deltaker2 = TestData.lagDeltaker()
            TestRepository.insert(deltaker1)
            TestRepository.insert(deltaker2)
            forslagRepository.upsert(TestData.lagForslag(deltakerId = deltaker1.id))
            forslagRepository.upsert(TestData.lagForslag(deltakerId = deltaker2.id))

            // Act
            forslagRepository.deleteForDeltaker(deltaker1.id)

            // Assert
            forslagRepository.getForDeltaker(deltaker1.id) shouldBe emptyList()
            forslagRepository.getForDeltaker(deltaker2.id).size shouldBe 1
        }
    }

    @Nested
    inner class KanLagres {
        @Test
        fun `kanLagres - deltaker finnes - returnerer true`() {
            // Arrange
            val deltaker = TestData.lagDeltaker()
            TestRepository.insert(deltaker)

            // Act / Assert
            forslagRepository.kanLagres(deltaker.id) shouldBe true
        }

        @Test
        fun `kanLagres - deltaker finnes ikke - returnerer false`() {
            // Act / Assert
            forslagRepository.kanLagres(UUID.randomUUID()) shouldBe false
        }
    }
}
