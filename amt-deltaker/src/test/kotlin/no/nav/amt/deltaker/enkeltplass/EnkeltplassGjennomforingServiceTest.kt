package no.nav.amt.deltaker.enkeltplass

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifyOrder
import no.nav.amt.deltaker.repository.OpplaringKategoriseringRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.internapi.deltaker.request.EndretOpplaringKategoriseringRequest
import no.nav.amt.internapi.deltaker.request.EndretPrisinfoRequest
import no.nav.amt.internapi.deltaker.request.EndringRequest
import no.nav.amt.internapi.deltaker.request.OpplaringKategoriseringValgRequest
import no.nav.amt.internapi.deltaker.request.TilbakekaltPrisendringRequest
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringType
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringValg
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.deltakerliste.SertifiseringValg
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

class EnkeltplassGjennomforingServiceTest {
    private val gjennomforingRequestProducerService = mockk<GjennomforingRequestProducerService>(relaxed = true)
    private val deltakerService = mockk<DeltakerService>()
    private val service = EnkeltplassGjennomforingService(
        gjennomforingRequestProducerService = gjennomforingRequestProducerService,
        deltakerService = deltakerService,
    )

    @BeforeEach
    fun setup() {
        mockkObject(PrisinfoRepoAdapter)
        mockkObject(OpplaringKategoriseringRepoAdapter)
        every {
            OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(any(), any(), any())
        } just runs
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(PrisinfoRepoAdapter)
        unmockkObject(OpplaringKategoriseringRepoAdapter)
    }

    @Test
    fun `prisendring valideres før lagring, og lagret ID publiseres`() {
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(statusType = DeltakerStatus.Type.DELTAR),
        )
        val prisinfo = PrisinformasjonDto.Anskaffelse(pris = 1234)
        val begrunnelse = "Oppdatert pris"
        val endretAv = "Z123456"
        val prisinfoId = UUID.randomUUID()
        every {
            PrisinfoRepoAdapter.validerPrisinfoTypeKanEndres(
                gjennomforingId = deltaker.gjennomforing.id,
                nyPrisinformasjon = prisinfo,
                deltakerStatus = DeltakerStatus.Type.DELTAR,
            )
        } just runs
        every {
            PrisinfoRepoAdapter.lagreNyVentendePrisinfo(
                gjennomforingId = deltaker.gjennomforing.id,
                prisinformasjon = prisinfo,
                begrunnelse = begrunnelse,
            )
        } returns prisinfoId

        val resultat = service.utforEndring(
            endringRequest = EndretPrisinfoRequest(
                endretAv = endretAv,
                endretAvEnhet = "1234",
                prisinfo = prisinfo,
                begrunnelse = begrunnelse,
            ),
            deltaker = deltaker,
            kategoriseringForTiltak = null,
            navAnsatt = lagNavAnsatt(),
        )

        resultat shouldBe prisinfoId
        verifyOrder {
            PrisinfoRepoAdapter.validerPrisinfoTypeKanEndres(
                gjennomforingId = deltaker.gjennomforing.id,
                nyPrisinformasjon = prisinfo,
                deltakerStatus = DeltakerStatus.Type.DELTAR,
            )
            PrisinfoRepoAdapter.lagreNyVentendePrisinfo(
                gjennomforingId = deltaker.gjennomforing.id,
                prisinformasjon = prisinfo,
                begrunnelse = begrunnelse,
            )
            gjennomforingRequestProducerService.produserPrisinfoEndring(
                totrinnskontrollId = prisinfoId,
                gjennomforingId = deltaker.gjennomforing.id,
                endretAvNavIdent = endretAv,
                begrunnelse = begrunnelse,
            )
        }
    }

    @Test
    fun `ugyldig prisendring lagres og publiseres ikke`() {
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(statusType = DeltakerStatus.Type.KLADD),
        )
        val prisinfo = PrisinformasjonDto.Anskaffelse(pris = 1234)
        every {
            PrisinfoRepoAdapter.validerPrisinfoTypeKanEndres(
                gjennomforingId = deltaker.gjennomforing.id,
                nyPrisinformasjon = prisinfo,
                deltakerStatus = DeltakerStatus.Type.KLADD,
            )
        } throws IllegalArgumentException("Ugyldig status")

        shouldThrow<IllegalArgumentException> {
            service.utforEndring(
                endringRequest = EndretPrisinfoRequest(
                    endretAv = "Z123456",
                    endretAvEnhet = "1234",
                    prisinfo = prisinfo,
                    begrunnelse = "Oppdatert pris",
                ),
                deltaker = deltaker,
                kategoriseringForTiltak = null,
                navAnsatt = lagNavAnsatt(),
            )
        }

        verify(exactly = 0) {
            PrisinfoRepoAdapter.lagreNyVentendePrisinfo(any(), any(), any())
        }
        verify(exactly = 0) {
            gjennomforingRequestProducerService.produserPrisinfoEndring(any(), any(), any(), any())
        }
    }

    @Test
    fun `manglende prisbegrunnelse feiler før sideeffekter`() {
        val deltaker = lagDeltaker()

        shouldThrow<IllegalArgumentException> {
            service.utforEndring(
                endringRequest = EndretPrisinfoRequest(
                    endretAv = "Z123456",
                    endretAvEnhet = "1234",
                    prisinfo = PrisinformasjonDto.Anskaffelse(pris = 1234),
                    begrunnelse = null,
                ),
                deltaker = deltaker,
                kategoriseringForTiltak = null,
                navAnsatt = lagNavAnsatt(),
            )
        }

        verify(exactly = 0) {
            PrisinfoRepoAdapter.validerPrisinfoTypeKanEndres(any(), any(), any())
        }
        verify(exactly = 0) {
            PrisinfoRepoAdapter.lagreNyVentendePrisinfo(any(), any(), any())
        }
        verify(exactly = 0) {
            gjennomforingRequestProducerService.produserPrisinfoEndring(any(), any(), any(), any())
        }
    }

    @Test
    fun `kategorisering lagres med valgte verdier og sertifiseringer`() {
        val deltaker = lagDeltaker()
        val kodeverkId = UUID.randomUUID()
        val sertifiseringer = setOf(SertifiseringValg(id = 1, navn = "Truckfører T1"))
        val navAnsatt = lagNavAnsatt()
        val foresporsel = kategoriseringsforesporsel(kodeverkId, sertifiseringer)
        val kategorisering = kategoriseringForTiltak(
            tiltakskode = deltaker.gjennomforing.tiltakstype.tiltakskode,
            sertifiseringer = sertifiseringer,
            kodeverkId = kodeverkId,
        )

        service.utforEndring(
            endringRequest = foresporsel,
            deltaker = deltaker,
            kategoriseringForTiltak = kategorisering,
            navAnsatt = navAnsatt,
        ) shouldBe null

        verifyOrder {
            OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
                gjennomforingId = deltaker.gjennomforing.id,
                valgteVerdier = setOf(
                    OpplaringKategoriseringValg.ValgteFelt(
                        representerer = OpplaringKategoriseringType.BRANSJE_ID,
                        valg = mapOf(kodeverkId to "Bygg og anlegg"),
                    ),
                ),
                valgteSertifiseringer = sertifiseringer,
            )
            gjennomforingRequestProducerService.publiserEndretInnhold(
                gjennomforingId = deltaker.gjennomforing.id,
                endretAvNavIdent = navAnsatt.navIdent,
            )
        }
    }

    @Test
    fun `null og tomme kategoriseringsvalg bevares ved lagring`() {
        val deltaker = lagDeltaker()
        val kategorisering = OpplaringKategoriseringResponse(
            tiltakskode = Tiltakskode.ARBEIDSMARKEDSOPPLAERING,
            alternativer = emptyList(),
            sertifiseringValg = emptySet(),
        )

        service.lagreEndretInnhold(
            gjennomforingId = deltaker.gjennomforing.id,
            kodeverkValg = null,
            sertifiseringValg = null,
            kategoriseringForTiltak = kategorisering,
            endretAvNavIdent = "Z123456",
        )
        service.lagreEndretInnhold(
            gjennomforingId = deltaker.gjennomforing.id,
            kodeverkValg = emptySet(),
            sertifiseringValg = emptySet(),
            kategoriseringForTiltak = kategorisering,
            endretAvNavIdent = "Z123456",
        )

        verifyOrder {
            OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
                gjennomforingId = deltaker.gjennomforing.id,
                valgteVerdier = null,
                valgteSertifiseringer = null,
            )
            gjennomforingRequestProducerService.publiserEndretInnhold(
                gjennomforingId = deltaker.gjennomforing.id,
                endretAvNavIdent = "Z123456",
            )
            OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
                gjennomforingId = deltaker.gjennomforing.id,
                valgteVerdier = emptySet(),
                valgteSertifiseringer = emptySet(),
            )
            gjennomforingRequestProducerService.publiserEndretInnhold(
                gjennomforingId = deltaker.gjennomforing.id,
                endretAvNavIdent = "Z123456",
            )
        }
    }

    @Test
    fun `manglende kategorier feiler uten sideeffekter`() {
        val deltaker = lagDeltaker()
        val request = kategoriseringsforesporsel(UUID.randomUUID(), emptySet())

        shouldThrow<IllegalStateException> {
            service.utforEndring(
                endringRequest = request,
                deltaker = deltaker,
                kategoriseringForTiltak = null,
                navAnsatt = lagNavAnsatt(),
            )
        }

        verify(exactly = 0) {
            OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(any(), any(), any())
        }
        verify(exactly = 0) {
            gjennomforingRequestProducerService.publiserEndretInnhold(any(), any())
        }
    }

    @Test
    fun `ugyldig kodeverkvalg lagres eller publiseres ikke`() {
        val deltaker = lagDeltaker()
        val request = kategoriseringsforesporsel(UUID.randomUUID(), emptySet())
        val kategorisering = kategoriseringForTiltak(
            tiltakskode = deltaker.gjennomforing.tiltakstype.tiltakskode,
            sertifiseringer = emptySet(),
            kodeverkId = UUID.randomUUID(),
        )

        shouldThrow<IllegalArgumentException> {
            service.utforEndring(
                endringRequest = request,
                deltaker = deltaker,
                kategoriseringForTiltak = kategorisering,
                navAnsatt = lagNavAnsatt(),
            )
        }

        verify(exactly = 0) {
            OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(any(), any(), any())
        }
        verify(exactly = 0) {
            gjennomforingRequestProducerService.publiserEndretInnhold(any(), any())
        }
    }

    @Test
    fun `tilbakekalling bruker funnet gjennomføring og publiserer lagret ID`() {
        val deltaker = lagDeltaker()
        val funnetDeltaker = lagDeltaker(id = deltaker.id)
        val lagretId = UUID.randomUUID()
        val endretAv = "Z654321"
        every { deltakerService.getOrThrow(deltaker.id) } returns funnetDeltaker
        every {
            PrisinfoRepoAdapter.tilbakekallPrisinfoEndring(
                gjennomforingId = funnetDeltaker.gjennomforing.id,
            )
        } returns lagretId

        val resultat = service.utforEndring(
            endringRequest = TilbakekaltPrisendringRequest(
                endretAv = endretAv,
                endretAvEnhet = "1234",
            ),
            deltaker = deltaker,
            kategoriseringForTiltak = null,
            navAnsatt = lagNavAnsatt(),
        )

        resultat shouldBe lagretId
        verifyOrder {
            deltakerService.getOrThrow(deltaker.id)
            PrisinfoRepoAdapter.tilbakekallPrisinfoEndring(
                gjennomforingId = funnetDeltaker.gjennomforing.id,
            )
            gjennomforingRequestProducerService.produserTilbakekallPrisendring(
                gjennomforingId = funnetDeltaker.gjennomforing.id,
                totrinnskontrollId = lagretId,
                endretAvNavIdent = endretAv,
            )
        }
    }

    @Test
    fun `feil ved tilbakekalling publiseres ikke`() {
        val deltaker = lagDeltaker()
        every { deltakerService.getOrThrow(deltaker.id) } returns deltaker
        every {
            PrisinfoRepoAdapter.tilbakekallPrisinfoEndring(
                gjennomforingId = deltaker.gjennomforing.id,
            )
        } throws IllegalStateException("Kunne ikke tilbakekalle prisendring")

        shouldThrow<IllegalStateException> {
            service.utforEndring(
                endringRequest = TilbakekaltPrisendringRequest(
                    endretAv = "Z654321",
                    endretAvEnhet = "1234",
                ),
                deltaker = deltaker,
                kategoriseringForTiltak = null,
                navAnsatt = lagNavAnsatt(),
            )
        }

        verify(exactly = 0) {
            gjennomforingRequestProducerService.produserTilbakekallPrisendring(any(), any(), any())
        }
    }

    @Test
    fun `ukjent endringsforespørsel gir null uten sideeffekter`() {
        val deltaker = lagDeltaker()

        service.utforEndring(
            endringRequest = mockk<EndringRequest>(),
            deltaker = deltaker,
            kategoriseringForTiltak = null,
            navAnsatt = lagNavAnsatt(),
        ) shouldBe null

        verify(exactly = 0) {
            PrisinfoRepoAdapter.validerPrisinfoTypeKanEndres(any(), any(), any())
        }
        verify(exactly = 0) {
            PrisinfoRepoAdapter.lagreNyVentendePrisinfo(any(), any(), any())
        }
        verify(exactly = 0) {
            PrisinfoRepoAdapter.tilbakekallPrisinfoEndring(any())
        }
        verify(exactly = 0) {
            OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(any(), any(), any())
        }
        verify(exactly = 0) {
            gjennomforingRequestProducerService.produserPrisinfoEndring(any(), any(), any(), any())
        }
        verify(exactly = 0) {
            gjennomforingRequestProducerService.publiserEndretInnhold(any(), any())
        }
        verify(exactly = 0) {
            gjennomforingRequestProducerService.produserTilbakekallPrisendring(any(), any(), any())
        }
    }

    private fun kategoriseringsforesporsel(
        kodeverkId: UUID,
        sertifiseringer: Set<SertifiseringValg>,
    ) = EndretOpplaringKategoriseringRequest(
        endretAv = "request-ident",
        endretAvEnhet = "1234",
        beskrivelse = "Endret kategorisering",
        opplaringKategoriseringValg = setOf(
            OpplaringKategoriseringValgRequest(
                representerer = OpplaringKategoriseringType.BRANSJE_ID,
                valgteIder = setOf(kodeverkId),
            ),
        ),
        sertifiseringValg = sertifiseringer,
        pavirkerPris = false,
    )

    private fun kategoriseringForTiltak(
        tiltakskode: Tiltakskode,
        sertifiseringer: Set<SertifiseringValg>,
        kodeverkId: UUID = UUID.randomUUID(),
    ) = OpplaringKategoriseringResponse(
        tiltakskode = tiltakskode,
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
}
