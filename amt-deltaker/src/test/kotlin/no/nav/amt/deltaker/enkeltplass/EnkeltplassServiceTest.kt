@file:Suppress("ktlint:standard:no-wildcard-imports")

package no.nav.amt.deltaker.enkeltplass

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotliquery.Session
import no.nav.amt.deltaker.digitalbruker.DigitalBrukerService
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.navenhet.NavEnhetService
import no.nav.amt.deltaker.repository.OpplaringKategoriseringRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.deltaker.utils.IntegrationTestBase
import no.nav.amt.deltaker.utils.data.TestData
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingDecoratedRequest
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingRequest
import no.nav.amt.internapi.enkeltplass.OppdaterEnkeltplassKladdRequest
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse
import no.nav.amt.lib.models.deltaker.Arrangor
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringValg
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Anskaffelse
import no.nav.amt.lib.models.deltakerliste.GjennomforingStatusType
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.SertifiseringValg
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavBruker
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import no.nav.amt.lib.utils.database.Database
import no.nav.amt.lib.utils.database.Database.transaction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class EnkeltplassServiceTest : IntegrationTestBase() {
    override val deltakerService = mockk<DeltakerService>()
    override val vedtakService = mockk<VedtakService>()
    override val navEnhetService = mockk<NavEnhetService>()
    override val navAnsattService = mockk<NavAnsattService>()
    override val deltakerProducerService = mockk<DeltakerProducerService>()
    override val distribuerEndringService = mockk<DistribuerEndringService>(relaxed = true)
    override val digitalBrukerService = mockk<DigitalBrukerService>()

    @BeforeEach
    fun setup() {
        setupDatabaseMocks()
        setupRepositoryMocks()
        setupNavEnhetOgAnsattMocks()
        setupOpplaringKategoriseringClientMocks()
        stubDefaultDeltakere()
        coEvery { digitalBrukerService.hentFerskErDigital(any()) } returns true
        every {
            deltakerProducerService.produce(
                deltaker = any(),
                forcedUpdate = any(),
                publiserTilDeltakerV1 = any(),
                publiserTilDeltakerEksternV1 = any(),
                publiserTilDeltakerV2 = any(),
            )
        } just Runs
    }

    private fun setupRepositoryMocks() {
        every { gjennomforingRepository.update(any()) } just Runs
        every { deltakerRepository.updateEnkeltplass(any()) } just Runs
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(Database)
        unmockkObject(OpplaringKategoriseringRepoAdapter)
        unmockkObject(PrisinfoRepoAdapter)
    }

    private fun stubDefaultDeltakere() {
        stubDeltaker(kladdDeltakerInTest)
        stubDeltaker(utkastDeltakerInTest)
        stubDeltaker(soktInnDeltakerInTest)
    }

    private fun stubDeltaker(deltaker: Deltaker) {
        every { deltakerService.getOrThrow(deltaker.id) } returns deltaker
    }

    private fun setupDatabaseMocks() {
        mockkObject(Database)
        every { transaction<Any>(any()) } answers {
            val block = firstArg<() -> Any>()
            block()
        }
        every { Database.query<Any>(any()) } answers {
            val block = firstArg<(Session) -> Any>()
            block(mockk<Session>())
        }

        mockkObject(OpplaringKategoriseringRepoAdapter)
        every {
            OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
                gjennomforingId = any(),
                valgteVerdier = any(),
                valgteSertifiseringer = any(),
            )
        } just Runs

        every {
            OpplaringKategoriseringRepoAdapter.hentOpplaringKategoriseringValg(any())
        } returns OpplaringKategoriseringValg(
            valgteKategoriseringer = emptySet(),
            valgteSertifiseringer = emptySet(),
        )

        mockkObject(PrisinfoRepoAdapter)
        every { PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(any(), any()) } returns UUID.randomUUID()
        every { PrisinfoRepoAdapter.hentPrisinfo(any(), null) } returns Anskaffelse(1000)
    }

    private fun setupNavEnhetOgAnsattMocks() {
        coEvery { navEnhetService.hentEllerOpprettNavEnhet(navEnhetInTest.enhetsnummer) } returns navEnhetInTest
        coEvery { navAnsattService.hentEllerOpprettNavAnsatt(navAnsattInTest.navIdent) } returns navAnsattInTest
    }

    private fun setupOpplaringKategoriseringClientMocks() {
        coEvery { opplaringKategoriseringClient.hentOpplaringKategorisering(any()) } returns OpplaringKategoriseringResponse(
            tiltakskode = Tiltakskode.ARBEIDSMARKEDSOPPLAERING,
            alternativer = emptyList(),
        )
    }

    @Nested
    inner class OppdaterKladdTests {
        private val oppdaterKladdRequest = OppdaterEnkeltplassKladdRequest(
            beskrivelse = null,
            prisinformasjon = null,
            startdato = null,
            sluttdato = null,
            arrangorUnderenhet = null,
        )

        @Test
        fun `skal kaste exception for gjennomføring som ikke er enkeltplass`() = runTest {
            // Arrange
            val deltaker = kladdDeltakerInTest.copy(
                gjennomforing = kladdDeltakerInTest.gjennomforing.copy(gjennomforingstype = GjennomforingType.Gruppe),
            )
            stubDeltaker(deltaker)

            // Act & Assert
            shouldThrow<IllegalArgumentException> {
                enkeltplassService.oppdaterKladd(
                    deltakerId = deltaker.id,
                    oppdaterKladdRequest = oppdaterKladdRequest,
                )
            }
        }

        @Test
        fun `skal kaste exception for deltaker som ikke er i KLADD status`() = runTest {
            // Arrange
            stubDeltaker(utkastDeltakerInTest)

            // Act & Assert
            shouldThrow<IllegalArgumentException> {
                enkeltplassService.oppdaterKladd(
                    deltakerId = utkastDeltakerInTest.id,
                    oppdaterKladdRequest = oppdaterKladdRequest,
                )
            }
        }

        @Test
        fun `sertifiseringValg med verdier - sletter eksisterende og lagrer nye`() = runTest {
            // Arrange
            every { gjennomforingRepository.update(any()) } just Runs
            every { deltakerRepository.updateEnkeltplass(any()) } just Runs

            val sertifiseringer = setOf(
                SertifiseringValg(id = 1, navn = "Truckfører T1"),
                SertifiseringValg(id = 2, navn = "Truckfører T2"),
            )
            val request = oppdaterKladdRequest.copy(sertifiseringValg = sertifiseringer)

            // Act
            enkeltplassService.oppdaterKladd(
                deltakerId = kladdDeltakerInTest.id,
                oppdaterKladdRequest = request,
            )

            // Assert
            verify {
                OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
                    gjennomforingId = kladdDeltakerInTest.gjennomforing.id,
                    valgteVerdier = null,
                    valgteSertifiseringer = sertifiseringer,
                )
            }
        }

        @Test
        fun `sertifiseringValg tomt sett - sletter eksisterende uten å lagre nye`() = runTest {
            // Arrange
            every { gjennomforingRepository.update(any()) } just Runs
            every { deltakerRepository.updateEnkeltplass(any()) } just Runs

            val request = oppdaterKladdRequest.copy(sertifiseringValg = emptySet())

            // Act
            enkeltplassService.oppdaterKladd(
                deltakerId = kladdDeltakerInTest.id,
                oppdaterKladdRequest = request,
            )

            // Assert
            verify {
                OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
                    gjennomforingId = kladdDeltakerInTest.gjennomforing.id,
                    valgteVerdier = null,
                    valgteSertifiseringer = emptySet(),
                )
            }
        }

        @Test
        fun `sertifiseringValg null - rører ikke sertifiseringer`() = runTest {
            // Arrange
            every { gjennomforingRepository.update(any()) } just Runs
            every { deltakerRepository.updateEnkeltplass(any()) } just Runs

            val request = oppdaterKladdRequest.copy(sertifiseringValg = null)

            // Act
            enkeltplassService.oppdaterKladd(
                deltakerId = kladdDeltakerInTest.id,
                oppdaterKladdRequest = request,
            )

            // Assert
            verify {
                OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
                    gjennomforingId = kladdDeltakerInTest.gjennomforing.id,
                    valgteVerdier = null,
                    valgteSertifiseringer = null,
                )
            }
        }

        @Test
        fun `skal ikke lagre prisinformasjon når den er null`() = runTest {
            // Arrange
            every { gjennomforingRepository.update(any()) } just Runs
            every { deltakerRepository.updateEnkeltplass(any()) } just Runs

            val request = oppdaterKladdRequest.copy(prisinformasjon = null)

            // Act
            enkeltplassService.oppdaterKladd(
                deltakerId = kladdDeltakerInTest.id,
                oppdaterKladdRequest = request,
            )

            // Assert
            verify(exactly = 0) { PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(any(), any()) }
        }

        @Test
        fun `skal oppdatere prisinformasjon når gitt`() = runTest {
            // Arrange
            every { gjennomforingRepository.update(any()) } just Runs
            every { deltakerRepository.updateEnkeltplass(any()) } just Runs

            val nyPrisinformasjon = Anskaffelse(42)
            val request = oppdaterKladdRequest.copy(prisinformasjon = nyPrisinformasjon)

            // Act
            enkeltplassService.oppdaterKladd(
                deltakerId = kladdDeltakerInTest.id,
                oppdaterKladdRequest = request,
            )

            // Assert
            verify {
                gjennomforingRepository.update(any())
                PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(
                    gjennomforingId = kladdDeltakerInTest.gjennomforing.id,
                    prisinformasjon = nyPrisinformasjon,
                )
            }
        }

        @Test
        fun `skal oppdatere dato-felter når gitt`() = runTest {
            // Arrange
            every { gjennomforingRepository.update(any()) } just Runs
            every { deltakerRepository.updateEnkeltplass(any()) } just Runs

            val startDato = LocalDate.now().plusDays(10)
            val sluttDato = LocalDate.now().plusMonths(3)
            val request = oppdaterKladdRequest.copy(startdato = startDato, sluttdato = sluttDato)

            // Act
            enkeltplassService.oppdaterKladd(
                deltakerId = kladdDeltakerInTest.id,
                oppdaterKladdRequest = request,
            )

            // Assert
            verify { deltakerRepository.updateEnkeltplass(any()) }
        }

        @Test
        fun `skal beholde datoer når de ikke er oppgitt`() = runTest {
            val startdato = LocalDate.of(2026, 1, 1)
            val sluttdato = LocalDate.of(2026, 1, 2)
            val deltaker = kladdDeltakerInTest.copy(
                startdato = startdato,
                sluttdato = sluttdato,
            )
            val request = oppdaterKladdRequest.copy(
                startdato = null,
                sluttdato = null,
            )

            stubDeltaker(deltaker)
            every { gjennomforingRepository.update(any()) } just Runs
            every { deltakerRepository.updateEnkeltplass(any()) } just Runs

            enkeltplassService.oppdaterKladd(
                deltakerId = deltaker.id,
                oppdaterKladdRequest = request,
            )

            verify {
                deltakerRepository.updateEnkeltplass(
                    match {
                        it.startdato == startdato && it.sluttdato == sluttdato
                    },
                )
            }
        }

        @Test
        fun `skal lagre datoer selv om sluttdato er før startdato`() = runTest {
            val startdato = LocalDate.of(2026, 2, 1)
            val sluttdato = LocalDate.of(2026, 1, 1)
            val request = oppdaterKladdRequest.copy(
                startdato = startdato,
                sluttdato = sluttdato,
            )

            enkeltplassService.oppdaterKladd(
                deltakerId = kladdDeltakerInTest.id,
                oppdaterKladdRequest = request,
            )

            verify {
                deltakerRepository.updateEnkeltplass(
                    match { it.startdato == startdato && it.sluttdato == sluttdato },
                )
            }
        }
    }

    @Nested
    inner class DelUtkastMedInnbyggerTests {
        // Complex tests that require database access are in EnkeltplassServiceIntegrationTest

        @Test
        fun `skal kaste exception for gjennomføring som ikke er enkeltplass`() = runTest {
            // Arrange
            val deltaker = kladdDeltakerInTest.copy(
                gjennomforing = kladdDeltakerInTest.gjennomforing.copy(
                    gjennomforingstype = GjennomforingType.Gruppe,
                    status = GjennomforingStatusType.KLADD,
                ),
            )
            stubDeltaker(deltaker)

            // Act & Assert
            shouldThrow<IllegalArgumentException> {
                enkeltplassService.delUtkastMedInnbygger(
                    deltakerId = deltaker.id,
                    decoratedRequest = decoratedRequest,
                )
            }
        }

        @Test
        fun `skal kaste exception for deltaker som ikke er i UTKAST status`() = runTest {
            // Arrange
            stubDeltaker(soktInnDeltakerInTest)

            // Act & Assert
            shouldThrow<IllegalArgumentException> {
                enkeltplassService.delUtkastMedInnbygger(
                    deltakerId = soktInnDeltakerInTest.id,
                    decoratedRequest = decoratedRequest,
                )
            }
        }

        @Test
        fun `skal ikke dele utkast når fersk digitalstatus er false`() = runTest {
            // Arrange
            val deltaker = kladdDeltakerInTest
            coEvery {
                digitalBrukerService.hentFerskErDigital(deltaker.navBruker.personident)
            } returns false

            // Act
            val exception = shouldThrow<IllegalArgumentException> {
                enkeltplassService.delUtkastMedInnbygger(
                    deltakerId = deltaker.id,
                    decoratedRequest = decoratedRequest,
                )
            }

            // Assert
            exception.message shouldBe "Kan ikke dele utkast med en bruker som ikke er digital"
            verify(exactly = 0) { deltakerRepository.updateEnkeltplass(any()) }
            verify(exactly = 0) { gjennomforingRepository.update(any()) }
        }
    }

    @Nested
    inner class OppdaterUtkastTests {
        @Test
        fun `skal oppdatere deltaker og vedtak uten å endre status`() = runTest {
            // Arrange
            val deltaker = kladdDeltakerInTest.copy(
                status = kladdDeltakerInTest.status.copy(
                    type = DeltakerStatus.Type.UTKAST_TIL_PAMELDING,
                ),
            )
            stubDeltaker(deltaker)

            every { arrangorRepository.get(any<String>()) } returns arrangorInTest
            every { deltakerRepository.updateEnkeltplass(any()) } just Runs
            every { gjennomforingRepository.update(any()) } just Runs
            val oppdatertVedtak = TestData.lagVedtak(
                deltakerId = deltaker.id,
                deltakerVedVedtak = deltaker,
                opprettetAv = navAnsattInTest,
                opprettetAvEnhet = navEnhetInTest,
                sistEndretAv = navAnsattInTest,
                sistEndretAvEnhet = navEnhetInTest,
            )
            every { vedtakService.opprettEllerOppdaterVedtak(any(), any(), any(), any(), any()) } returns oppdatertVedtak

            // Act
            val oppdatertDeltaker = enkeltplassService.oppdaterUtkast(
                deltakerId = kladdDeltakerInTest.id,
                decoratedRequest = decoratedRequest,
            )

            // Assert
            verify(exactly = 0) {
                deltakerService.lagreDeltakerStatus(any(), any(), any())
            }
            verify { gjennomforingRepository.update(any()) }
            verify { deltakerRepository.updateEnkeltplass(any()) }
            verify(exactly = 1) { vedtakService.opprettEllerOppdaterVedtak(any(), any(), any(), any(), any()) }
            oppdatertDeltaker.status.type shouldBe DeltakerStatus.Type.UTKAST_TIL_PAMELDING
            oppdatertDeltaker.vedtaksinformasjon?.sistEndretAv shouldBe navAnsattInTest.id
            oppdatertDeltaker.vedtaksinformasjon?.sistEndretAvEnhet shouldBe navEnhetInTest.id
        }

        @Test
        fun `skal kaste exception for gjennomføring som ikke er enkeltplass`() = runTest {
            // Arrange
            val deltaker = kladdDeltakerInTest.copy(
                gjennomforing = kladdDeltakerInTest.gjennomforing.copy(
                    gjennomforingstype = GjennomforingType.Gruppe,
                    status = GjennomforingStatusType.KLADD,
                ),
            )
            stubDeltaker(deltaker)

            // Act & Assert
            shouldThrow<IllegalArgumentException> {
                enkeltplassService.oppdaterUtkast(deltakerId = deltaker.id, decoratedRequest = decoratedRequest)
            }
        }

        @Test
        fun `skal kaste exception for gjennomføring som ikke er i KLADD status`() = runTest {
            // Arrange
            val deltaker = kladdDeltakerInTest.copy(
                gjennomforing = kladdDeltakerInTest.gjennomforing.copy(status = GjennomforingStatusType.GJENNOMFORES),
            )
            stubDeltaker(deltaker)

            // Act & Assert
            shouldThrow<IllegalArgumentException> {
                enkeltplassService.oppdaterUtkast(deltakerId = deltaker.id, decoratedRequest = decoratedRequest)
            }
        }
    }

    companion object {
        private val navEnhetInTest = lagNavEnhet(enhetsnummer = "1234")
        private val navAnsattInTest = lagNavAnsatt(navEnhetId = navEnhetInTest.id)

        private val kladdDeltakerInTest = createKladdDeltaker()
        private val utkastDeltakerInTest = createUtkastDeltaker()
        private val soktInnDeltakerInTest = createSoktInnDeltaker()

        private val pameldingRequestInTest = EnkeltplassPameldingRequest(
            beskrivelse = "Testbeskrivelse",
            arrangorUnderenhet = "987654322",
            startdato = LocalDate.of(2026, 1, 1),
            sluttdato = LocalDate.of(2026, 1, 2),
            prisinformasjon = Anskaffelse(1234),
        )

        private val decoratedRequest = EnkeltplassPameldingDecoratedRequest(
            wrappedRequest = pameldingRequestInTest,
            endretAvEnhet = navEnhetInTest.enhetsnummer,
            endretAv = navAnsattInTest.navIdent,
        )

        private val arrangorInTest = Arrangor(
            id = UUID.randomUUID(),
            organisasjonsnummer = pameldingRequestInTest.arrangorUnderenhet,
            navn = "Test Arrangor",
            overordnetArrangorId = null,
        )

        private fun createBaseDeltaker() = lagDeltaker(
            navBruker = lagNavBruker(
                navEnhetId = navEnhetInTest.id,
                navVeilederId = navAnsattInTest.id,
            ),
            gjennomforing = lagDeltakerliste(
                gjennomforingstype = GjennomforingType.Enkeltplass,
                tiltakstype = TestData.lagTiltakstype(tiltakskode = Tiltakskode.ARBEIDSMARKEDSOPPLAERING),
                status = GjennomforingStatusType.KLADD,
                opplaringKategorisering = TestData.lagOpplaringKategorisering(),
            ),
        )

        fun createKladdDeltaker() = createBaseDeltaker().copy(
            status = lagDeltakerStatus(statusType = DeltakerStatus.Type.KLADD),
        )

        fun createUtkastDeltaker() = createBaseDeltaker().copy(
            id = UUID.randomUUID(),
            status = lagDeltakerStatus(statusType = DeltakerStatus.Type.UTKAST_TIL_PAMELDING),
        )

        fun createSoktInnDeltaker() = createBaseDeltaker().copy(
            id = UUID.randomUUID(),
            status = lagDeltakerStatus(statusType = DeltakerStatus.Type.SOKT_INN),
        )
    }
}
