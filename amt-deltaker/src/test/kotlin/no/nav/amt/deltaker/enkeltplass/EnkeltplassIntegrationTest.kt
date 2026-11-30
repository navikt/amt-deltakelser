package no.nav.amt.deltaker.enkeltplass

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.Environment
import no.nav.amt.deltaker.kafka.payload.DeltakerEksternV1Dto
import no.nav.amt.deltaker.kafka.payload.DeltakerV1Dto
import no.nav.amt.deltaker.repository.DeltakerStatusRepository
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.tiltak.TiltakRepository
import no.nav.amt.deltaker.utils.IntegrationTestWithDbBase
import no.nav.amt.deltaker.utils.assertNotProduced
import no.nav.amt.deltaker.utils.assertProduced
import no.nav.amt.deltaker.utils.assertProducedHendelse
import no.nav.amt.deltaker.utils.data.TestData
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingDecoratedRequest
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingRequest
import no.nav.amt.internapi.enkeltplass.OppdaterEnkeltplassKladdRequest
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Innhold
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringType
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Anskaffelse
import no.nav.amt.lib.models.deltakerliste.GjennomforingPameldingType
import no.nav.amt.lib.models.deltakerliste.GjennomforingStatusType
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.Oppstartstype
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.models.kafka.AmtGjennomforingPayload
import no.nav.amt.lib.models.kafka.DeltakerKafkaPayload
import no.nav.amt.lib.models.person.NavBruker
import no.nav.amt.lib.testing.shouldBeCloseTo
import no.nav.amt.lib.testing.utils.TestData.lagArrangor
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavBruker
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class EnkeltplassIntegrationTest : IntegrationTestWithDbBase() {
    val sistEndretAvNavEnhet = lagNavEnhet()
    val sistEndretAvNavAnsatt = lagNavAnsatt(navEnhetId = sistEndretAvNavEnhet.id)
    val navBrukerInTest: NavBruker = lagNavBruker(
        navVeilederId = sistEndretAvNavAnsatt.id,
        navEnhetId = sistEndretAvNavEnhet.id,
    )

    val tiltakInTest = TestData.lagTiltakstype(Tiltakskode.ARBEIDSMARKEDSOPPLAERING)

    @BeforeEach
    fun setup() {
        navEnhetRepository.upsert(sistEndretAvNavEnhet)
        navAnsattRepository.upsert(sistEndretAvNavAnsatt)
        navBrukerRepository.upsert(navBrukerInTest)

        sistEndretAvNavAnsatt.navEnhetId?.let {
            coEvery { personServiceClient.hentNavEnhet(it) } returns lagNavEnhet(it)
        }

        coEvery { personServiceClient.hentNavEnhet(sistEndretAvNavEnhet.id) } returns sistEndretAvNavEnhet
        coEvery { personServiceClient.hentNavAnsatt(sistEndretAvNavAnsatt.id) } returns sistEndretAvNavAnsatt
        coEvery { personServiceClient.hentNavBruker(navBrukerInTest.personident) } returns navBrukerInTest

        coEvery { opplaringKategoriseringClient.hentOpplaringKategorisering(any()) } returns OpplaringKategoriseringResponse(
            tiltakskode = Tiltakskode.ARBEIDSMARKEDSOPPLAERING,
            alternativer = emptyList(),
            sertifiseringValg = emptySet(),
        )

        TiltakRepository().upsert(tiltakInTest)
    }

    @Nested
    inner class OpprettKladdTests {
        @Test
        fun `opprettKladd - returnerer ny deltakerId`() = runTest {
            val deltaker = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )

            assertSoftly(deltaker) {
                id shouldBe deltaker.id
                startdato shouldBe null
                sluttdato shouldBe null
                dagerPerUke shouldBe null
                deltakelsesprosent shouldBe null
                bakgrunnsinformasjon shouldBe null
                vedtaksinformasjon shouldBe null
                sistEndret shouldBeCloseTo LocalDateTime.now()
                kilde shouldBe Kilde.KOMET
                erManueltDeltMedArrangor shouldBe false
                opprettet shouldBeCloseTo LocalDateTime.now()
            }

            assertSoftly(deltaker.status) {
                type shouldBe DeltakerStatus.Type.KLADD
            }

            assertSoftly(deltaker.gjennomforing) {
                gjennomforingstype shouldBe GjennomforingType.Enkeltplass
                tiltakstype shouldBe tiltakInTest
                navn shouldBe tiltakInTest.navn
                startDato shouldBe null
                sluttDato shouldBe null
                oppstart shouldBe Oppstartstype.ENKELTPLASS
                apentForPamelding shouldBe false
                oppmoteSted shouldBe null
                pameldingstype shouldBe GjennomforingPameldingType.TRENGER_GODKJENNING
                status shouldBe GjennomforingStatusType.KLADD
            }
        }

        @Test
        fun `opprettKladd - det finnes allerede kladd på samme enkeltplass tiltakstype - returnerer samme deltakerId`() = runTest {
            val deltaker = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )

            val deltaker2 = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )
            deltaker2.id shouldBe deltaker.id
        }
    }

    @Nested
    inner class OppdaterKladdTests {
        @Test
        fun `oppdaterKladd - lagrer kladd`() = runTest {
            // Arrange
            val deltakerInserted = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )
            val dagerPerUke = 3

            val arrangorInTest = lagArrangor()
            arrangorRepository.upsert(arrangorInTest)

            val expectedDeltaker = EnkeltplassDeltakerUpdateDbo(
                id = deltakerInserted.id,
                startdato = deltakerInserted.startdato,
                sluttdato = deltakerInserted.sluttdato,
                deltakelsesinnhold = Deltakelsesinnhold(
                    ledetekst = deltakerInserted.gjennomforing.tiltakstype.innhold
                        ?.ledetekst,
                    innhold = listOf(Innhold.createFritekstInnhold("Beskrivelse")),
                ),
                dagerPerUke = dagerPerUke.toFloat(),
            )

            val oppdaterKladdRequest = OppdaterEnkeltplassKladdRequest(
                beskrivelse = expectedDeltaker.deltakelsesinnhold
                    .shouldNotBeNull()
                    .innhold
                    .first()
                    .beskrivelse,
                startdato = expectedDeltaker.startdato,
                sluttdato = expectedDeltaker.sluttdato,
                arrangorUnderenhet = arrangorInTest.organisasjonsnummer,
                prisinformasjon = Anskaffelse(
                    pris = 42,
                ),
                dagerPerUke = dagerPerUke,
            )

            // Act
            enkeltplassOppdateringService.oppdaterKladd(
                deltakerId = expectedDeltaker.id,
                oppdaterKladdRequest,
            )

            // Assert
            val deltakerUpdated = deltakerRepository.get(expectedDeltaker.id).shouldNotBeNull()

            assertSoftly(deltakerUpdated) {
                id shouldBe expectedDeltaker.id
                startdato shouldBe expectedDeltaker.startdato
                sluttdato shouldBe expectedDeltaker.sluttdato
                dagerPerUke shouldBe expectedDeltaker.dagerPerUke
                deltakelsesprosent shouldBe null
                bakgrunnsinformasjon shouldBe null
                vedtaksinformasjon shouldBe null
                sistEndret shouldBeCloseTo LocalDateTime.now()
                kilde shouldBe Kilde.KOMET
            }
        }

        @Test
        fun `oppdaterKladd- HOYERE_UTDANNING - oppdaterer pris`() = runTest {
            val hoyereUtdanning = prepareHoyereUtdanning()
            val deltaker = enkeltplassKladdService.opprettKladd(
                hoyereUtdanning.tiltakskode,
                navBrukerInTest.personident,
            )
            val oppdatertPris = Anskaffelse(pris = 12000)

            enkeltplassOppdateringService.oppdaterKladd(
                deltakerId = deltaker.id,
                oppdaterKladdRequest = OppdaterEnkeltplassKladdRequest(
                    beskrivelse = "Oppdatert beskrivelse",
                    prisinformasjon = oppdatertPris,
                    startdato = null,
                    sluttdato = null,
                    arrangorUnderenhet = null,
                ),
            )

            PrisinfoRepoAdapter.hentPrisinfo(deltaker.gjennomforing.id) shouldBe oppdatertPris
        }

        @Test
        fun `oppdaterUtkast - HOYERE_UTDANNING - oppdaterer pris`() = runTest {
            val hoyereUtdanning = prepareHoyereUtdanning()
            val deltaker = enkeltplassKladdService.opprettKladd(
                hoyereUtdanning.tiltakskode,
                navBrukerInTest.personident,
            )
            enkeltplassPameldingService.delUtkastMedInnbygger(
                deltakerId = deltaker.id,
                decoratedRequest = utkastRequest(Anskaffelse(pris = 10000)),
            )
            val oppdatertPris = Anskaffelse(pris = 12000)

            enkeltplassOppdateringService.oppdaterUtkast(
                deltakerId = deltaker.id,
                decoratedRequest = utkastRequest(oppdatertPris),
            )

            PrisinfoRepoAdapter.hentPrisinfo(deltaker.gjennomforing.id) shouldBe oppdatertPris
        }

        private fun prepareHoyereUtdanning() = TestData.lagTiltakstype(Tiltakskode.HOYERE_UTDANNING).also {
            TiltakRepository().upsert(it)
            arrangorRepository.upsert(lagArrangor(organisasjonsnummer = "987654321"))
            coEvery { opplaringKategoriseringClient.hentOpplaringKategorisering(Tiltakskode.HOYERE_UTDANNING) } returns
                OpplaringKategoriseringResponse(
                    tiltakskode = Tiltakskode.HOYERE_UTDANNING,
                    alternativer = emptyList(),
                    sertifiseringValg = emptySet(),
                )
        }

        private fun utkastRequest(pris: PrisinformasjonDto) = EnkeltplassPameldingDecoratedRequest(
            wrappedRequest = EnkeltplassPameldingRequest(
                beskrivelse = "Oppdatert utkast",
                startdato = LocalDate.now(),
                sluttdato = LocalDate.now().plusDays(2),
                prisinformasjon = pris,
                arrangorUnderenhet = "987654321",
            ),
            endretAvEnhet = sistEndretAvNavEnhet.enhetsnummer,
            endretAv = sistEndretAvNavAnsatt.navIdent,
        )

        @Test
        fun `oppdaterKladd - uten beskrivelse - lagrer tom innhold-liste`() = runTest {
            val deltakerInserted = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )

            val oppdaterKladdRequest = OppdaterEnkeltplassKladdRequest(
                beskrivelse = null,
                startdato = LocalDate.now(),
                sluttdato = LocalDate.now().plusDays(10),
                arrangorUnderenhet = null,
                prisinformasjon = null,
            )

            enkeltplassOppdateringService.oppdaterKladd(
                deltakerId = deltakerInserted.id,
                oppdaterKladdRequest,
            )

            val deltakerUpdated = deltakerRepository.get(deltakerInserted.id).shouldNotBeNull()
            assertSoftly(deltakerUpdated) {
                deltakelsesinnhold.shouldNotBeNull().innhold shouldBe emptyList()
                startdato shouldBe oppdaterKladdRequest.startdato
                sluttdato shouldBe oppdaterKladdRequest.sluttdato
            }
        }

        @Test
        fun `oppdaterKladd - deltaker er ikke KLADD - kaster exception`() = runTest {
            val arrangorInTest = lagArrangor()
            arrangorRepository.upsert(arrangorInTest)

            val deltaker = lagDeltaker(
                navBruker = navBrukerInTest,
                status = lagDeltakerStatus(DeltakerStatus.Type.UTKAST_TIL_PAMELDING),
                gjennomforing = lagDeltakerliste(
                    arrangor = arrangorInTest,
                    tiltakstype = tiltakInTest,
                    gjennomforingstype = GjennomforingType.Enkeltplass,
                    status = GjennomforingStatusType.KLADD,
                ),
            )
            arrangorRepository.upsert(arrangorInTest)
            gjennomforingRepository.upsert(deltaker.gjennomforing)
            deltakerRepository.upsert(deltaker)
            DeltakerStatusRepository.lagreStatus(deltaker.id, deltaker.status)

            shouldThrow<IllegalArgumentException> {
                enkeltplassOppdateringService.oppdaterKladd(
                    deltakerId = deltaker.id,
                    oppdaterKladdRequest = OppdaterEnkeltplassKladdRequest(
                        beskrivelse = null,
                        prisinformasjon = null,
                        startdato = null,
                        sluttdato = null,
                        arrangorUnderenhet = null,
                    ),
                )
            }
        }
    }

    @Nested
    inner class UtkastTests {
        private val pameldingRequestInTest = EnkeltplassPameldingRequest(
            beskrivelse = "Testbeskrivelse",
            arrangorUnderenhet = "987654321",
            startdato = LocalDate.now(),
            sluttdato = LocalDate.now().plusDays(1),
            prisinformasjon = Anskaffelse(
                pris = 42,
            ),
        )

        private val decoratedRequest = EnkeltplassPameldingDecoratedRequest(
            wrappedRequest = pameldingRequestInTest,
            endretAvEnhet = sistEndretAvNavEnhet.enhetsnummer,
            endretAv = sistEndretAvNavAnsatt.navIdent,
        )

        @Test
        fun `del utkast - lagrer utkast`() = runTest {
            // Arrange
            val arrangorInTest = lagArrangor(organisasjonsnummer = pameldingRequestInTest.arrangorUnderenhet)
            arrangorRepository.upsert(arrangorInTest)

            val deltakerInTest = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )

            // Act
            val oppdatertDeltaker = enkeltplassPameldingService.delUtkastMedInnbygger(
                deltakerId = deltakerInTest.id,
                decoratedRequest = decoratedRequest,
            )

            // Assert
            assertSoftly(oppdatertDeltaker) {
                id shouldBe deltakerInTest.id
                startdato shouldBe pameldingRequestInTest.startdato
                sluttdato shouldBe pameldingRequestInTest.sluttdato
                sistEndret shouldBeCloseTo LocalDateTime.now()
            }

            assertSoftly(oppdatertDeltaker.status) {
                type shouldBe DeltakerStatus.Type.UTKAST_TIL_PAMELDING
            }

            assertSoftly(oppdatertDeltaker.vedtaksinformasjon) {
                this.shouldNotBeNull().fattet shouldBe null
                fattetAvNav shouldBe false
                opprettet shouldBeCloseTo LocalDateTime.now()
            }

            assertSoftly(oppdatertDeltaker.gjennomforing) {
                gjennomforingstype shouldBe GjennomforingType.Enkeltplass
                tiltakstype shouldBe tiltakInTest
                navn shouldBe tiltakInTest.navn
                arrangor shouldBe arrangorInTest
            }

            outboxService.assertProducedHendelse<HendelseType.OpprettUtkast>(deltakerInTest.id)
            outboxService.assertProduced<AmtGjennomforingPayload>(
                expectedKey = oppdatertDeltaker.gjennomforing.id,
                expectedTopic = Environment.AMT_GJENNOMFORING_TOPIC,
            )
        }

        @Test
        fun `meld på direkte - lager ferdig påmelding med status søkt inn`() = runTest {
            // Arrange
            val arrangorInTest = lagArrangor(organisasjonsnummer = pameldingRequestInTest.arrangorUnderenhet)
            arrangorRepository.upsert(arrangorInTest)

            val deltakerInTest = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )

            // Act
            enkeltplassPameldingService.meldPaaDirekte(
                deltakerId = deltakerInTest.id,
                decoratedRequest = decoratedRequest,
            )

            outboxService.assertNotProduced<DeltakerV1Dto>(
                deltakerInTest.id,
                Environment.DELTAKER_V1_TOPIC,
            )
            outboxService.assertNotProduced<DeltakerEksternV1Dto>(
                deltakerInTest.id,
                Environment.DELTAKER_EKSTERN_V1_TOPIC,
            )

            // Assert
            val oppdatertDeltaker = deltakerRepository.get(deltakerInTest.id).shouldNotBeNull()
            assertSoftly(oppdatertDeltaker) {
                id shouldBe deltakerInTest.id
                startdato shouldBe pameldingRequestInTest.startdato
                sluttdato shouldBe pameldingRequestInTest.sluttdato
                sistEndret shouldBeCloseTo LocalDateTime.now()
            }

            assertSoftly(oppdatertDeltaker.status) {
                type shouldBe DeltakerStatus.Type.SOKT_INN
            }

            assertSoftly(oppdatertDeltaker.vedtaksinformasjon) {
                this.shouldNotBeNull().fattet shouldBeCloseTo null
                fattetAvNav shouldBe false
                opprettet shouldBeCloseTo LocalDateTime.now()
            }

            assertSoftly(oppdatertDeltaker.gjennomforing) {
                gjennomforingstype shouldBe GjennomforingType.Enkeltplass
                tiltakstype shouldBe tiltakInTest
                navn shouldBe tiltakInTest.navn
                arrangor shouldBe arrangorInTest
            }

            outboxService.assertProducedHendelse<HendelseType.NavGodkjennUtkast>(deltakerInTest.id)
            outboxService.assertProduced<AmtGjennomforingPayload>(
                expectedKey = oppdatertDeltaker.gjennomforing.id,
                expectedTopic = Environment.AMT_GJENNOMFORING_TOPIC,
            )
        }

        @Test
        fun `oppdater utkast - lagrer utkast, oppdaterer vedtak, produserer hendelse`() = runTest {
            // Arrange
            val arrangorInTest = lagArrangor(organisasjonsnummer = pameldingRequestInTest.arrangorUnderenhet)
            val deltaker = lagDeltaker(
                navBruker = navBrukerInTest,
                status = lagDeltakerStatus(DeltakerStatus.Type.UTKAST_TIL_PAMELDING),
                gjennomforing = lagDeltakerliste(
                    arrangor = arrangorInTest,
                    tiltakstype = tiltakInTest,
                    gjennomforingstype = GjennomforingType.Enkeltplass,
                    status = GjennomforingStatusType.KLADD,
                    navn = tiltakInTest.navn,
                ),
            )
            arrangorRepository.upsert(arrangorInTest)
            gjennomforingRepository.upsert(deltaker.gjennomforing)
            deltakerRepository.upsert(deltaker)
            DeltakerStatusRepository.lagreStatus(deltaker.id, deltaker.status)

            val opprinneligSistEndretAvEnhet = lagNavEnhet()
            val opprinneligSistEndretAv = lagNavAnsatt(navEnhetId = opprinneligSistEndretAvEnhet.id)
            navEnhetRepository.upsert(opprinneligSistEndretAvEnhet)
            navAnsattRepository.upsert(opprinneligSistEndretAv)

            val vedtak = TestData.lagVedtak(
                deltakerId = deltaker.id,
                deltakerVedVedtak = deltaker,
                fattetAvNav = false,
                opprettetAv = opprinneligSistEndretAv,
                opprettetAvEnhet = opprinneligSistEndretAvEnhet,
                sistEndretAv = opprinneligSistEndretAv,
                sistEndretAvEnhet = opprinneligSistEndretAvEnhet,
            )
            val opprinneligVedtak = vedtakRepository.upsert(vedtak)

            // Act
            val oppdatertDeltaker = enkeltplassOppdateringService.oppdaterUtkast(
                deltakerId = deltaker.id,
                decoratedRequest = decoratedRequest,
            )

            // Assert
            assertSoftly(oppdatertDeltaker) {
                id shouldBe deltaker.id
                startdato shouldBe pameldingRequestInTest.startdato
                sluttdato shouldBe pameldingRequestInTest.sluttdato
                sistEndret shouldBeCloseTo LocalDateTime.now()
            }

            assertSoftly(oppdatertDeltaker.status) {
                type shouldBe DeltakerStatus.Type.UTKAST_TIL_PAMELDING
            }

            assertSoftly(oppdatertDeltaker.vedtaksinformasjon) {
                this.shouldNotBeNull().fattet shouldBe null
                fattetAvNav shouldBe false
                opprettet shouldBeCloseTo opprinneligVedtak.opprettet
                sistEndret shouldBeCloseTo LocalDateTime.now()
                sistEndretAv shouldBe sistEndretAvNavAnsatt.id
                sistEndretAvEnhet shouldBe sistEndretAvNavEnhet.id
                sistEndret.isAfter(opprinneligVedtak.sistEndret) shouldBe true
            }

            assertSoftly(oppdatertDeltaker.gjennomforing) {
                gjennomforingstype shouldBe GjennomforingType.Enkeltplass
                tiltakstype shouldBe tiltakInTest
                navn shouldBe tiltakInTest.navn
                arrangor shouldBe arrangorInTest
            }

            outboxService.assertProducedHendelse<HendelseType.EndreUtkast>(deltaker.id)
        }

        @Test
        fun `oppdater utkast - endrer opplæringskategorisering - publiserer deltaker til deltaker-v2`() = runTest {
            // Arrange
            val arrangorInTest = lagArrangor(organisasjonsnummer = pameldingRequestInTest.arrangorUnderenhet)
            val deltaker = lagDeltaker(
                navBruker = navBrukerInTest,
                status = lagDeltakerStatus(DeltakerStatus.Type.UTKAST_TIL_PAMELDING),
                gjennomforing = lagDeltakerliste(
                    arrangor = arrangorInTest,
                    tiltakstype = tiltakInTest,
                    gjennomforingstype = GjennomforingType.Enkeltplass,
                    status = GjennomforingStatusType.KLADD,
                    navn = tiltakInTest.navn,
                ),
            )
            arrangorRepository.upsert(arrangorInTest)
            gjennomforingRepository.upsert(deltaker.gjennomforing)
            deltakerRepository.upsert(deltaker)
            DeltakerStatusRepository.lagreStatus(deltaker.id, deltaker.status)

            // Kodeverk med ett gyldig kategoriseringsvalg, slik at vi faktisk endrer opplæringskategorisering på utkastet
            val kodeverkId = UUID.randomUUID()
            coEvery { opplaringKategoriseringClient.hentOpplaringKategorisering(any()) } returns OpplaringKategoriseringResponse(
                tiltakskode = tiltakInTest.tiltakskode,
                alternativer = listOf(
                    OpplaringKategoriseringResponse.Alternativ.Verdigruppe(
                        id = UUID.randomUUID(),
                        visningsnavn = "Bransje",
                        representerer = OpplaringKategoriseringType.BRANSJE_ID,
                        pakrevd = true,
                        seleksjonstype = OpplaringKategoriseringResponse.Seleksjonstype.FLERVALG,
                        alternativer = listOf(
                            OpplaringKategoriseringResponse.Alternativ.Verdi(
                                id = kodeverkId,
                                visningsnavn = "Bygg og anlegg",
                            ),
                        ),
                    ),
                ),
            )

            val requestMedKategorisering = decoratedRequest.copy(
                wrappedRequest = pameldingRequestInTest.copy(kodeverkValg = setOf(kodeverkId)),
            )

            // Act
            enkeltplassOppdateringService.oppdaterUtkast(
                deltakerId = deltaker.id,
                decoratedRequest = requestMedKategorisering,
            )

            // Assert - deltakeren er publisert til deltaker-v2 slik at nedstrøms-applikasjoner får endringene
            val payloadSlot = slot<DeltakerKafkaPayload>()
            verify {
                outboxService.insertRecord(
                    key = deltaker.id,
                    value = capture(payloadSlot),
                    topic = Environment.DELTAKER_V2_TOPIC,
                    suppressOutsideTxWarning = any(),
                )
            }

            assertSoftly(payloadSlot.captured) {
                id shouldBe deltaker.id
                status.type shouldBe DeltakerStatus.Type.UTKAST_TIL_PAMELDING
            }
        }
    }

    @Nested
    inner class DelUtkastMedInnbyggerTests {
        @Test
        fun `skal oppdatere deltaker, sette status UTKAST_TIL_PAMELDING og opprette vedtak`() = runTest {
            // Arrange
            val arrangorInTest = lagArrangor()
            arrangorRepository.upsert(arrangorInTest)

            val deltakerInTest = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )

            val pameldingRequest = EnkeltplassPameldingRequest(
                beskrivelse = "Testbeskrivelse",
                arrangorUnderenhet = arrangorInTest.organisasjonsnummer,
                prisinformasjon = Anskaffelse(1234),
                startdato = LocalDate.now().minusMonths(1),
                sluttdato = LocalDate.now(),
            )

            val decoratedRequest = EnkeltplassPameldingDecoratedRequest(
                wrappedRequest = pameldingRequest,
                endretAvEnhet = sistEndretAvNavEnhet.enhetsnummer,
                endretAv = sistEndretAvNavAnsatt.navIdent,
            )

            // Act
            val oppdatertDeltaker = enkeltplassPameldingService.delUtkastMedInnbygger(
                deltakerId = deltakerInTest.id,
                decoratedRequest = decoratedRequest,
            )

            // Assert
            assertSoftly(oppdatertDeltaker) {
                id shouldBe deltakerInTest.id
                startdato shouldBe pameldingRequest.startdato
                sluttdato shouldBe pameldingRequest.sluttdato
                sistEndret shouldBeCloseTo LocalDateTime.now()
            }

            assertSoftly(oppdatertDeltaker.status) {
                type shouldBe DeltakerStatus.Type.UTKAST_TIL_PAMELDING
            }

            assertSoftly(oppdatertDeltaker.vedtaksinformasjon) {
                this.shouldNotBeNull().fattet shouldBe null
                fattetAvNav shouldBe false
                opprettet shouldBeCloseTo LocalDateTime.now()
            }

            assertSoftly(oppdatertDeltaker.gjennomforing) {
                gjennomforingstype shouldBe GjennomforingType.Enkeltplass
                tiltakstype shouldBe tiltakInTest
                navn shouldBe tiltakInTest.navn
                arrangor shouldBe arrangorInTest
            }
        }

        @Test
        fun `skal ikke publisere deltaker til DELTAKER_V2 når gjennomføring er KLADD`() = runTest {
            // Arrange
            val arrangorInTest = lagArrangor()
            arrangorRepository.upsert(arrangorInTest)

            val deltakerInTest = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )

            val pameldingRequest = EnkeltplassPameldingRequest(
                beskrivelse = "Testbeskrivelse",
                arrangorUnderenhet = arrangorInTest.organisasjonsnummer,
                prisinformasjon = Anskaffelse(1234),
                startdato = LocalDate.now().minusMonths(1),
                sluttdato = LocalDate.now(),
            )

            val decoratedRequest = EnkeltplassPameldingDecoratedRequest(
                wrappedRequest = pameldingRequest,
                endretAvEnhet = sistEndretAvNavEnhet.enhetsnummer,
                endretAv = sistEndretAvNavAnsatt.navIdent,
            )

            // Act
            enkeltplassPameldingService.delUtkastMedInnbygger(
                deltakerId = deltakerInTest.id,
                decoratedRequest = decoratedRequest,
            )

            // Kontroller at ingen hendelse publiseres til DELTAKER_V2 når gjennomføringen er KLADD
            val oppdatertDeltaker = deltakerRepository.get(deltakerInTest.id).shouldNotBeNull()
            oppdatertDeltaker.status.type shouldBe DeltakerStatus.Type.UTKAST_TIL_PAMELDING
        }

        @Test
        fun `skal publisere deltaker til DELTAKER_V2 når gjennomføring ikke er KLADD`() = runTest {
            // Arrange
            val arrangorInTest = lagArrangor()
            arrangorRepository.upsert(arrangorInTest)

            val deltakerInTest = enkeltplassKladdService
                .opprettKladd(
                    tiltakInTest.tiltakskode,
                    navBrukerInTest.personident,
                )

            val pameldingRequest = EnkeltplassPameldingRequest(
                beskrivelse = "Testbeskrivelse",
                arrangorUnderenhet = arrangorInTest.organisasjonsnummer,
                prisinformasjon = Anskaffelse(1234),
                startdato = LocalDate.now().minusMonths(1),
                sluttdato = LocalDate.now(),
            )

            val decoratedRequest = EnkeltplassPameldingDecoratedRequest(
                wrappedRequest = pameldingRequest,
                endretAvEnhet = sistEndretAvNavEnhet.enhetsnummer,
                endretAv = sistEndretAvNavAnsatt.navIdent,
            )

            // Act
            enkeltplassPameldingService.delUtkastMedInnbygger(
                deltakerId = deltakerInTest.id,
                decoratedRequest = decoratedRequest,
            )

            // Kontroller at deltakeren publiseres når gjennomføringen ikke lenger er KLADD
            val oppdatertDeltaker = deltakerRepository.get(deltakerInTest.id).shouldNotBeNull()
            oppdatertDeltaker.status.type shouldBe DeltakerStatus.Type.UTKAST_TIL_PAMELDING
        }
    }

    @Nested
    inner class MeldPaaDirekteTests {
        val arrangorInTest = lagArrangor()

        val pameldingRequest = EnkeltplassPameldingRequest(
            beskrivelse = "Testbeskrivelse",
            arrangorUnderenhet = arrangorInTest.organisasjonsnummer,
            prisinformasjon = Anskaffelse(1234),
            startdato = LocalDate.now().minusMonths(1),
            sluttdato = LocalDate.now(),
        )

        val decoratedRequest = EnkeltplassPameldingDecoratedRequest(
            wrappedRequest = pameldingRequest,
            endretAvEnhet = sistEndretAvNavEnhet.enhetsnummer,
            endretAv = sistEndretAvNavAnsatt.navIdent,
        )

        @BeforeEach
        fun setUp() {
            arrangorRepository.upsert(arrangorInTest)
        }

        @Test
        fun `skal sette status SOKT_INN, fatte vedtak og publisere OpprettEnkeltplass`() = runTest {
            // Arrange
            val deltakerInTest = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )

            // Act
            enkeltplassPameldingService.meldPaaDirekte(
                deltakerId = deltakerInTest.id,
                decoratedRequest = decoratedRequest,
            )

            // Assert
            val oppdatertDeltaker = deltakerRepository.get(deltakerInTest.id).shouldNotBeNull()
            assertSoftly(oppdatertDeltaker) {
                id shouldBe deltakerInTest.id
                startdato shouldBe pameldingRequest.startdato
                sluttdato shouldBe pameldingRequest.sluttdato
                sistEndret shouldBeCloseTo LocalDateTime.now()
            }

            assertSoftly(oppdatertDeltaker.status) {
                type shouldBe DeltakerStatus.Type.SOKT_INN
            }

            assertSoftly(oppdatertDeltaker.vedtaksinformasjon) {
                this.shouldNotBeNull().fattet shouldBe null
                fattetAvNav shouldBe false
                opprettet shouldBeCloseTo LocalDateTime.now()
            }
        }

        @Test
        fun `fra kladd - lagrer prisinformasjon fra requesten på innsøket`() = runTest {
            // Arrange
            val deltakerInTest = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )

            // Act
            enkeltplassPameldingService.meldPaaDirekte(
                deltakerId = deltakerInTest.id,
                decoratedRequest = decoratedRequest,
            )

            // Assert
            val innsok = innsokRepository.getForDeltaker(deltakerInTest.id).shouldNotBeNull()
            innsok.prisinformasjonVedInnsok shouldBe pameldingRequest.prisinformasjon
        }

        @Test
        fun `fra utkast med endret pris - lagrer ny pris fra requesten på innsøket`() = runTest {
            // Arrange
            val deltakerInTest = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )
            enkeltplassPameldingService.delUtkastMedInnbygger(
                deltakerId = deltakerInTest.id,
                decoratedRequest = decoratedRequest,
            )
            val nyPris = Anskaffelse(5678)

            // Act
            enkeltplassPameldingService.meldPaaDirekte(
                deltakerId = deltakerInTest.id,
                decoratedRequest = decoratedRequest.copy(
                    wrappedRequest = pameldingRequest.copy(prisinformasjon = nyPris),
                ),
            )

            // Assert
            val innsok = innsokRepository.getForDeltaker(deltakerInTest.id).shouldNotBeNull()
            innsok.prisinformasjonVedInnsok shouldBe nyPris
        }

        @Test
        fun `skal sette status SOKT_INN fra UTKAST_TIL_PAMELDING status`() = runTest {
            // Arrange
            val deltakerInTest = enkeltplassKladdService.opprettKladd(
                tiltakInTest.tiltakskode,
                navBrukerInTest.personident,
            )

            // Sett først deltakeren til UTKAST_TIL_PAMELDING
            enkeltplassPameldingService.delUtkastMedInnbygger(
                deltakerId = deltakerInTest.id,
                decoratedRequest = decoratedRequest,
            )
            outboxService.assertNotProduced<DeltakerV1Dto>(
                deltakerInTest.id,
                Environment.DELTAKER_V1_TOPIC,
            )
            outboxService.assertNotProduced<DeltakerEksternV1Dto>(
                deltakerInTest.id,
                Environment.DELTAKER_EKSTERN_V1_TOPIC,
            )
            coEvery { opplaringKategoriseringClient.hentOpplaringKategorisering(any()) } answers {
                gjennomforingRepository.upsert(
                    deltakerInTest.gjennomforing.copy(status = GjennomforingStatusType.GJENNOMFORES),
                )
                OpplaringKategoriseringResponse(
                    tiltakskode = tiltakInTest.tiltakskode,
                    alternativer = emptyList(),
                    sertifiseringValg = emptySet(),
                )
            }

            // Kall deretter meldPaaDirekte fra status UTKAST_TIL_PAMELDING
            // Act
            enkeltplassPameldingService.meldPaaDirekte(
                deltakerId = deltakerInTest.id,
                decoratedRequest = decoratedRequest,
            )

            // Assert
            val oppdatertDeltaker = deltakerRepository.get(deltakerInTest.id).shouldNotBeNull()
            oppdatertDeltaker.status.type shouldBe DeltakerStatus.Type.SOKT_INN
            outboxService.assertProduced<DeltakerV1Dto>(
                deltakerInTest.id,
                Environment.DELTAKER_V1_TOPIC,
            )
            outboxService.assertProduced<DeltakerEksternV1Dto>(
                deltakerInTest.id,
                Environment.DELTAKER_EKSTERN_V1_TOPIC,
            )
        }
    }

    /*
        Slett kladd ligger fortsatt i pamelingService, uavhengig av om det er enkeltplass. Splitte opp?
            @Test
            fun `slettKladd - deltaker er KLADD - sletter deltaker og gjennomføring`() = runTest {
                val deltakerInserted = enkeltplassKladdService.opprettKladd(
                    tiltakskode = Tiltakskode.ARBEIDSMARKEDSOPPLAERING,
                    navBruker.personident,
                )

                pameldingService.slettKladd(deltakerInserted.id)

                deltakerRepository.get(deltakerInserted.id).shouldBeNull()
                deltakerlisteRepository.get(deltakerInserted.deltakerliste.id) shouldBe null
            }
            @Test
            fun `slettKladd - deltaker er KLADD men deltakerliste er syncet med valp - sletter ikke`() = runTest {
                val deltakerInserted = enkeltplassKladdService.opprettKladd(
                    tiltakskode = Tiltakskode.ARBEIDSMARKEDSOPPLAERING,
                    navBruker.personident,
                )
                deltakerlisteRepository.upsert(deltakerInserted.deltakerliste.copy(status = GjennomforingStatusType.GJENNOMFORES))

                shouldThrowAny {
                    pameldingService.slettKladd(deltakerInserted.id)
                }
                deltakerRepository.get(deltakerInserted.id).shouldNotBeNull()
                deltakerlisteRepository.get(deltakerInserted.deltakerliste.id).shouldNotBeNull()
            }
     */
}
