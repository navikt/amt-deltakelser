package no.nav.amt.deltaker.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.Called
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifySequence
import no.nav.amt.deltaker.enkeltplass.GjennomforingProducerService
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringService
import no.nav.amt.deltaker.veileder.endring.VellykketEndring
import no.nav.amt.internapi.deltaker.request.BakgrunnsinformasjonRequest
import no.nav.amt.internapi.deltaker.request.EndretOpplaringKategoriseringRequest
import no.nav.amt.internapi.deltaker.request.EndretPrisinfoRequest
import no.nav.amt.internapi.deltaker.request.OpplaringKategoriseringValgRequest
import no.nav.amt.internapi.deltaker.request.TilbakekaltPrisendringRequest
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringType
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.deltakerliste.SertifiseringValg
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.util.UUID

class VeilederEndringLagringServiceTest {
    private val gjennomforingProducerService = mockk<GjennomforingProducerService>()
    private val deltakerEndringService = mockk<DeltakerEndringService>()
    private val lagrer = VeilederEndringLagringService(gjennomforingProducerService, deltakerEndringService)
    private val deltaker = lagDeltaker()
    private val endringResultat = VellykketEndring(deltaker, erFremtidigEndring = true)
    private val navAnsatt = lagNavAnsatt(navIdent = "Z654321")
    private val endretAv = "Z123456"
    private val endretAvEnhet = "1234"
    private val prisinfoRequest = EndretPrisinfoRequest(
        endretAv = endretAv,
        endretAvEnhet = endretAvEnhet,
        prisinfo = PrisinformasjonDto.Anskaffelse(pris = 5000),
        begrunnelse = "Ny pris",
        prisinformasjonId = UUID.randomUUID(),
    )
    private val kategoriseringRequest = EndretOpplaringKategoriseringRequest(
        endretAv = endretAv,
        endretAvEnhet = endretAvEnhet,
        beskrivelse = "Endret opplæring",
        opplaringKategoriseringValg = setOf(
            OpplaringKategoriseringValgRequest(
                representerer = OpplaringKategoriseringType.BRANSJE_ID,
                valgteIder = setOf(UUID.randomUUID()),
            ),
        ),
        sertifiseringValg = setOf(SertifiseringValg(id = 1, navn = "Truckfører T1")),
        pavirkerPris = false,
    )
    private val kategoriseringForTiltak = OpplaringKategoriseringResponse(
        tiltakskode = deltaker.gjennomforing.tiltakstype.tiltakskode,
        alternativer = emptyList(),
    )

    @BeforeEach
    fun setup() {
        every { deltakerEndringService.upsertEndring(any(), any(), any()) } returns mockk()
    }

    @Nested
    inner class LagreEndring {
        @Test
        fun `vanlig endring lagres med opprinnelig forespørsel og beregningsresultat`() {
            // Arrange
            val request = BakgrunnsinformasjonRequest(endretAv, endretAvEnhet, "Ny bakgrunn")

            // Act
            lagrer.lagreEndring(deltaker, request, endringResultat, navAnsatt, null)

            // Assert
            verify(exactly = 1) {
                deltakerEndringService.upsertEndring(request, endringResultat, navAnsatt)
            }
            verify { gjennomforingProducerService wasNot Called }
        }

        @Test
        fun `kategorisering lagres og produseres før deltakerendringen`() {
            // Arrange
            every {
                gjennomforingProducerService.lagreOgProduserEnkeltplassEndreInnhold(any(), any(), any(), any(), any())
            } just Runs

            // Act
            lagrer.lagreEndring(deltaker, kategoriseringRequest, endringResultat, navAnsatt, kategoriseringForTiltak)

            // Assert
            verifySequence {
                gjennomforingProducerService.lagreOgProduserEnkeltplassEndreInnhold(
                    gjennomforingId = deltaker.gjennomforing.id,
                    kodeverkValg = kategoriseringRequest.kodeverkValg(),
                    sertifiseringValg = kategoriseringRequest.sertifiseringValg,
                    kategoriseringForTiltak = kategoriseringForTiltak,
                    endretAvNavIdent = navAnsatt.navIdent,
                )
                deltakerEndringService.upsertEndring(kategoriseringRequest, endringResultat, navAnsatt)
            }
        }

        @Test
        fun `prisendring påføres returnert prisinformasjons-ID før deltakerendringen lagres`() {
            // Arrange
            val prisinformasjonId = UUID.randomUUID()
            every {
                gjennomforingProducerService.lagreOgProduserPrisinfoEndring(any(), any(), any(), any(), any())
            } returns prisinformasjonId

            // Act
            lagrer.lagreEndring(deltaker, prisinfoRequest, endringResultat, navAnsatt, null)

            // Assert
            verifySequence {
                gjennomforingProducerService.lagreOgProduserPrisinfoEndring(
                    gjennomforingId = deltaker.gjennomforing.id,
                    prisinfo = prisinfoRequest.prisinfo,
                    begrunnelse = "Ny pris",
                    endretAvNavIdent = endretAv,
                    deltakerStatus = deltaker.status.type,
                )
                deltakerEndringService.upsertEndring(
                    prisinfoRequest.copy(prisinformasjonId = prisinformasjonId),
                    endringResultat,
                    navAnsatt,
                )
            }
        }

        @Test
        fun `tilbakekall påføres returnert prisinformasjons-ID før deltakerendringen lagres`() {
            // Arrange
            val prisinformasjonId = UUID.randomUUID()
            val request = TilbakekaltPrisendringRequest(endretAv, endretAvEnhet, UUID.randomUUID())
            every {
                gjennomforingProducerService.produserTilbakekallPrisendring(deltaker.id, endretAv)
            } returns prisinformasjonId

            // Act
            lagrer.lagreEndring(deltaker, request, endringResultat, navAnsatt, null)

            // Assert
            verifySequence {
                gjennomforingProducerService.produserTilbakekallPrisendring(deltaker.id, endretAv)
                deltakerEndringService.upsertEndring(
                    request.copy(prisinformasjonId = prisinformasjonId),
                    endringResultat,
                    navAnsatt,
                )
            }
        }

        @Test
        fun `manglende kodeverk stopper før kategorisering eller deltakerendring lagres`() {
            // Arrange
            val request = kategoriseringRequest

            // Act
            val feil = shouldThrow<IllegalStateException> {
                lagrer.lagreEndring(deltaker, request, endringResultat, navAnsatt, null)
            }

            // Assert
            feil.message shouldBe "Kodeverk mangler"
            verify { listOf(gjennomforingProducerService, deltakerEndringService) wasNot Called }
        }

        @Test
        fun `manglende begrunnelse stopper før prisinfo eller deltakerendring lagres`() {
            // Arrange
            val request = prisinfoRequest.copy(begrunnelse = null)

            // Act
            val feil = shouldThrow<IllegalArgumentException> {
                lagrer.lagreEndring(deltaker, request, endringResultat, navAnsatt, null)
            }

            // Assert
            feil.message shouldBe "EndretPrisinfoRequest krever begrunnelse for deltaker ${deltaker.id}"
            verify { listOf(gjennomforingProducerService, deltakerEndringService) wasNot Called }
        }

        @Test
        fun `feil ved gjennomføringsendring videreføres uten å lagre deltakerendringen`() {
            // Arrange
            val feil = IllegalStateException("Prisendring kunne ikke lagres")
            every {
                gjennomforingProducerService.lagreOgProduserPrisinfoEndring(any(), any(), any(), any(), any())
            } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                lagrer.lagreEndring(deltaker, prisinfoRequest, endringResultat, navAnsatt, null)
            }

            // Assert
            kastetFeil shouldBe feil
            verify { deltakerEndringService wasNot Called }
        }

        @Test
        fun `feil ved lagring av deltakerendring videreføres etter gjennomføringsendringen`() {
            // Arrange
            val feil = IllegalStateException("Deltakerendring kunne ikke lagres")
            val prisinformasjonId = UUID.randomUUID()
            val request = TilbakekaltPrisendringRequest(endretAv, endretAvEnhet)
            val requestMedPrisinfo = request.copy(prisinformasjonId = prisinformasjonId)
            every {
                gjennomforingProducerService.produserTilbakekallPrisendring(deltaker.id, endretAv)
            } returns prisinformasjonId
            every {
                deltakerEndringService.upsertEndring(requestMedPrisinfo, endringResultat, navAnsatt)
            } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                lagrer.lagreEndring(deltaker, request, endringResultat, navAnsatt, null)
            }

            // Assert
            kastetFeil shouldBe feil
            verifySequence {
                gjennomforingProducerService.produserTilbakekallPrisendring(deltaker.id, endretAv)
                deltakerEndringService.upsertEndring(requestMedPrisinfo, endringResultat, navAnsatt)
            }
        }
    }
}
