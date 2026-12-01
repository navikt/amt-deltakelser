package no.nav.amt.deltaker.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.Called
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifySequence
import no.nav.amt.deltaker.navtiltakskoordinator.EndringFraTiltakskoordinatorRepository
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.DeltakerStatusRepository
import no.nav.amt.deltaker.repository.ImportertFraArenaRepository
import no.nav.amt.deltaker.repository.VedtakRepository
import no.nav.amt.deltaker.tiltaksarrangor.endring.EndringFraArrangorRepository
import no.nav.amt.deltaker.tiltaksarrangor.forslag.ForslagRepository
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.util.UUID

class DeltakerSletteServiceTest {
    private val deltakerRepository = mockk<DeltakerRepository>()
    private val importertFraArenaRepository = mockk<ImportertFraArenaRepository>()
    private val vedtakRepository = mockk<VedtakRepository>()
    private val deltakerEndringRepository = mockk<DeltakerEndringRepository>()
    private val forslagRepository = mockk<ForslagRepository>()
    private val endringFraArrangorRepository = mockk<EndringFraArrangorRepository>()
    private val endringFraTiltakskoordinatorRepository = mockk<EndringFraTiltakskoordinatorRepository>()
    private val deltakerId = UUID.randomUUID()
    private val service = DeltakerSletteService(
        deltakerRepository = deltakerRepository,
        importertFraArenaRepository = importertFraArenaRepository,
        vedtakRepository = vedtakRepository,
        deltakerEndringRepository = deltakerEndringRepository,
        forslagRepository = forslagRepository,
        endringFraArrangorRepository = endringFraArrangorRepository,
        endringFraTiltakskoordinatorRepository = endringFraTiltakskoordinatorRepository,
    )

    @BeforeEach
    fun setup() {
        mockkObject(DeltakerStatusRepository)
        every { importertFraArenaRepository.deleteForDeltaker(deltakerId) } returns 1
        every { vedtakRepository.deleteForDeltaker(deltakerId) } just Runs
        every { deltakerEndringRepository.deleteForDeltaker(deltakerId) } just Runs
        every { forslagRepository.deleteForDeltaker(deltakerId) } returns 1
        every { endringFraArrangorRepository.deleteForDeltaker(deltakerId) } returns 1
        every { endringFraTiltakskoordinatorRepository.deleteForDeltaker(deltakerId) } returns 1
        every { DeltakerStatusRepository.slettStatus(deltakerId) } just Runs
        every { deltakerRepository.slettDeltaker(deltakerId) } just Runs
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(DeltakerStatusRepository)
    }

    @Nested
    inner class SlettDeltaker {
        @Test
        fun `sletter tilknyttede oppføringer og statuser før deltakeren i opprinnelig rekkefølge`() {
            // Arrange
            val idSomSkalSlettes = deltakerId

            // Act
            service.slettDeltaker(idSomSkalSlettes)

            // Assert
            verifySequence {
                importertFraArenaRepository.deleteForDeltaker(idSomSkalSlettes)
                vedtakRepository.deleteForDeltaker(idSomSkalSlettes)
                deltakerEndringRepository.deleteForDeltaker(idSomSkalSlettes)
                forslagRepository.deleteForDeltaker(idSomSkalSlettes)
                endringFraArrangorRepository.deleteForDeltaker(idSomSkalSlettes)
                endringFraTiltakskoordinatorRepository.deleteForDeltaker(idSomSkalSlettes)
                DeltakerStatusRepository.slettStatus(idSomSkalSlettes)
                deltakerRepository.slettDeltaker(idSomSkalSlettes)
            }
        }

        @Test
        fun `fortsetter slettingen når valgfrie tilknyttede oppføringer mangler`() {
            // Arrange
            every { importertFraArenaRepository.deleteForDeltaker(deltakerId) } returns 0
            every { forslagRepository.deleteForDeltaker(deltakerId) } returns 0
            every { endringFraArrangorRepository.deleteForDeltaker(deltakerId) } returns 0
            every { endringFraTiltakskoordinatorRepository.deleteForDeltaker(deltakerId) } returns 0

            // Act
            service.slettDeltaker(deltakerId)

            // Assert
            verifySequence {
                importertFraArenaRepository.deleteForDeltaker(deltakerId)
                vedtakRepository.deleteForDeltaker(deltakerId)
                deltakerEndringRepository.deleteForDeltaker(deltakerId)
                forslagRepository.deleteForDeltaker(deltakerId)
                endringFraArrangorRepository.deleteForDeltaker(deltakerId)
                endringFraTiltakskoordinatorRepository.deleteForDeltaker(deltakerId)
                DeltakerStatusRepository.slettStatus(deltakerId)
                deltakerRepository.slettDeltaker(deltakerId)
            }
        }

        @Test
        fun `viderefører feil og stopper før de resterende sletteoperasjonene`() {
            // Arrange
            val feil = IllegalStateException("Kunne ikke slette deltakerendringer")
            every { deltakerEndringRepository.deleteForDeltaker(deltakerId) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                service.slettDeltaker(deltakerId)
            }

            // Assert
            kastetFeil shouldBe feil
            verifySequence {
                importertFraArenaRepository.deleteForDeltaker(deltakerId)
                vedtakRepository.deleteForDeltaker(deltakerId)
                deltakerEndringRepository.deleteForDeltaker(deltakerId)
            }
            verify {
                listOf(
                    forslagRepository,
                    endringFraArrangorRepository,
                    endringFraTiltakskoordinatorRepository,
                    DeltakerStatusRepository,
                    deltakerRepository,
                ) wasNot Called
            }
        }
    }
}
