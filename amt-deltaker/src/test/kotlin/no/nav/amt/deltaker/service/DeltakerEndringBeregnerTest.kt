package no.nav.amt.deltaker.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.Called
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifyOrder
import no.nav.amt.deltaker.repository.OpplaringKategoriseringRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagOpplaringKategorisering
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringService
import no.nav.amt.deltaker.veileder.endring.VellykketEndring
import no.nav.amt.internapi.deltaker.request.AvsluttDeltakelseRequest
import no.nav.amt.internapi.deltaker.request.BakgrunnsinformasjonRequest
import no.nav.amt.internapi.deltaker.request.DeltakelsesmengdeRequest
import no.nav.amt.internapi.deltaker.request.EndretOpplaringKategoriseringRequest
import no.nav.amt.internapi.deltaker.request.EndretPrisinfoRequest
import no.nav.amt.internapi.deltaker.request.TilbakekaltPrisendringRequest
import no.nav.amt.internapi.deltaker.request.toEndring
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltaker.Innhold
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.testing.utils.TestData.randomEnhetsnummer
import no.nav.amt.lib.testing.utils.TestData.randomNavIdent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.util.UUID

class DeltakerEndringBeregnerTest {
    private val deltakerEndringService = mockk<DeltakerEndringService>()
    private val deltakerHistorikkService = mockk<DeltakerHistorikkService>()
    private val beregner = DeltakerEndringBeregner(deltakerEndringService, deltakerHistorikkService)
    private val endretAv = randomNavIdent()
    private val endretAvEnhet = randomEnhetsnummer()
    private val beskrivelse = "Eksisterende beskrivelse"
    private val deltaker = lagDeltaker(
        startdato = LocalDate.now().minusMonths(1),
        sluttdato = LocalDate.now().plusMonths(3),
        innhold = Deltakelsesinnhold(
            ledetekst = "ledetekst",
            innhold = listOf(Innhold.createFritekstInnhold(beskrivelse)),
        ),
    )
    private val kategoriseringRequest = EndretOpplaringKategoriseringRequest(
        endretAv = endretAv,
        endretAvEnhet = endretAvEnhet,
        beskrivelse = beskrivelse,
        opplaringKategoriseringValg = emptySet(),
        sertifiseringValg = emptySet(),
        pavirkerPris = false,
    )
    private val prisinfoRequest = EndretPrisinfoRequest(
        endretAv = endretAv,
        endretAvEnhet = endretAvEnhet,
        prisinfo = PrisinformasjonDto.Anskaffelse(pris = 5000),
        begrunnelse = "Oppdatert pris",
    )
    private val deltakelsesmengdeRequest = DeltakelsesmengdeRequest(
        endretAv = endretAv,
        endretAvEnhet = endretAvEnhet,
        forslagId = null,
        deltakelsesprosent = 50,
        dagerPerUke = 3,
        begrunnelse = null,
        gyldigFra = LocalDate.now(),
    )

    @BeforeEach
    fun setup() {
        mockkObject(OpplaringKategoriseringRepoAdapter, PrisinfoRepoAdapter)
        every { OpplaringKategoriseringRepoAdapter.erUendretValg(any(), any()) } throws
            AssertionError("Uventet oppslag av opplæringsvalg")
        every { PrisinfoRepoAdapter.erUendretPrisinfo(any(), any()) } throws
            AssertionError("Uventet prisinfooppslag")
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(OpplaringKategoriseringRepoAdapter, PrisinfoRepoAdapter)
    }

    @Nested
    inner class Beregn {
        @Test
        fun `beregner endret bakgrunnsinformasjon uten å hente historikk`() {
            // Arrange
            val request = BakgrunnsinformasjonRequest(endretAv, endretAvEnhet, "Ny bakgrunn")
            every { deltakerEndringService.opprettModellFraRequest(request, deltaker) } returns
                DeltakerEndring.Endring.EndreBakgrunnsinformasjon(request.bakgrunnsinformasjon)

            // Act
            val resultat = beregner.beregn(request, deltaker)

            // Assert
            resultat shouldBe VellykketEndring(deltaker.copy(bakgrunnsinformasjon = request.bakgrunnsinformasjon))
            verify(exactly = 1) { deltakerEndringService.opprettModellFraRequest(request, deltaker) }
            verify { deltakerHistorikkService wasNot Called }
        }

        @Test
        fun `identisk kategorisering og beskrivelse stopper flyten før endringsmapping`() {
            // Arrange
            every {
                OpplaringKategoriseringRepoAdapter.erUendretValg(deltaker.gjennomforing.id, kategoriseringRequest)
            } returns true

            // Act
            val resultat = beregner.beregn(kategoriseringRequest, deltaker)

            // Assert
            resultat.shouldBeNull()
            verify { listOf(deltakerEndringService, deltakerHistorikkService) wasNot Called }
        }

        @Test
        fun `kun endrede kategoriseringsvalg fortsetter flyten med uendret deltaker`() {
            // Arrange
            every {
                OpplaringKategoriseringRepoAdapter.erUendretValg(deltaker.gjennomforing.id, kategoriseringRequest)
            } returns false

            // Act
            val resultat = beregner.beregn(kategoriseringRequest, deltaker)

            // Assert
            resultat shouldBe VellykketEndring(deltaker)
            verify { listOf(deltakerEndringService, deltakerHistorikkService) wasNot Called }
        }

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `endret beskrivelse beregnes uavhengig av om kategoriseringsvalg er uendret`(valgErUendret: Boolean) {
            // Arrange
            val request = kategoriseringRequest.copy(beskrivelse = "Ny beskrivelse")
            every {
                OpplaringKategoriseringRepoAdapter.erUendretValg(deltaker.gjennomforing.id, request)
            } returns valgErUendret
            every { deltakerEndringService.opprettModellFraRequest(request, deltaker) } returns
                DeltakerEndring.Endring.EndreOpplaringKategorisering(
                    opplaringKategoriseringValg = lagOpplaringKategorisering(),
                    beskrivelse = request.beskrivelse,
                )

            // Act
            val resultat = beregner.beregn(request, deltaker)

            // Assert
            resultat.shouldNotBeNull().deltaker shouldBe deltaker.copy(
                deltakelsesinnhold = Deltakelsesinnhold(
                    ledetekst = deltaker.gjennomforing.tiltakstype.innhold
                        ?.ledetekst,
                    innhold = listOf(Innhold.createFritekstInnhold(request.beskrivelse)),
                ),
            )
            verifyOrder {
                OpplaringKategoriseringRepoAdapter.erUendretValg(deltaker.gjennomforing.id, request)
                deltakerEndringService.opprettModellFraRequest(request, deltaker)
            }
        }

        @Test
        fun `identisk prisinformasjon stopper flyten før endringsmapping`() {
            // Arrange
            every { PrisinfoRepoAdapter.erUendretPrisinfo(deltaker.gjennomforing.id, prisinfoRequest) } returns true

            // Act
            val resultat = beregner.beregn(prisinfoRequest, deltaker)

            // Assert
            resultat.shouldBeNull()
            verify { listOf(deltakerEndringService, deltakerHistorikkService) wasNot Called }
        }

        @Test
        fun `endret prisinformasjon fortsetter flyten med uendret deltaker`() {
            // Arrange
            every { PrisinfoRepoAdapter.erUendretPrisinfo(deltaker.gjennomforing.id, prisinfoRequest) } returns false
            every { deltakerEndringService.opprettModellFraRequest(prisinfoRequest, deltaker) } returns
                DeltakerEndring.Endring.EndrePrisinfo(prisinfoRequest.prisinfo, prisinfoRequest.begrunnelse)

            // Act
            val resultat = beregner.beregn(prisinfoRequest, deltaker)

            // Assert
            resultat shouldBe VellykketEndring(deltaker)
            verifyOrder {
                PrisinfoRepoAdapter.erUendretPrisinfo(deltaker.gjennomforing.id, prisinfoRequest)
                deltakerEndringService.opprettModellFraRequest(prisinfoRequest, deltaker)
            }
        }

        @Test
        fun `tilbakekall fortsetter flyten uten prisinformasjonId og uten oppslag`() {
            // Arrange
            val request = TilbakekaltPrisendringRequest(endretAv, endretAvEnhet)

            // Act
            val resultat = beregner.beregn(request, deltaker)

            // Assert
            resultat shouldBe VellykketEndring(deltaker)
            verify {
                listOf(
                    deltakerEndringService,
                    deltakerHistorikkService,
                    OpplaringKategoriseringRepoAdapter,
                    PrisinfoRepoAdapter,
                ) wasNot Called
            }
        }

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `uendret deltaker godkjenner forslag bare når forslagId finnes`(harForslag: Boolean) {
            // Arrange
            val sluttdato = LocalDate.now().minusDays(1)
            val avsluttetDeltaker = deltaker.copy(sluttdato = sluttdato)
            val request = AvsluttDeltakelseRequest(
                endretAv = endretAv,
                endretAvEnhet = endretAvEnhet,
                forslagId = if (harForslag) UUID.randomUUID() else null,
                sluttdato = sluttdato,
                aarsak = null,
                begrunnelse = null,
                harFullfort = null,
            )
            every { deltakerEndringService.opprettModellFraRequest(request, avsluttetDeltaker) } returns
                DeltakerEndring.Endring.AvsluttDeltakelse(null, sluttdato, null, null)
            every { deltakerEndringService.godkjennForslagForUendretDeltaker(request) } just Runs

            // Act
            val resultat = beregner.beregn(request, avsluttetDeltaker)

            // Assert
            resultat.shouldBeNull()
            verify(exactly = if (harForslag) 1 else 0) {
                deltakerEndringService.godkjennForslagForUendretDeltaker(request)
            }
            verify { deltakerHistorikkService wasNot Called }
        }

        @ParameterizedTest
        @ValueSource(ints = [-1, 11])
        fun `ugyldig gyldigFra kaster feil før historikkoppslag`(dagerFraStart: Long) {
            // Arrange
            val startdato = LocalDate.of(2026, 1, 1)
            val deltakerMedDatointervall = deltaker.copy(startdato = startdato, sluttdato = startdato.plusDays(10))
            val request = deltakelsesmengdeRequest.copy(gyldigFra = startdato.plusDays(dagerFraStart))
            every { deltakerEndringService.opprettModellFraRequest(request, deltakerMedDatointervall) } returns request.toEndring()

            // Act
            val feil = shouldThrow<IllegalArgumentException> {
                beregner.beregn(request, deltakerMedDatointervall)
            }

            // Assert
            feil.message shouldBe if (dagerFraStart < 0) {
                "gyldigFra (${request.gyldigFra}) kan ikke være før startdato ($startdato)"
            } else {
                "gyldigFra (${request.gyldigFra}) kan ikke være etter sluttdato (${deltakerMedDatointervall.sluttdato})"
            }
            verify { deltakerHistorikkService wasNot Called }
        }

        @ParameterizedTest
        @ValueSource(ints = [0, 5])
        fun `deltakelsesmengde bruker historikk og bevarer om endringen er fremtidig`(dagerFraIDag: Long) {
            // Arrange
            val request = deltakelsesmengdeRequest.copy(gyldigFra = LocalDate.now().plusDays(dagerFraIDag))
            every { deltakerEndringService.opprettModellFraRequest(request, deltaker) } returns request.toEndring()
            every { deltakerHistorikkService.getForDeltaker(deltaker.id) } returns emptyList()

            // Act
            val resultat = beregner.beregn(request, deltaker)

            // Assert
            resultat shouldBe if (dagerFraIDag == 0L) {
                VellykketEndring(deltaker.copy(deltakelsesprosent = 50F, dagerPerUke = 3F))
            } else {
                VellykketEndring(deltaker, erFremtidigEndring = true)
            }
            verifyOrder {
                deltakerEndringService.opprettModellFraRequest(request, deltaker)
                deltakerHistorikkService.getForDeltaker(deltaker.id)
            }
        }

        @Test
        fun `feil fra historikkoppslag videreføres til kalleren`() {
            // Arrange
            val feil = IllegalStateException("Historikk kunne ikke hentes")
            every { deltakerEndringService.opprettModellFraRequest(deltakelsesmengdeRequest, deltaker) } returns
                deltakelsesmengdeRequest.toEndring()
            every { deltakerHistorikkService.getForDeltaker(deltaker.id) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                beregner.beregn(deltakelsesmengdeRequest, deltaker)
            }

            // Assert
            kastetFeil shouldBe feil
        }
    }
}
