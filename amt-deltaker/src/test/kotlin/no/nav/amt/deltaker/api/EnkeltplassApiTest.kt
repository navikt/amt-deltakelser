package no.nav.amt.deltaker.api

import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.requestvalidation.ValidationResult
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.Environment
import no.nav.amt.deltaker.application.plugins.OpprettKladdRequestValidator
import no.nav.amt.deltaker.enkeltplass.EnkeltplassKladdService
import no.nav.amt.deltaker.enkeltplass.EnkeltplassOppdateringService
import no.nav.amt.deltaker.enkeltplass.EnkeltplassPameldingService
import no.nav.amt.deltaker.enkeltplass.GjennomforingProducerService
import no.nav.amt.deltaker.extensions.tilVedtaksInformasjon
import no.nav.amt.deltaker.utils.IntegrationTestBase
import no.nav.amt.deltaker.utils.data.TestData
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.deltaker.veileder.lagInnsok
import no.nav.amt.internapi.DeltakerIdResponse
import no.nav.amt.internapi.deltaker.response.DeltakerResponse
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingDecoratedRequest
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingRequest
import no.nav.amt.internapi.enkeltplass.EnkeltplassTilbakekallPrisinfoRequest
import no.nav.amt.internapi.enkeltplass.OppdaterEnkeltplassKladdRequest
import no.nav.amt.internapi.enkeltplass.OpprettKladdEnkeltplassRequest
import no.nav.amt.internapi.hendelse.Hendelse
import no.nav.amt.internapi.hendelse.HendelseAnsvarlig
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Anskaffelse
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import no.nav.amt.lib.utils.database.Database
import no.nav.amt.lib.utils.objectMapper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import tools.jackson.databind.node.ObjectNode
import java.time.LocalDate
import java.util.UUID

class EnkeltplassApiTest : IntegrationTestBase() {
    override val enkeltplassKladdService = mockk<EnkeltplassKladdService>()
    override val enkeltplassOppdateringService = mockk<EnkeltplassOppdateringService>()
    override val enkeltplassPameldingService = mockk<EnkeltplassPameldingService>()
    override val opprettKladdRequestValidator = mockk<OpprettKladdRequestValidator>()
    override val gjennomforingProducerService = mockk<GjennomforingProducerService>()

    @Nested
    inner class OpprettKladdTests {
        private val opprettEnkeltplassKladdRequest = OpprettKladdEnkeltplassRequest(Tiltakskode.ARBEIDSMARKEDSOPPLAERING, "1234")

        @Test
        fun `opprett enkeltplasskladd - mangler token - returnerer Unauthorized`() {
            withTestApplicationContext { client ->
                client.post("/enkeltplass/opprett-kladd") { setBody("foo") }.status shouldBe HttpStatusCode.Unauthorized
            }
        }

        @Test
        fun `opprett enkeltplasskladd - har tilgang - returnerer deltakerId`() {
            val deltaker = lagDeltaker()

            coEvery { opprettKladdRequestValidator.validateRequest(any()) } returns ValidationResult.Valid
            coEvery {
                enkeltplassKladdService.opprettKladd(
                    tiltakskode = any<Tiltakskode>(),
                    personident = any(),
                )
            } returns deltaker

            withTestApplicationContext { client ->
                val response = client.post("/enkeltplass/opprett-kladd") {
                    postRequest(opprettEnkeltplassKladdRequest)
                }

                response.status shouldBe HttpStatusCode.OK
                response.bodyAsText() shouldBe objectMapper.writeValueAsString(
                    DeltakerIdResponse(
                        deltaker.id,
                    ),
                )
            }
        }
    }

    @Nested
    inner class OppdaterKladdTests {
        private val oppdaterEnkeltplassKladdRequest = OppdaterEnkeltplassKladdRequest(
            beskrivelse = "beskrivelse",
            arrangorUnderenhet = "987654322",
            startdato = LocalDate.now(),
            sluttdato = LocalDate.now().plusDays(1),
            prisinformasjon = null, // TODO
        )

        @Test
        fun `oppdater enkeltplasskladd - mangler token - returnerer Unauthorized`() {
            withTestApplicationContext { client ->
                client
                    .post("/enkeltplass/oppdater-kladd/${UUID.randomUUID()}") { setBody("foo") }
                    .status shouldBe HttpStatusCode.Unauthorized
            }
        }

        @Test
        fun `oppdater enkeltplasskladd - har tilgang - returnerer OK`() = runTest {
            // Arrange
            val deltakerInTest = lagDeltaker()

            coEvery { opprettKladdRequestValidator.validateRequest(any()) } returns ValidationResult.Valid
            coEvery {
                enkeltplassOppdateringService.oppdaterKladd(
                    deltakerId = deltakerInTest.id,
                    oppdaterKladdRequest = any(),
                )
            } just Runs

            // Act
            val response = withTestApplicationContext { client ->
                client.post("/enkeltplass/oppdater-kladd/${deltakerInTest.id}") {
                    postRequest(oppdaterEnkeltplassKladdRequest)
                }
            }

            // Assert
            response.status shouldBe HttpStatusCode.OK
        }
    }

    @Nested
    inner class UtkastTests {
        private val pameldingRequest = EnkeltplassPameldingRequest(
            beskrivelse = "beskrivelse",
            arrangorUnderenhet = "987654322",
            startdato = LocalDate.now(),
            sluttdato = LocalDate.now().plusDays(1),
            prisinformasjon = Anskaffelse(
                pris = 42,
            ),
        )

        private val decoratedRequest = EnkeltplassPameldingDecoratedRequest(
            endretAv = "123456789",
            endretAvEnhet = "1234",
            wrappedRequest = pameldingRequest,
        )

        @Test
        fun `oppdater utkast - mangler token - returnerer Unauthorized`() {
            withTestApplicationContext { client ->
                client
                    .post("/enkeltplass/utkast/${UUID.randomUUID()}") { setBody("foo") }
                    .status shouldBe HttpStatusCode.Unauthorized
            }
        }

        @Test
        fun `oppdater utkast - har tilgang - returnerer deltaker`() = runTest {
            // Arrange
            val tempDeltaker = lagDeltaker()

            val vedtakInTest = lagVedtak(
                deltakerVedVedtak = tempDeltaker,
                opprettetAv = lagNavAnsatt(id = tempDeltaker.navBruker.navVeilederId.shouldNotBeNull()),
                opprettetAvEnhet = lagNavEnhet(id = tempDeltaker.navBruker.navEnhetId.shouldNotBeNull()),
                sistEndretAv = lagNavAnsatt(id = tempDeltaker.navBruker.navVeilederId.shouldNotBeNull()),
                sistEndretAvEnhet = lagNavEnhet(id = tempDeltaker.navBruker.navEnhetId.shouldNotBeNull()),
            )

            val deltakerInTest = tempDeltaker.copy(
                vedtaksinformasjon = vedtakInTest.tilVedtaksInformasjon(),
            )

            coEvery { opprettKladdRequestValidator.validateRequest(any()) } returns ValidationResult.Valid
            coEvery {
                enkeltplassOppdateringService.oppdaterUtkast(
                    deltakerId = deltakerInTest.id,
                    decoratedRequest = any(),
                )
            } returns deltakerInTest

            // responseBuilder mocks
            every {
                navAnsattRepository.getManyById(setOf(deltakerInTest.navBruker.navVeilederId.shouldNotBeNull()))
            } returns listOf(lagNavAnsatt(id = deltakerInTest.navBruker.navVeilederId.shouldNotBeNull()))
            every {
                navEnhetRepository.getMany(setOf(deltakerInTest.navBruker.navEnhetId.shouldNotBeNull()))
            } returns listOf(lagNavEnhet(id = deltakerInTest.navBruker.navEnhetId.shouldNotBeNull()))

            every {
                innsokRepository.getForDeltaker(deltakerInTest.id)
            } returns TestData.lagInnsok(deltakerInTest)

            every {
                deltakerRepository.getDeltakelserForLaaseSjekk(
                    personIdenter = setOf(deltakerInTest.navBruker.personident),
                    gjennomforingId = deltakerInTest.gjennomforing.id,
                )
            } returns mapOf(
                deltakerInTest.navBruker.personident to listOf(
                    no.nav.amt.deltaker.repository.DeltakelseLaaseInfo(
                        id = deltakerInTest.id,
                        personident = deltakerInTest.navBruker.personident,
                        statusType = deltakerInTest.status.type,
                        statusGyldigFra = deltakerInTest.status.gyldigFra,
                        vedtakFattet = null,
                        innsoektDatoFraArena = null,
                    ),
                ),
            )

            every { forslagRepository.getForDeltaker(deltakerInTest.id) } returns emptyList()
            coEvery { distribusjonClient.digitalBruker(any()) } returns true
            every { deltakerEndringRepository.getForDeltaker(deltakerInTest.id) } returns emptyList()
            every { vedtakRepository.getForDeltaker(deltakerInTest.id) } returns null
            every { vurderingRepository.getForDeltaker(deltakerInTest.id) } returns emptyList()
            every { endringFraArrangorRepository.getForDeltaker(deltakerInTest.id) } returns emptyList()
            every { importertFraArenaRepository.getForDeltaker(deltakerInTest.id) } returns null
            every { endringFraTiltakskoordinatorRepository.getForDeltaker(deltakerInTest.id) } returns emptyList()
            every { deltakerRepository.getSoktInnDato(any()) } returns null

            // Act
            val response = withTestApplicationContext { client ->
                client.post("/enkeltplass/utkast/${deltakerInTest.id}") {
                    postRequest(decoratedRequest)
                }
            }

            // Assert
            response.status shouldBe HttpStatusCode.OK
            response.body<DeltakerResponse>().id shouldBe deltakerInTest.id
        }
    }

    @Nested
    inner class MeldPaaDirekteTests {
        @Test
        fun `mangler token - returnerer Unauthorized`() {
            withTestApplicationContext { client ->
                client
                    .post("/enkeltplass/utkast/${UUID.randomUUID()}/meld-paa-direkte")
                    .status shouldBe HttpStatusCode.Unauthorized
            }
        }

        @Test
        fun `skal melde på deltaker direkte`() = runTest {
            // Arrange
            val deltakerInTest = lagDeltaker()

            val request = EnkeltplassPameldingRequest(
                beskrivelse = "Testbeskrivelse",
                arrangorUnderenhet = "987654322",
                startdato = LocalDate.now(),
                sluttdato = LocalDate.now(),
                prisinformasjon = Anskaffelse(
                    pris = 42,
                ),
            )

            val decoratedRequest = EnkeltplassPameldingDecoratedRequest(
                wrappedRequest = request,
                endretAvEnhet = "1234",
                endretAv = "123456789",
            )

            coEvery {
                enkeltplassPameldingService.meldPaaDirekte(
                    deltakerId = deltakerInTest.id,
                    decoratedRequest = decoratedRequest,
                )
            } just Runs

            // Act
            val response = withTestApplicationContext { client ->
                client
                    .post("/enkeltplass/utkast/${deltakerInTest.id}/meld-paa-direkte") {
                        postRequest(decoratedRequest)
                    }
            }

            // Assert
            response.status shouldBe HttpStatusCode.OK

            coVerify {
                enkeltplassPameldingService.meldPaaDirekte(
                    deltakerId = deltakerInTest.id,
                    decoratedRequest = decoratedRequest,
                )
            }
        }

        @Test
        fun `sluttdato før startdato gir BadRequest`() = runTest {
            // Arrange
            val deltakerInTest = lagDeltaker()
            val validRequest = EnkeltplassPameldingDecoratedRequest(
                wrappedRequest = EnkeltplassPameldingRequest(
                    beskrivelse = "Testbeskrivelse",
                    arrangorUnderenhet = "987654322",
                    startdato = LocalDate.now(),
                    sluttdato = LocalDate.now().plusDays(1),
                    prisinformasjon = Anskaffelse(pris = 42),
                ),
                endretAvEnhet = "1234",
                endretAv = "123456789",
            )

            // Bygger en ugyldig JSON-body (sluttdato før startdato) fordi
            // EnkeltplassPameldingRequest sin init-blokk hindrer oss i å konstruere den direkte.
            val invalidRequestJson = objectMapper.valueToTree<ObjectNode>(validRequest).apply {
                (get("wrappedRequest") as ObjectNode).put(
                    "sluttdato",
                    validRequest.wrappedRequest.startdato
                        .minusDays(1)
                        .toString(),
                )
            }

            // Act
            val response = withTestApplicationContext { client ->
                client.post("/enkeltplass/utkast/${deltakerInTest.id}/meld-paa-direkte") {
                    postRequest(invalidRequestJson)
                }
            }

            // Assert
            response.status shouldBe HttpStatusCode.BadRequest
            coVerify(exactly = 0) {
                enkeltplassPameldingService.meldPaaDirekte(
                    deltakerId = any(),
                    decoratedRequest = any(),
                )
            }
        }
    }

    @Nested
    inner class TilbakekallPrisendringTests {
        @BeforeEach
        fun setup() {
            mockkObject(Database)
            every { Database.transaction<Any>(any()) } answers {
                firstArg<() -> Any>().invoke()
            }
        }

        @AfterEach
        fun cleanup() = unmockkObject(Database)

        @Test
        fun `mangler token - returnerer Unauthorized`() {
            withTestApplicationContext { client ->
                client
                    .post("/enkeltplass/tilbakekall-prisendring/${UUID.randomUUID()}")
                    .status shouldBe HttpStatusCode.Unauthorized
            }
        }

        @Test
        fun `skal tilbakekalle prisendring`() = runTest {
            // Arrange
            val deltakerInTest = lagDeltaker()
            val navEnhetInTest = lagNavEnhet()
            val navAnsattInTest = lagNavAnsatt(navEnhetId = navEnhetInTest.id)
            val prisinformasjonId = UUID.randomUUID()

            every { navAnsattRepository.get(any<String>()) } returns navAnsattInTest
            every { navEnhetRepository.get(navEnhetInTest.id) } returns navEnhetInTest
            every { deltakerRepository.get(deltakerInTest.id) } returns deltakerInTest
            every {
                gjennomforingProducerService.produserTilbakekallPrisendring(
                    deltakerId = deltakerInTest.id,
                    endretAvNavIdent = "~endretAv~",
                )
            } returns prisinformasjonId

            val request = EnkeltplassTilbakekallPrisinfoRequest(
                endretAv = "~endretAv~",
            )

            // Act
            val response = withTestApplicationContext { client ->
                client
                    .post("/enkeltplass/tilbakekall-prisendring/${deltakerInTest.id}") {
                        postRequest(request)
                    }
            }

            // Assert
            response.status shouldBe HttpStatusCode.OK

            verify {
                gjennomforingProducerService.produserTilbakekallPrisendring(
                    deltakerId = deltakerInTest.id,
                    endretAvNavIdent = "~endretAv~",
                )
            }

            val hendelseSlot = slot<Hendelse>()
            verify {
                outboxService.insertRecord(
                    key = deltakerInTest.id,
                    value = capture(hendelseSlot),
                    topic = Environment.DELTAKER_HENDELSE_TOPIC,
                    suppressOutsideTxWarning = false,
                )
            }

            hendelseSlot.captured.payload shouldBe HendelseType.EnkeltplassTilbakekallPrisendring(prisinformasjonId)
            (hendelseSlot.captured.ansvarlig as HendelseAnsvarlig.NavVeileder).let {
                it.id shouldBe navAnsattInTest.id
                it.navIdent shouldBe navAnsattInTest.navIdent
                it.enhet.id shouldBe navEnhetInTest.id
                it.enhet.enhetsnummer shouldBe navEnhetInTest.enhetsnummer
            }
        }
    }
}
