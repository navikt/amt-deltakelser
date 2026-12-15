package no.nav.amt.deltaker.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifySequence
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorService
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.lib.testing.utils.TestData.lagArrangor
import no.nav.amt.lib.testing.utils.TestData.lagNavBruker
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.util.UUID

class DeltakerOppslagServiceTest {
    private val deltakerRepository = mockk<DeltakerRepository>()
    private val arrangorService = mockk<ArrangorService>()
    private val service = DeltakerOppslagService(
        deltakerRepository = deltakerRepository,
        arrangorService = arrangorService,
    )

    @Nested
    inner class GetOrThrowTests {
        @Test
        fun `beholder lagret arrangøridentitet og bruker funksjonelt visningsnavn`() {
            // Arrange
            val lagretArrangor = lagArrangor(navn = "Lagret arrangør")
            val funksjonellArrangor = lagArrangor(navn = "Visningsnavn")
            val deltaker = lagDeltaker(gjennomforing = lagDeltakerliste(arrangor = lagretArrangor))
            every { deltakerRepository.get(deltaker.id) } returns deltaker
            every { arrangorService.getFunksjonellArrangorForGjennomforing(deltaker.gjennomforing) } returns funksjonellArrangor

            // Act
            val resultat = service.getOrThrow(deltaker.id)

            // Assert
            resultat shouldBe deltaker.copy(
                gjennomforing = deltaker.gjennomforing.copy(
                    arrangor = lagretArrangor.copy(navn = funksjonellArrangor.navn),
                ),
            )
            deltaker.gjennomforing.arrangor shouldBe lagretArrangor
            verifySequence {
                deltakerRepository.get(deltaker.id)
                arrangorService.getFunksjonellArrangorForGjennomforing(deltaker.gjennomforing)
            }
        }

        @Test
        fun `bruker funksjonell arrangør når lagret arrangør mangler`() {
            // Arrange
            val deltaker = lagDeltaker(gjennomforing = lagDeltakerliste(arrangor = null))
            val funksjonellArrangor = lagArrangor()
            every { deltakerRepository.get(deltaker.id) } returns deltaker
            every { arrangorService.getFunksjonellArrangorForGjennomforing(deltaker.gjennomforing) } returns funksjonellArrangor

            // Act
            val resultat = service.getOrThrow(deltaker.id)

            // Assert
            resultat shouldBe deltaker.copy(
                gjennomforing = deltaker.gjennomforing.copy(arrangor = funksjonellArrangor),
            )
        }

        @Test
        fun `setter arrangør til null når funksjonell arrangør mangler`() {
            // Arrange
            val deltaker = lagDeltaker()
            every { deltakerRepository.get(deltaker.id) } returns deltaker
            every { arrangorService.getFunksjonellArrangorForGjennomforing(deltaker.gjennomforing) } returns null

            // Act
            val resultat = service.getOrThrow(deltaker.id)

            // Assert
            resultat shouldBe deltaker.copy(
                gjennomforing = deltaker.gjennomforing.copy(arrangor = null),
            )
        }

        @Test
        fun `beholder null arrangør når både lagret og funksjonell arrangør mangler`() {
            // Arrange
            val deltaker = lagDeltaker(gjennomforing = lagDeltakerliste(arrangor = null))
            every { deltakerRepository.get(deltaker.id) } returns deltaker
            every { arrangorService.getFunksjonellArrangorForGjennomforing(deltaker.gjennomforing) } returns null

            // Act
            val resultat = service.getOrThrow(deltaker.id)

            // Assert
            resultat shouldBe deltaker
        }

        @Test
        fun `kaster NoSuchElementException med samme melding når deltakeren mangler`() {
            // Arrange
            val deltakerId = UUID.randomUUID()
            every { deltakerRepository.get(deltakerId) } returns null

            // Act
            val feil = shouldThrow<NoSuchElementException> {
                service.getOrThrow(deltakerId)
            }

            // Assert
            feil.message shouldBe "Fant ikke deltaker med id $deltakerId"
            verify(exactly = 1) { deltakerRepository.get(deltakerId) }
            verify { arrangorService wasNot Called }
        }

        @Test
        fun `viderefører feil fra deltakeroppslaget uten arrangøroppslag`() {
            // Arrange
            val deltakerId = UUID.randomUUID()
            val forventetFeil = IllegalStateException("Kunne ikke hente deltaker")
            every { deltakerRepository.get(deltakerId) } throws forventetFeil

            // Act
            val feil = shouldThrow<IllegalStateException> {
                service.getOrThrow(deltakerId)
            }

            // Assert
            feil shouldBe forventetFeil
            verify { arrangorService wasNot Called }
        }

        @Test
        fun `viderefører feil fra arrangøroppslaget`() {
            // Arrange
            val deltaker = lagDeltaker()
            val forventetFeil = IllegalStateException("Kunne ikke hente arrangør")
            every { deltakerRepository.get(deltaker.id) } returns deltaker
            every { arrangorService.getFunksjonellArrangorForGjennomforing(deltaker.gjennomforing) } throws forventetFeil

            // Act
            val feil = shouldThrow<IllegalStateException> {
                service.getOrThrow(deltaker.id)
            }

            // Assert
            feil shouldBe forventetFeil
            verifySequence {
                deltakerRepository.get(deltaker.id)
                arrangorService.getFunksjonellArrangorForGjennomforing(deltaker.gjennomforing)
            }
        }
    }

    @Nested
    inner class GetFlereForPersonTests {
        @Test
        fun `beholder deltakerrekkefølgen og tilpasser arrangørnavn for hver deltaker`() {
            // Arrange
            val navBruker = lagNavBruker()
            val forsteArrangor = lagArrangor()
            val andreArrangor = lagArrangor()
            val forsteDeltaker = lagDeltaker(
                navBruker = navBruker,
                gjennomforing = lagDeltakerliste(arrangor = forsteArrangor),
            )
            val andreDeltaker = lagDeltaker(
                navBruker = navBruker,
                gjennomforing = lagDeltakerliste(arrangor = andreArrangor),
            )
            val forsteFunksjonelleArrangor = lagArrangor(navn = "Første visningsnavn")
            val andreFunksjonelleArrangor = lagArrangor(navn = "Andre visningsnavn")
            every { deltakerRepository.getFlereForPerson(navBruker.personident) } returns listOf(forsteDeltaker, andreDeltaker)
            every {
                arrangorService.getFunksjonellArrangorForGjennomforing(forsteDeltaker.gjennomforing)
            } returns forsteFunksjonelleArrangor
            every {
                arrangorService.getFunksjonellArrangorForGjennomforing(andreDeltaker.gjennomforing)
            } returns andreFunksjonelleArrangor

            // Act
            val resultat = service.getFlereForPerson(navBruker.personident)

            // Assert
            resultat shouldBe listOf(
                forsteDeltaker.copy(
                    gjennomforing = forsteDeltaker.gjennomforing.copy(
                        arrangor = forsteArrangor.copy(navn = forsteFunksjonelleArrangor.navn),
                    ),
                ),
                andreDeltaker.copy(
                    gjennomforing = andreDeltaker.gjennomforing.copy(
                        arrangor = andreArrangor.copy(navn = andreFunksjonelleArrangor.navn),
                    ),
                ),
            )
            verifySequence {
                deltakerRepository.getFlereForPerson(navBruker.personident)
                arrangorService.getFunksjonellArrangorForGjennomforing(forsteDeltaker.gjennomforing)
                arrangorService.getFunksjonellArrangorForGjennomforing(andreDeltaker.gjennomforing)
            }
        }

        @Test
        fun `henter funksjonell arrangør for hver deltaker også når gjennomføringen er den samme`() {
            // Arrange
            val navBruker = lagNavBruker()
            val forsteDeltaker = lagDeltaker(navBruker = navBruker)
            val andreDeltaker = lagDeltaker(navBruker = navBruker, gjennomforing = forsteDeltaker.gjennomforing)
            every { deltakerRepository.getFlereForPerson(navBruker.personident) } returns listOf(forsteDeltaker, andreDeltaker)
            every {
                arrangorService.getFunksjonellArrangorForGjennomforing(forsteDeltaker.gjennomforing)
            } returnsMany listOf(
                lagArrangor(navn = "Første visningsnavn"),
                lagArrangor(navn = "Andre visningsnavn"),
            )

            // Act
            val resultat = service.getFlereForPerson(navBruker.personident)

            // Assert
            resultat.map { it.id } shouldBe listOf(forsteDeltaker.id, andreDeltaker.id)
            resultat.map { it.gjennomforing.arrangor?.navn } shouldBe listOf("Første visningsnavn", "Andre visningsnavn")
            verify(exactly = 2) { arrangorService.getFunksjonellArrangorForGjennomforing(forsteDeltaker.gjennomforing) }
        }

        @Test
        fun `returnerer tom liste uten arrangøroppslag når personen ikke har deltakere`() {
            // Arrange
            val personident = lagNavBruker().personident
            every { deltakerRepository.getFlereForPerson(personident) } returns emptyList()

            // Act
            val resultat = service.getFlereForPerson(personident)

            // Assert
            resultat.shouldBeEmpty()
            verify(exactly = 1) { deltakerRepository.getFlereForPerson(personident) }
            verify { arrangorService wasNot Called }
        }

        @Test
        fun `viderefører feil fra personoppslaget uten arrangøroppslag`() {
            // Arrange
            val personident = lagNavBruker().personident
            val forventetFeil = IllegalStateException("Kunne ikke hente deltakere")
            every { deltakerRepository.getFlereForPerson(personident) } throws forventetFeil

            // Act
            val feil = shouldThrow<IllegalStateException> {
                service.getFlereForPerson(personident)
            }

            // Assert
            feil shouldBe forventetFeil
            verify { arrangorService wasNot Called }
        }

        @Test
        fun `stopper ved feil fra arrangøroppslag uten å behandle resten av listen`() {
            // Arrange
            val navBruker = lagNavBruker()
            val deltakere = List(3) { lagDeltaker(navBruker = navBruker) }
            val forventetFeil = IllegalStateException("Kunne ikke hente arrangør")
            every { deltakerRepository.getFlereForPerson(navBruker.personident) } returns deltakere
            every { arrangorService.getFunksjonellArrangorForGjennomforing(deltakere[0].gjennomforing) } returns lagArrangor()
            every { arrangorService.getFunksjonellArrangorForGjennomforing(deltakere[1].gjennomforing) } throws forventetFeil

            // Act
            val feil = shouldThrow<IllegalStateException> {
                service.getFlereForPerson(navBruker.personident)
            }

            // Assert
            feil shouldBe forventetFeil
            verifySequence {
                deltakerRepository.getFlereForPerson(navBruker.personident)
                arrangorService.getFunksjonellArrangorForGjennomforing(deltakere[0].gjennomforing)
                arrangorService.getFunksjonellArrangorForGjennomforing(deltakere[1].gjennomforing)
            }
            verify(exactly = 0) { arrangorService.getFunksjonellArrangorForGjennomforing(deltakere[2].gjennomforing) }
        }
    }
}
