package no.nav.amt.deltaker.enkeltplass

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import no.nav.amt.deltaker.enkeltplass.GjennomforingProducerService.Companion.toMulighetsrommetKategorisering
import no.nav.amt.deltaker.enkeltplass.kafka.GjennomforingRequestProducer
import no.nav.amt.deltaker.enkeltplass.kafka.payload.gjennomforingrequest.GjennomforingRequestPayload
import no.nav.amt.deltaker.kafka.AmtGjennomforingProducer
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattRepository
import no.nav.amt.deltaker.navenhet.NavEnhetRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.repository.OpplaringKategoriseringRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepository
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.deltaker.utils.data.TestData
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringType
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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class GjennomforingProducerServiceTest {
    private val navEnhetRepository = mockk<NavEnhetRepository>()
    private val navAnsattRepository = mockk<NavAnsattRepository>()
    private val vedtakService = mockk<VedtakService>()
    private val gjennomforingRequestProducer = mockk<GjennomforingRequestProducer>()
    private val deltakerService = mockk<DeltakerService>()
    private val gjennomforingRepository = mockk<GjennomforingRepository>()
    private val amtGjennomforingProducer = mockk<AmtGjennomforingProducer>(relaxed = true)

    private val sut = GjennomforingProducerService(
        navEnhetRepository = navEnhetRepository,
        navAnsattRepository = navAnsattRepository,
        vedtakService = vedtakService,
        gjennomforingRequestProducer = gjennomforingRequestProducer,
        deltakerService = deltakerService,
        gjennomforingRepository = gjennomforingRepository,
        amtGjennomforingProducer = amtGjennomforingProducer,
    )

    @BeforeEach
    fun setup() = setupDatabaseMocks()

    @AfterEach
    fun tearDown() {
        unmockkObject(Database)
        unmockkObject(PrisinfoRepository)
        unmockkObject(PrisinfoRepoAdapter)
        unmockkObject(OpplaringKategoriseringRepoAdapter)
    }

    private fun setupDatabaseMocks() {
        mockkObject(Database)

        mockkObject(OpplaringKategoriseringRepoAdapter)
        every {
            OpplaringKategoriseringRepoAdapter.hentOpplaringKategoriseringValg(any())
        } returns OpplaringKategoriseringValg(
            valgteKategoriseringer = emptySet(),
            valgteSertifiseringer = emptySet(),
        )
        every {
            OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(any(), any(), any())
        } just Runs

        mockkObject(PrisinfoRepository)
        every {
            PrisinfoRepository.hentPrisinfo(
                gjennomforingId = any(),
                rolle = PrisinfoDbo.Rolle.ENDRING,
            )
        } answers {
            PrisinfoDbo(
                id = totrinnsIdInTest,
                gjennomforingId = firstArg(),
                prisinfoJsonSubtype = "Anskaffelse",
            )
        }
        every { PrisinfoRepository.hentPrisinfoMap(any()) } returns emptyMap()
        every { PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(any(), any()) } returns 1

        mockkObject(PrisinfoRepoAdapter)
        every {
            PrisinfoRepoAdapter.hentPrisinfo(
                gjennomforingId = any(),
                rolle = PrisinfoDbo.Rolle.ENDRING,
            )
        } returns Anskaffelse(1000)
        every {
            PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(any(), any())
        } returns totrinnsIdInTest
        every {
            PrisinfoRepoAdapter.lagrePrisinfoEndring(any(), any(), any())
        } returns totrinnsIdInTest
        every {
            PrisinfoRepoAdapter.validerPrisinfoTypeKanEndres(any(), any(), any())
        } just Runs

        every { gjennomforingRepository.get(any()) } returns createBaseDeltaker().gjennomforing
    }

    @Nested
    inner class LagreOgProduserPrisinfoEndringTests {
        @Test
        fun `lagrer ny prisinfo og produserer EnkeltplassEndrePrisinformasjon`() {
            // Arrange
            val deltaker = createUtkastDeltaker()
            val nyPrisinfo = Anskaffelse(pris = 50000)

            val slot = slot<GjennomforingRequestPayload>()
            every { gjennomforingRequestProducer.produce(capture(slot)) } just Runs

            // Act
            sut.lagreOgProduserPrisinfoEndring(
                gjennomforingId = deltaker.gjennomforing.id,
                prisinfo = nyPrisinfo,
                begrunnelse = "~begrunnelse~",
                endretAvNavIdent = "Z123456",
                deltakerStatus = deltaker.status.type,
            )

            // Assert
            verify { PrisinfoRepoAdapter.lagrePrisinfoEndring(deltaker.gjennomforing.id, nyPrisinfo, "~begrunnelse~") }
            val produced = slot.captured
            produced shouldBe GjennomforingRequestPayload.EnkeltplassEndrePrisinformasjon(
                gjennomforingId = deltaker.gjennomforing.id,
                totrinnskontroll = GjennomforingRequestPayload.Totrinnskontroll(
                    id = totrinnsIdInTest,
                    behandletAv = "Z123456",
                    begrunnelse = "~begrunnelse~",
                ),
                payload = GjennomforingRequestPayload.Prisinformasjon.Anskaffelse(1000),
            )
        }

        @Test
        fun `kaster IllegalStateException når prisinfo ikke finnes etter lagring`() {
            // Arrange
            val deltaker = createUtkastDeltaker()
            val nyPrisinfo = Anskaffelse(pris = 50000)

            every {
                PrisinfoRepoAdapter.hentPrisinfo(
                    gjennomforingId = any(),
                    rolle = PrisinfoDbo.Rolle.ENDRING,
                )
            } returns null

            // Act & Assert
            shouldThrow<IllegalStateException> {
                sut.lagreOgProduserPrisinfoEndring(
                    gjennomforingId = deltaker.gjennomforing.id,
                    prisinfo = nyPrisinfo,
                    begrunnelse = "~begrunnelse~",
                    endretAvNavIdent = "Z123456",
                    deltakerStatus = deltaker.status.type,
                )
            }
        }

        @Test
        fun `kalles med ulik prisinformasjon og endretAvNavIdent`() {
            // Arrange
            val deltaker = createSoktInnDeltaker()
            val nyPrisinfo = Anskaffelse(pris = 75000)
            val endretAv = "Z999999"
            val slot = slot<GjennomforingRequestPayload>()
            every { gjennomforingRequestProducer.produce(capture(slot)) } just Runs

            // Act
            sut.lagreOgProduserPrisinfoEndring(
                gjennomforingId = deltaker.gjennomforing.id,
                prisinfo = nyPrisinfo,
                begrunnelse = "~begrunnelse~",
                endretAvNavIdent = endretAv,
                deltakerStatus = deltaker.status.type,
            )

            // Assert
            val produced = slot.captured
            (produced as GjennomforingRequestPayload.EnkeltplassEndrePrisinformasjon).totrinnskontroll.behandletAv shouldBe endretAv
            produced.gjennomforingId shouldBe deltaker.gjennomforing.id
        }
    }

    @Nested
    inner class LagreOgProduserInnholdKodeverkEndringTests {
        @Test
        fun `lagrer kodeverk og produserer EnkeltplassEndreInnhold`() {
            // Arrange
            val deltaker = createUtkastDeltaker()
            val kodeverkId = UUID.randomUUID()
            val sertifiseringer = setOf(SertifiseringValg(id = 1, navn = "Truckfører T1"))

            val kategoriseringForTiltak = OpplaringKategoriseringResponse(
                tiltakskode = deltaker.gjennomforing.tiltakstype.tiltakskode,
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
                            OpplaringKategoriseringResponse.Alternativ.Verdi(
                                id = UUID.randomUUID(),
                                visningsnavn = "Helse og omsorg",
                            ),
                        ),
                    ),
                ),
                sertifiseringValg = sertifiseringer,
            )

            val lagretKategorisering = OpplaringKategoriseringValg(
                valgteKategoriseringer = setOf(
                    OpplaringKategoriseringValg.ValgteFelt(
                        representerer = OpplaringKategoriseringType.BRANSJE_ID,
                        valg = mapOf(kodeverkId to "Bygg og anlegg"),
                    ),
                ),
                valgteSertifiseringer = sertifiseringer,
            )

            val slot = slot<GjennomforingRequestPayload>()

            every {
                OpplaringKategoriseringRepoAdapter.hentOpplaringKategoriseringValg(deltaker.gjennomforing.id)
            } returns lagretKategorisering
            every { gjennomforingRequestProducer.produce(capture(slot)) } just Runs

            // Act
            sut.lagreOgProduserEnkeltplassEndreInnhold(
                gjennomforingId = deltaker.gjennomforing.id,
                kodeverkValg = setOf(kodeverkId),
                sertifiseringValg = sertifiseringer,
                kategoriseringForTiltak = kategoriseringForTiltak,
                endretAvNavIdent = "~endretAvNavIdent~",
            )

            // Assert
            verify {
                OpplaringKategoriseringRepoAdapter.hentOpplaringKategoriseringValg(deltaker.gjennomforing.id)
            }

            verify {
                OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
                    gjennomforingId = deltaker.gjennomforing.id,
                    valgteVerdier = lagretKategorisering.valgteKategoriseringer,
                    valgteSertifiseringer = sertifiseringer,
                )
            }

            slot.captured shouldBe GjennomforingRequestPayload.EnkeltplassEndreInnhold(
                gjennomforingId = deltaker.gjennomforing.id,
                payload = lagretKategorisering.toMulighetsrommetKategorisering(),
                behandletAv = "~endretAvNavIdent~",
            )
        }

        @Test
        fun `ugyldig kodeverkvalg - kaster exception og lagrer ikke`() {
            // Arrange
            val deltaker = createUtkastDeltaker()
            val ugyldigKodeverkId = UUID.randomUUID()
            val kategoriseringForTiltak = OpplaringKategoriseringResponse(
                tiltakskode = deltaker.gjennomforing.tiltakstype.tiltakskode,
                alternativer = listOf(
                    OpplaringKategoriseringResponse.Alternativ.Verdigruppe(
                        id = UUID.randomUUID(),
                        visningsnavn = "Bransje",
                        representerer = OpplaringKategoriseringType.BRANSJE_ID,
                        pakrevd = true,
                        seleksjonstype = OpplaringKategoriseringResponse.Seleksjonstype.ENKELTVALG,
                        alternativer = listOf(
                            OpplaringKategoriseringResponse.Alternativ.Verdi(
                                id = UUID.randomUUID(),
                                visningsnavn = "Bygg og anlegg",
                            ),
                        ),
                    ),
                ),
                sertifiseringValg = emptySet(),
            )

            // Act & Assert
            shouldThrow<IllegalArgumentException> {
                sut.lagreOgProduserEnkeltplassEndreInnhold(
                    gjennomforingId = deltaker.gjennomforing.id,
                    kodeverkValg = setOf(ugyldigKodeverkId),
                    sertifiseringValg = emptySet(),
                    kategoriseringForTiltak = kategoriseringForTiltak,
                    endretAvNavIdent = "~endretAvNavIdent~",
                )
            }

            verify(exactly = 0) {
                OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(any(), any(), any())
            }
            verify(exactly = 0) {
                gjennomforingRequestProducer.produce(any())
            }
        }
    }

    @Nested
    inner class ProduserGjennomforingUpsertTests {
        private fun Deltaker.toPayload(): GjennomforingRequestPayload.UpsertEnkeltplass = GjennomforingRequestPayload.UpsertEnkeltplass(
            tiltakskode = gjennomforing.tiltakstype.tiltakskode,
            prisinformasjon = GjennomforingRequestPayload.Prisinformasjon.Anskaffelse(1000),
            organisasjonsnummer = this.gjennomforing.arrangor!!.organisasjonsnummer,
            ansvarligEnhet = "1234",
            startDato = requireNotNull(startdato),
            sluttDato = requireNotNull(sluttdato),
            opprettetAv = "Z123456",
            kategorisering = OpplaringKategoriseringRepoAdapter
                .hentOpplaringKategoriseringValg(gjennomforing.id)
                .toMulighetsrommetKategorisering(),
        )

        @Test
        fun `UTKAST_TIL_PAMELDING status - produserer EnkeltplassUtkast`() {
            // Arrange
            val deltaker = createUtkastDeltaker()
            val navIdent = "Z123456"
            val enhet = "1234"
            val payload = deltaker.toPayload()
            val slot = slot<GjennomforingRequestPayload>()
            every { gjennomforingRequestProducer.produce(capture(slot)) } just Runs

            // Act
            sut.produserGjennomforingUpsert(
                deltaker = deltaker,
                endretAvNavIdent = navIdent,
                endretAvEnhet = enhet,
            )

            // Assert
            val produced = slot.captured
            produced shouldBe GjennomforingRequestPayload.EnkeltplassUtkast(
                gjennomforingId = deltaker.gjennomforing.id,
                payload = payload,
            )
            verify(exactly = 0) { PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(any(), any()) }
        }

        @Test
        fun `SOKT_INN status - produserer EnkeltplassSoktInn`() {
            // Arrange
            val deltaker = createSoktInnDeltaker()
            val navIdent = "Z123456"
            val enhet = "1234"
            val payload = deltaker.toPayload()
            val slot = slot<GjennomforingRequestPayload>()
            every { gjennomforingRequestProducer.produce(capture(slot)) } just Runs

            // Act
            sut.produserGjennomforingUpsert(
                deltaker = deltaker,
                endretAvNavIdent = navIdent,
                endretAvEnhet = enhet,
            )

            // Assert
            val produced = slot.captured
            produced shouldBe GjennomforingRequestPayload.EnkeltplassSoktInn(
                gjennomforingId = deltaker.gjennomforing.id,
                payload = payload,
                totrinnskontroll = GjennomforingRequestPayload.Totrinnskontroll(
                    id = totrinnsIdInTest,
                    behandletAv = navIdent,
                ),
            )
            verify { PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(totrinnsIdInTest, PrisinfoDbo.TotrinnskontrollStatus.SENDT) }
        }

        @Test
        fun `KLADD status - kaster IllegalStateException`() {
            // Act & Assert
            shouldThrow<IllegalStateException> {
                sut.produserGjennomforingUpsert(
                    deltaker = createKladdDeltaker(),
                    endretAvNavIdent = "Z123456",
                    endretAvEnhet = "1234",
                )
            }
        }
    }

    @Nested
    inner class BuildUpsertEnkeltplassPayloadTests {
        @Test
        fun `builds payload with correct values`() {
            // Arrange
            val deltaker = createUtkastDeltaker()
            val navIdent = "Z999999"
            val enhet = "4567"

            // Act
            val payload = sut.buildUpsertEnkeltplassPayload(
                deltaker = deltaker,
                opprettetAvNavIdent = navIdent,
                ansvarligEnhet = enhet,
            )

            // Assert
            payload.tiltakskode shouldBe deltaker.gjennomforing.tiltakstype.tiltakskode
            payload.organisasjonsnummer shouldBe deltaker.gjennomforing.arrangor?.organisasjonsnummer
            payload.ansvarligEnhet shouldBe enhet
            payload.opprettetAv shouldBe navIdent
            payload.prisinformasjon shouldBe GjennomforingRequestPayload.Prisinformasjon.Anskaffelse(1000)
        }

        @Test
        fun `kaster IllegalStateException når prisinfo mangler`() {
            // Arrange
            val deltaker = createUtkastDeltaker()
            every {
                PrisinfoRepoAdapter.hentPrisinfo(
                    gjennomforingId = any(),
                    rolle = any(),
                )
            } returns null

            // Act & Assert
            shouldThrow<IllegalStateException> {
                sut.buildUpsertEnkeltplassPayload(
                    deltaker = deltaker,
                    opprettetAvNavIdent = "Z123456",
                    ansvarligEnhet = "1234",
                )
            }
        }

        @Test
        fun `kaster error når organisasjonsnummer er null`() {
            // Arrange
            val deltaker = createUtkastDeltaker().copy(
                gjennomforing = createUtkastDeltaker().gjennomforing.copy(
                    arrangor = null,
                ),
            )

            // Act & Assert
            shouldThrow<IllegalStateException> {
                sut.buildUpsertEnkeltplassPayload(
                    deltaker = deltaker,
                    opprettetAvNavIdent = "Z123456",
                    ansvarligEnhet = "1234",
                )
            }
        }

        @Test
        fun `inkluderer kategorisering fra repository`() {
            // Arrange
            val deltaker = createUtkastDeltaker()

            // Act
            val payload = sut.buildUpsertEnkeltplassPayload(
                deltaker = deltaker,
                opprettetAvNavIdent = "Z123456",
                ansvarligEnhet = "1234",
            )

            // Assert
            payload.kategorisering shouldBe GjennomforingRequestPayload.UpsertEnkeltplass.OpplaringKategorisering(
                verdier = emptyMap(),
                sertifiseringer = emptySet(),
            )
        }
    }

    @Nested
    inner class BuildGjennomforingRequestPayloadTests {
        private val testPayload = GjennomforingRequestPayload.UpsertEnkeltplass(
            tiltakskode = Tiltakskode.ARBEIDSMARKEDSOPPLAERING,
            prisinformasjon = GjennomforingRequestPayload.Prisinformasjon.Anskaffelse(1000),
            organisasjonsnummer = "987654321",
            ansvarligEnhet = "1234",
            startDato = LocalDate.now().minusMonths(1),
            sluttDato = LocalDate.now(),
            opprettetAv = "Z123456",
            kategorisering = GjennomforingRequestPayload.UpsertEnkeltplass.OpplaringKategorisering(
                verdier = emptyMap(),
                sertifiseringer = emptySet(),
            ),
        )

        @Test
        fun `UTKAST_TIL_PAMELDING - returnerer EnkeltplassUtkast`() {
            // Arrange
            val deltaker = createUtkastDeltaker()

            // Act
            val request = sut.buildGjennomforingRequestPayload(
                deltaker = deltaker,
                upsertPayload = testPayload,
                behandletAv = "Z999999",
            )

            // Assert
            request shouldBe GjennomforingRequestPayload.EnkeltplassUtkast(
                gjennomforingId = deltaker.gjennomforing.id,
                payload = testPayload,
            )
        }

        @Test
        fun `SOKT_INN - returnerer EnkeltplassSoktInn med totrinnskontroll`() {
            // Arrange
            val deltaker = createSoktInnDeltaker()
            val behandletAv = "Z999999"

            // Act
            val request = sut.buildGjennomforingRequestPayload(
                deltaker = deltaker,
                upsertPayload = testPayload,
                behandletAv = behandletAv,
            )

            // Assert
            request shouldBe GjennomforingRequestPayload.EnkeltplassSoktInn(
                gjennomforingId = deltaker.gjennomforing.id,
                payload = testPayload,
                totrinnskontroll = GjennomforingRequestPayload.Totrinnskontroll(
                    id = totrinnsIdInTest,
                    behandletAv = behandletAv,
                ),
            )
        }

        @Test
        fun `SOKT_INN - kaster error når prisinfo mangler`() {
            // Arrange
            val deltaker = createSoktInnDeltaker()
            every {
                PrisinfoRepository.hentPrisinfo(
                    gjennomforingId = any(),
                    rolle = PrisinfoDbo.Rolle.ENDRING,
                )
            } returns null

            // Act & Assert
            shouldThrow<IllegalStateException> {
                sut.buildGjennomforingRequestPayload(
                    deltaker = deltaker,
                    upsertPayload = testPayload,
                    behandletAv = "Z999999",
                )
            }
        }

        @Test
        fun `KLADD status - kaster IllegalStateException`() {
            // Arrange
            val deltaker = createKladdDeltaker()

            // Act & Assert
            shouldThrow<IllegalStateException> {
                sut.buildGjennomforingRequestPayload(
                    deltaker = deltaker,
                    upsertPayload = testPayload,
                    behandletAv = "Z999999",
                )
            }
        }
    }

    companion object {
        val totrinnsIdInTest: UUID = UUID.randomUUID()
        private val navEnhetInTest = lagNavEnhet(enhetsnummer = "1234")
        private val navAnsattInTest = lagNavAnsatt(navEnhetId = navEnhetInTest.id)

        private fun createBaseDeltaker() = lagDeltaker(
            navBruker = lagNavBruker(
                navEnhetId = navEnhetInTest.id,
                navVeilederId = navAnsattInTest.id,
            ),
            gjennomforing = lagDeltakerliste(
                gjennomforingstype = GjennomforingType.Enkeltplass,
                status = GjennomforingStatusType.KLADD,
                opplaringKategorisering = TestData.lagOpplaringKategorisering(),
            ),
            startdato = LocalDate.now().minusMonths(1),
            sluttdato = LocalDate.now(),
        )

        private fun createKladdDeltaker() = createBaseDeltaker().copy(
            status = lagDeltakerStatus(statusType = DeltakerStatus.Type.KLADD),
        )

        private fun createUtkastDeltaker() = createBaseDeltaker().copy(
            id = UUID.randomUUID(),
            status = lagDeltakerStatus(statusType = DeltakerStatus.Type.UTKAST_TIL_PAMELDING),
        )

        private fun createSoktInnDeltaker() = createBaseDeltaker().copy(
            id = UUID.randomUUID(),
            status = lagDeltakerStatus(statusType = DeltakerStatus.Type.SOKT_INN),
        )
    }
}
