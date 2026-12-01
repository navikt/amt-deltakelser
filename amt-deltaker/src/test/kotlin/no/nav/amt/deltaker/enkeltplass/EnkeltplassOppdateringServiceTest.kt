package no.nav.amt.deltaker.enkeltplass

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.extensions.tilVedtaksInformasjon
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.navenhet.NavEnhetService
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorService
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagTiltakstype
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingDecoratedRequest
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingRequest
import no.nav.amt.internapi.enkeltplass.OppdaterEnkeltplassKladdRequest
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.internapi.hendelse.UtkastDto
import no.nav.amt.lib.ktor.clients.kodeverk.OpplaringKategoriseringClient
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Anskaffelse
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.testing.utils.TestData.lagArrangor
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import no.nav.amt.lib.utils.database.Database
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.util.UUID

class EnkeltplassOppdateringServiceTest {
    private val deltakerRepository = mockk<DeltakerRepository>()
    private val deltakerService = mockk<DeltakerService>()
    private val gjennomforingRepository = mockk<GjennomforingRepository>()
    private val navEnhetService = mockk<NavEnhetService>()
    private val navAnsattService = mockk<NavAnsattService>()
    private val lagringService = mockk<EnkeltplassLagringService>()
    private val arrangorService = mockk<ArrangorService>()
    private val kategoriseringClient = mockk<OpplaringKategoriseringClient>()
    private val deltakerProducerService = mockk<DeltakerProducerService>()
    private val distribuerEndringService = mockk<DistribuerEndringService>()
    private val service = EnkeltplassOppdateringService(
        deltakerRepository = deltakerRepository,
        deltakerService = deltakerService,
        gjennomforingRepository = gjennomforingRepository,
        navEnhetService = navEnhetService,
        navAnsattService = navAnsattService,
        enkeltplassLagringService = lagringService,
        arrangorService = arrangorService,
        opplaringKategoriseringClient = kategoriseringClient,
        deltakerProducerService = deltakerProducerService,
        distribuerEndringService = distribuerEndringService,
    )
    private val navEnhet = lagNavEnhet()
    private val navAnsatt = lagNavAnsatt(navEnhetId = navEnhet.id)
    private val arrangor = lagArrangor().copy(organisasjonsnummer = "987654322")
    private val deltaker = lagDeltaker(
        gjennomforing = lagDeltakerliste(
            gjennomforingstype = GjennomforingType.Enkeltplass,
            tiltakstype = lagTiltakstype(Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING),
            arrangor = arrangor,
        ),
        status = lagDeltakerStatus(DeltakerStatus.Type.KLADD),
        startdato = LocalDate.of(2027, 1, 1),
        sluttdato = LocalDate.of(2027, 6, 1),
    )
    private val kladdRequest = OppdaterEnkeltplassKladdRequest(
        beskrivelse = null,
        arrangorUnderenhet = null,
        startdato = null,
        sluttdato = null,
    )
    private val utkastRequest = EnkeltplassPameldingDecoratedRequest(
        endretAv = navAnsatt.navIdent,
        endretAvEnhet = navEnhet.enhetsnummer,
        wrappedRequest = EnkeltplassPameldingRequest(
            beskrivelse = "Oppdatert innhold",
            arrangorUnderenhet = arrangor.organisasjonsnummer,
            startdato = LocalDate.of(2027, 2, 1),
            sluttdato = LocalDate.of(2027, 5, 1),
            prisinformasjon = Anskaffelse(1234),
            kodeverkValg = emptySet(),
            sertifiseringValg = emptySet(),
            dagerPerUke = 3,
        ),
    )
    private val kategorisering = OpplaringKategoriseringResponse(
        tiltakskode = deltaker.gjennomforing.tiltakstype.tiltakskode,
        alternativer = emptyList(),
    )
    private val lagretOppdatering = slot<EnkeltplassDeltakerUpdateDbo>()
    private val hendelsebygger = slot<(UtkastDto) -> HendelseType>()
    private var iTransaksjon = false

    @BeforeEach
    fun setup() {
        mockkObject(Database)
        every { Database.transaction<Deltaker>(any()) } answers {
            iTransaksjon = true
            try {
                firstArg<() -> Deltaker>().invoke()
            } finally {
                iTransaksjon = false
            }
        }
        coEvery { kategoriseringClient.hentOpplaringKategorisering(kategorisering.tiltakskode) } coAnswers {
            iTransaksjon shouldBe false
            kategorisering
        }
        coEvery { navEnhetService.hentEllerOpprettNavEnhet(navEnhet.enhetsnummer) } coAnswers {
            iTransaksjon shouldBe false
            navEnhet
        }
        coEvery { navAnsattService.hentEllerOpprettNavAnsatt(navAnsatt.navIdent) } coAnswers {
            iTransaksjon shouldBe false
            navAnsatt
        }
        every { gjennomforingRepository.update(any()) } answers { iTransaksjon shouldBe true }
        every { deltakerRepository.updateEnkeltplass(capture(lagretOppdatering)) } answers { iTransaksjon shouldBe true }
        every { lagringService.lagreKategoriseringOgPrisinfo(any(), any(), any(), any(), any()) } answers {
            iTransaksjon shouldBe true
        }
        every { distribuerEndringService.produceHendelseForUtkast(any(), any(), any(), capture(hendelsebygger)) } answers {
            iTransaksjon shouldBe true
        }
        every { deltakerProducerService.produce(any(), any(), any(), any(), any()) } answers { iTransaksjon shouldBe true }
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(Database)
    }

    @Nested
    inner class OppdaterKladd {
        @ParameterizedTest
        @ValueSource(booleans = [false, true])
        fun `beholder manglende datoer og tillater sluttdato før startdato i kladd`(harDatoer: Boolean) = runTest {
            // Arrange
            val oppdatert = stubDeltakere(deltaker)
            val request = kladdRequest.copy(
                startdato = if (harDatoer) LocalDate.of(2027, 6, 1) else null,
                sluttdato = if (harDatoer) LocalDate.of(2027, 1, 1) else null,
            )

            // Act
            service.oppdaterKladd(deltaker.id, request)

            // Assert
            lagretOppdatering.captured.startdato shouldBe (request.startdato ?: deltaker.startdato)
            lagretOppdatering.captured.sluttdato shouldBe (request.sluttdato ?: deltaker.sluttdato)
            lagretOppdatering.captured.dagerPerUke shouldBe null
            coVerifyOrder {
                deltakerService.getOrThrow(deltaker.id)
                kategoriseringClient.hentOpplaringKategorisering(kategorisering.tiltakskode)
                Database.transaction<Deltaker>(any())
                gjennomforingRepository.update(EnkeltplassGjennomforingUpdateDbo(deltaker.gjennomforing.id, null))
                deltakerRepository.updateEnkeltplass(lagretOppdatering.captured)
                lagringService.lagreKategoriseringOgPrisinfo(deltaker.gjennomforing.id, null, null, null, kategorisering)
                deltakerService.getOrThrow(oppdatert.id)
            }
            verify(exactly = 1) { Database.transaction<Deltaker>(any()) }
            verify {
                listOf(arrangorService, navEnhetService, navAnsattService, distribuerEndringService, deltakerProducerService) wasNot
                    Called
            }
            verify(exactly = 0) { lagringService.lagreVedtakIkkeFattet(any(), any(), any()) }
        }

        @ParameterizedTest
        @ValueSource(booleans = [false, true])
        fun `henter arrangør bare når organisasjonsnummeret er endret`(erEndret: Boolean) = runTest {
            // Arrange
            stubDeltakere(deltaker)
            val valgtArrangor = if (erEndret) {
                arrangor.copy(id = UUID.randomUUID(), organisasjonsnummer = "123456785")
            } else {
                arrangor
            }
            coEvery { arrangorService.hentArrangor(valgtArrangor.organisasjonsnummer) } coAnswers {
                iTransaksjon shouldBe false
                valgtArrangor
            }

            // Act
            service.oppdaterKladd(deltaker.id, kladdRequest.copy(arrangorUnderenhet = valgtArrangor.organisasjonsnummer))

            // Assert
            verify(exactly = 1) {
                gjennomforingRepository.update(EnkeltplassGjennomforingUpdateDbo(deltaker.gjennomforing.id, valgtArrangor.id))
            }
            if (erEndret) {
                coVerifyOrder {
                    arrangorService.hentArrangor(valgtArrangor.organisasjonsnummer)
                    kategoriseringClient.hentOpplaringKategorisering(kategorisering.tiltakskode)
                    Database.transaction<Deltaker>(any())
                }
            } else {
                verify { arrangorService wasNot Called }
            }
        }
    }

    @Nested
    inner class OppdaterUtkast {
        @Test
        fun `lagrer vedtak og publiserer endring i samme transaksjon uten statusendring`() = runTest {
            // Arrange
            val opprinnelig = deltaker.copy(status = lagDeltakerStatus(DeltakerStatus.Type.UTKAST_TIL_PAMELDING))
            val oppdatert = stubDeltakere(opprinnelig)
            val medVedtak = oppdatert.copy(
                vedtaksinformasjon = lagVedtak(
                    deltakerVedVedtak = oppdatert,
                    opprettetAv = navAnsatt,
                    opprettetAvEnhet = navEnhet,
                ).tilVedtaksInformasjon(),
            )
            every { lagringService.lagreVedtakIkkeFattet(oppdatert, navAnsatt, navEnhet) } answers {
                iTransaksjon shouldBe true
                medVedtak
            }
            val utkast = mockk<UtkastDto>()
            val request = utkastRequest.wrappedRequest

            // Act
            val resultat = service.oppdaterUtkast(deltaker.id, utkastRequest)

            // Assert
            resultat shouldBe medVedtak
            resultat.status shouldBe opprinnelig.status
            lagretOppdatering.captured.startdato shouldBe request.startdato
            lagretOppdatering.captured.sluttdato shouldBe request.sluttdato
            lagretOppdatering.captured.dagerPerUke shouldBe 3F
            hendelsebygger.captured(utkast) shouldBe HendelseType.EndreUtkast(utkast)
            coVerifyOrder {
                deltakerService.getOrThrow(opprinnelig.id)
                navEnhetService.hentEllerOpprettNavEnhet(navEnhet.enhetsnummer)
                navAnsattService.hentEllerOpprettNavAnsatt(navAnsatt.navIdent)
                kategoriseringClient.hentOpplaringKategorisering(kategorisering.tiltakskode)
                Database.transaction<Deltaker>(any())
                gjennomforingRepository.update(EnkeltplassGjennomforingUpdateDbo(deltaker.gjennomforing.id, arrangor.id))
                deltakerRepository.updateEnkeltplass(lagretOppdatering.captured)
                lagringService.lagreKategoriseringOgPrisinfo(
                    deltaker.gjennomforing.id,
                    request.kodeverkValg,
                    request.sertifiseringValg,
                    request.prisinformasjon,
                    kategorisering,
                )
                deltakerService.getOrThrow(oppdatert.id)
                lagringService.lagreVedtakIkkeFattet(oppdatert, navAnsatt, navEnhet)
                distribuerEndringService.produceHendelseForUtkast(medVedtak, navAnsatt, navEnhet, any())
                deltakerProducerService.produce(medVedtak)
            }
            verify(exactly = 1) { Database.transaction<Deltaker>(any()) }
            verify(exactly = 0) { deltakerService.lagreDeltakerStatus(any(), any(), any()) }
            verify { arrangorService wasNot Called }
            iTransaksjon shouldBe false
        }

        @ParameterizedTest
        @EnumSource(value = DeltakerStatus.Type::class, names = ["KLADD", "SOKT_INN"])
        fun `avviser annen deltakerstatus før oppslag og lagring`(status: DeltakerStatus.Type) = runTest {
            // Arrange
            every { deltakerService.getOrThrow(deltaker.id) } returns deltaker.copy(status = lagDeltakerStatus(status))

            // Act
            val feil = shouldThrow<IllegalArgumentException> {
                service.oppdaterUtkast(deltaker.id, utkastRequest)
            }

            // Assert
            feil.message shouldBe
                "Oppdatering av utkast kan kun benyttes for deltaker med status ${DeltakerStatus.Type.UTKAST_TIL_PAMELDING}. " +
                "Deltaker ${deltaker.id} har status $status"
            verify {
                listOf(
                    Database,
                    navEnhetService,
                    navAnsattService,
                    kategoriseringClient,
                    gjennomforingRepository,
                    deltakerRepository,
                ) wasNot
                    Called
            }
        }

        @Test
        fun `viderefører lagringsfeil uten å lagre vedtak eller publisere`() = runTest {
            // Arrange
            stubDeltakere(deltaker.copy(status = lagDeltakerStatus(DeltakerStatus.Type.UTKAST_TIL_PAMELDING)))
            val feil = IllegalStateException("Kategorisering kunne ikke lagres")
            every { lagringService.lagreKategoriseringOgPrisinfo(any(), any(), any(), any(), any()) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                service.oppdaterUtkast(deltaker.id, utkastRequest)
            }

            // Assert
            kastetFeil shouldBe feil
            verify(exactly = 1) { deltakerService.getOrThrow(deltaker.id) }
            verify(exactly = 0) { lagringService.lagreVedtakIkkeFattet(any(), any(), any()) }
            verify { listOf(distribuerEndringService, deltakerProducerService) wasNot Called }
            iTransaksjon shouldBe false
        }

        @Test
        fun `viderefører vedtaksfeil uten å publisere`() = runTest {
            // Arrange
            stubDeltakere(deltaker.copy(status = lagDeltakerStatus(DeltakerStatus.Type.UTKAST_TIL_PAMELDING)))
            val feil = IllegalStateException("Vedtak kunne ikke lagres")
            every { lagringService.lagreVedtakIkkeFattet(any(), any(), any()) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                service.oppdaterUtkast(deltaker.id, utkastRequest)
            }

            // Assert
            kastetFeil shouldBe feil
            verify(exactly = 2) { deltakerService.getOrThrow(deltaker.id) }
            verify { listOf(distribuerEndringService, deltakerProducerService) wasNot Called }
            iTransaksjon shouldBe false
        }
    }

    private fun stubDeltakere(opprinnelig: Deltaker): Deltaker {
        val oppdatert = opprinnelig.copy(sistEndret = opprinnelig.sistEndret.plusSeconds(1))
        var antallOppslag = 0
        every { deltakerService.getOrThrow(opprinnelig.id) } answers {
            antallOppslag++
            iTransaksjon shouldBe (antallOppslag > 1)
            if (antallOppslag == 1) opprinnelig else oppdatert
        }
        return oppdatert
    }
}
