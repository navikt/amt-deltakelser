package no.nav.amt.deltaker.enkeltplass

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.Called
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.innbygger.NavBrukerService
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.DeltakerStatusRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.repository.dbo.DeltakerKladdUpsertDbo
import no.nav.amt.deltaker.repository.dbo.GjennomforingInsertDbo
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.tiltak.TiltakRepository
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagTiltakstype
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltakerliste.GjennomforingPameldingType
import no.nav.amt.lib.models.deltakerliste.GjennomforingStatusType
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.Oppstartstype
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.testing.utils.TestData.lagNavBruker
import no.nav.amt.lib.utils.database.Database
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class EnkeltplassKladdServiceTest {
    private val deltakerRepository = mockk<DeltakerRepository>()
    private val deltakerService = mockk<DeltakerService>()
    private val gjennomforingRepository = mockk<GjennomforingRepository>()
    private val navBrukerService = mockk<NavBrukerService>()
    private val tiltakRepository = mockk<TiltakRepository>()
    private val service = EnkeltplassKladdService(
        deltakerRepository = deltakerRepository,
        deltakerService = deltakerService,
        gjennomforingRepository = gjennomforingRepository,
        navBrukerService = navBrukerService,
        tiltakRepository = tiltakRepository,
    )
    private val navBruker = lagNavBruker()
    private val tiltakstype = lagTiltakstype(Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING)
    private val lagretDeltaker = lagDeltaker(
        navBruker = navBruker,
        gjennomforing = lagDeltakerliste(
            gjennomforingstype = GjennomforingType.Enkeltplass,
            tiltakstype = tiltakstype,
        ),
        status = lagDeltakerStatus(DeltakerStatus.Type.KLADD),
    )

    @BeforeEach
    fun setup() {
        mockkObject(Database, DeltakerStatusRepository)
        every { Database.transaction<Unit>(any()) } answers { firstArg<() -> Unit>().invoke() }
        every { deltakerRepository.getKladd(navBruker.personident, tiltakstype.tiltakskode) } returns null
        coEvery { navBrukerService.get(navBruker.personident) } returns Result.success(navBruker)
        every { tiltakRepository.get(tiltakstype.tiltakskode) } returns tiltakstype
        every { gjennomforingRepository.upsert(any<GjennomforingInsertDbo>()) } just Runs
        every { deltakerRepository.upsertKladd(any()) } just Runs
        every { DeltakerStatusRepository.lagreStatus(any(), any()) } just Runs
        every { deltakerService.getOrThrow(any()) } returns lagretDeltaker
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(Database, DeltakerStatusRepository)
    }

    @Nested
    inner class OpprettKladd {
        @Test
        fun `gjenbruker eksisterende enkeltplasskladd uten oppslag eller skriving`() = runTest {
            // Arrange
            every {
                deltakerRepository.getKladd(navBruker.personident, tiltakstype.tiltakskode)
            } returns lagretDeltaker

            // Act
            val resultat = service.opprettKladd(tiltakstype.tiltakskode, navBruker.personident)

            // Assert
            resultat shouldBe lagretDeltaker
            verify(exactly = 1) { deltakerRepository.getKladd(navBruker.personident, tiltakstype.tiltakskode) }
            verify(exactly = 0) { deltakerRepository.upsertKladd(any()) }
            verify {
                listOf(
                    navBrukerService,
                    tiltakRepository,
                    gjennomforingRepository,
                    deltakerService,
                    Database,
                    DeltakerStatusRepository,
                ) wasNot Called
            }
        }

        @ParameterizedTest
        @ValueSource(booleans = [false, true])
        fun `oppretter ny enkeltplasskladd med tre skriveoperasjoner i én transaksjon`(harGruppekladd: Boolean) = runTest {
            // Arrange
            val gjennomforing = slot<GjennomforingInsertDbo>()
            val kladd = slot<DeltakerKladdUpsertDbo>()
            val status = slot<DeltakerStatus>()
            var iTransaksjon = false
            val gruppekladd = lagDeltaker(
                navBruker = navBruker,
                status = lagDeltakerStatus(DeltakerStatus.Type.KLADD),
            )
            every {
                deltakerRepository.getKladd(navBruker.personident, tiltakstype.tiltakskode)
            } returns if (harGruppekladd) gruppekladd else null
            coEvery { navBrukerService.get(navBruker.personident) } coAnswers {
                iTransaksjon shouldBe false
                Result.success(navBruker)
            }
            every { tiltakRepository.get(tiltakstype.tiltakskode) } answers {
                iTransaksjon shouldBe false
                tiltakstype
            }
            every { Database.transaction<Unit>(any()) } answers {
                iTransaksjon = true
                try {
                    firstArg<() -> Unit>().invoke()
                } finally {
                    iTransaksjon = false
                }
            }
            every { gjennomforingRepository.upsert(capture(gjennomforing)) } answers { iTransaksjon shouldBe true }
            every { deltakerRepository.upsertKladd(capture(kladd)) } answers { iTransaksjon shouldBe true }
            every { DeltakerStatusRepository.lagreStatus(any(), capture(status)) } answers { iTransaksjon shouldBe true }
            every { deltakerService.getOrThrow(any()) } answers {
                iTransaksjon shouldBe false
                lagretDeltaker
            }

            // Act
            val resultat = service.opprettKladd(tiltakstype.tiltakskode, navBruker.personident)

            // Assert
            resultat shouldBe lagretDeltaker
            gjennomforing.captured shouldBe GjennomforingInsertDbo(
                id = gjennomforing.captured.id,
                type = GjennomforingType.Enkeltplass,
                tiltakId = tiltakstype.id,
                navn = tiltakstype.navn,
                status = GjennomforingStatusType.KLADD,
                oppstart = Oppstartstype.ENKELTPLASS,
                apentForPamelding = false,
                pameldingstype = GjennomforingPameldingType.TRENGER_GODKJENNING,
            )
            kladd.captured shouldBe DeltakerKladdUpsertDbo(
                id = kladd.captured.id,
                navBrukerId = navBruker.personId,
                gjennomforingId = gjennomforing.captured.id,
                bakgrunnsinformasjon = null,
                deltakelsesinnhold = Deltakelsesinnhold(tiltakstype.innhold?.ledetekst, emptyList()),
                kilde = Kilde.KOMET,
                erManueltDeltMedArrangor = false,
            )
            status.captured.type shouldBe DeltakerStatus.Type.KLADD
            coVerifyOrder {
                deltakerRepository.getKladd(navBruker.personident, tiltakstype.tiltakskode)
                navBrukerService.get(navBruker.personident)
                tiltakRepository.get(tiltakstype.tiltakskode)
                Database.transaction<Unit>(any())
                gjennomforingRepository.upsert(gjennomforing.captured)
                deltakerRepository.upsertKladd(kladd.captured)
                DeltakerStatusRepository.lagreStatus(kladd.captured.id, status.captured)
                deltakerService.getOrThrow(kladd.captured.id)
            }
            verify(exactly = 1) { Database.transaction<Unit>(any()) }
        }

        @Test
        fun `feil ved henting av Nav-bruker videreføres før tiltak eller database berøres`() = runTest {
            // Arrange
            val feil = IllegalStateException("Nav-bruker kunne ikke hentes")
            coEvery { navBrukerService.get(navBruker.personident) } returns Result.failure(feil)

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                service.opprettKladd(tiltakstype.tiltakskode, navBruker.personident)
            }

            // Assert
            kastetFeil shouldBe feil
            verify(exactly = 0) { deltakerRepository.upsertKladd(any()) }
            verify {
                listOf(tiltakRepository, gjennomforingRepository, deltakerService, Database, DeltakerStatusRepository) wasNot Called
            }
        }

        @Test
        fun `manglende tiltakstype stopper før en ny kladd lagres`() = runTest {
            // Arrange
            every { tiltakRepository.get(tiltakstype.tiltakskode) } returns null

            // Act
            val feil = shouldThrow<NoSuchElementException> {
                service.opprettKladd(tiltakstype.tiltakskode, navBruker.personident)
            }

            // Assert
            feil.message shouldBe "Fant ikke tiltakstype ${tiltakstype.tiltakskode.name}"
            verify(exactly = 0) { deltakerRepository.upsertKladd(any()) }
            verify { listOf(gjennomforingRepository, deltakerService, Database, DeltakerStatusRepository) wasNot Called }
        }

        @Test
        fun `feil ved lagring av kladd stopper før status lagres og deltaker hentes`() = runTest {
            // Arrange
            val feil = IllegalStateException("Kladd kunne ikke lagres")
            every { deltakerRepository.upsertKladd(any()) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                service.opprettKladd(tiltakstype.tiltakskode, navBruker.personident)
            }

            // Assert
            kastetFeil shouldBe feil
            verify(exactly = 1) { Database.transaction<Unit>(any()) }
            verify(exactly = 1) { gjennomforingRepository.upsert(any<GjennomforingInsertDbo>()) }
            verify { listOf(DeltakerStatusRepository, deltakerService) wasNot Called }
        }

        @Test
        fun `feil ved lagring av status videreføres uten å hente deltaker`() = runTest {
            // Arrange
            val feil = IllegalStateException("Status kunne ikke lagres")
            every { DeltakerStatusRepository.lagreStatus(any(), any()) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                service.opprettKladd(tiltakstype.tiltakskode, navBruker.personident)
            }

            // Assert
            kastetFeil shouldBe feil
            verify(exactly = 1) { gjennomforingRepository.upsert(any<GjennomforingInsertDbo>()) }
            verify(exactly = 1) { deltakerRepository.upsertKladd(any()) }
            verify { deltakerService wasNot Called }
        }
    }
}
