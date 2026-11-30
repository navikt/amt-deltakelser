package no.nav.amt.deltaker.enkeltplass

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.Called
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifySequence
import no.nav.amt.deltaker.model.Vedtaksinformasjon
import no.nav.amt.deltaker.repository.OpplaringKategoriseringRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse.Alternativ
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse.Seleksjonstype
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringType
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringValg.ValgteFelt
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Anskaffelse
import no.nav.amt.lib.models.deltakerliste.SertifiseringValg
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.UUID

class EnkeltplassLagringServiceTest {
    private val vedtakService = mockk<VedtakService>()
    private val service = EnkeltplassLagringService(vedtakService)
    private val gjennomforingId = UUID.randomUUID()
    private val kodeverkId = UUID.randomUUID()
    private val sertifiseringer = setOf(SertifiseringValg(id = 1, navn = "Truckførerbevis"))
    private val kategoriseringForTiltak = OpplaringKategoriseringResponse(
        tiltakskode = Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING,
        alternativer = listOf(
            Alternativ.Verdigruppe(
                id = UUID.randomUUID(),
                visningsnavn = "Bransje",
                pakrevd = false,
                representerer = OpplaringKategoriseringType.BRANSJE_ID,
                seleksjonstype = Seleksjonstype.ENKELTVALG,
                alternativer = listOf(
                    Alternativ.Verdi(id = kodeverkId, visningsnavn = "Bygg og anlegg"),
                    Alternativ.Verdi(id = UUID.randomUUID(), visningsnavn = "Helse og omsorg"),
                ),
            ),
        ),
    )
    private val forventetKategorisering = setOf(
        ValgteFelt(
            representerer = OpplaringKategoriseringType.BRANSJE_ID,
            valg = mapOf(kodeverkId to "Bygg og anlegg"),
        ),
    )

    @BeforeEach
    fun setup() {
        mockkObject(PrisinfoRepoAdapter, OpplaringKategoriseringRepoAdapter)
        every { PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(any(), any()) } returns UUID.randomUUID()
        every { OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(any(), any(), any()) } just Runs
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(PrisinfoRepoAdapter, OpplaringKategoriseringRepoAdapter)
    }

    @Nested
    inner class LagreVedtakIkkeFattet {
        @ParameterizedTest
        @ValueSource(booleans = [false, true])
        fun `returnerer deltakeren med lagret vedtaksinformasjon uten å endre øvrige felt`(harVedtakFraFor: Boolean) {
            // Arrange
            val navEnhet = lagNavEnhet()
            val navAnsatt = lagNavAnsatt(navEnhetId = navEnhet.id)
            val opprinneligDeltaker = lagDeltaker(status = lagDeltakerStatus(DeltakerStatus.Type.UTKAST_TIL_PAMELDING))
            val deltaker = opprinneligDeltaker.copy(
                vedtaksinformasjon = if (harVedtakFraFor) {
                    Vedtaksinformasjon(
                        fattet = null,
                        fattetAvNav = false,
                        opprettet = opprinneligDeltaker.opprettet,
                        opprettetAv = UUID.randomUUID(),
                        opprettetAvEnhet = UUID.randomUUID(),
                        sistEndret = opprinneligDeltaker.sistEndret,
                        sistEndretAv = UUID.randomUUID(),
                        sistEndretAvEnhet = UUID.randomUUID(),
                    )
                } else {
                    null
                },
            )
            val vedtak = lagVedtak(
                deltakerVedVedtak = deltaker,
                opprettetAv = navAnsatt,
                opprettetAvEnhet = navEnhet,
            )
            every { vedtakService.opprettEllerOppdaterVedtak(any(), any(), any(), any(), any()) } returns vedtak

            // Act
            val resultat = service.lagreVedtakIkkeFattet(deltaker, navAnsatt, navEnhet)

            // Assert
            resultat shouldBe deltaker.copy(
                vedtaksinformasjon = Vedtaksinformasjon(
                    fattet = vedtak.fattet,
                    fattetAvNav = vedtak.fattetAvNav,
                    opprettet = vedtak.opprettet,
                    opprettetAv = vedtak.opprettetAv,
                    opprettetAvEnhet = vedtak.opprettetAvEnhet,
                    sistEndret = vedtak.sistEndret,
                    sistEndretAv = vedtak.sistEndretAv,
                    sistEndretAvEnhet = vedtak.sistEndretAvEnhet,
                ),
            )
            verify(exactly = 1) {
                vedtakService.opprettEllerOppdaterVedtak(
                    fattetAvNav = false,
                    endretAv = navAnsatt,
                    endretAvEnhet = navEnhet,
                    deltaker = deltaker.toDeltakerVedVedtak(),
                    fattetDato = null,
                )
            }
            verify { listOf(PrisinfoRepoAdapter, OpplaringKategoriseringRepoAdapter) wasNot Called }
        }

        @Test
        fun `viderefører feil fra lagring av vedtak`() {
            // Arrange
            val deltaker = lagDeltaker()
            val navEnhet = lagNavEnhet()
            val navAnsatt = lagNavAnsatt(navEnhetId = navEnhet.id)
            val feil = IllegalStateException("Vedtak kunne ikke lagres")
            every { vedtakService.opprettEllerOppdaterVedtak(any(), any(), any(), any(), any()) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                service.lagreVedtakIkkeFattet(deltaker, navAnsatt, navEnhet)
            }

            // Assert
            kastetFeil shouldBe feil
            verify { listOf(PrisinfoRepoAdapter, OpplaringKategoriseringRepoAdapter) wasNot Called }
        }
    }

    @Nested
    inner class LagreKategoriseringOgPrisinfo {
        @Test
        fun `lagrer prisinformasjon før valgte kategoriseringer og sertifiseringer`() {
            // Arrange
            val prisinformasjon = Anskaffelse(1234)

            // Act
            service.lagreKategoriseringOgPrisinfo(
                gjennomforingId = gjennomforingId,
                kodeverkValg = setOf(kodeverkId),
                sertifiseringValg = sertifiseringer,
                prisinformasjon = prisinformasjon,
                kategoriseringForTiltak = kategoriseringForTiltak,
            )

            // Assert
            verifySequence {
                PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(gjennomforingId, prisinformasjon)
                OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
                    gjennomforingId,
                    forventetKategorisering,
                    sertifiseringer,
                )
            }
            verify { vedtakService wasNot Called }
        }

        @ParameterizedTest
        @ValueSource(booleans = [false, true])
        fun `beholder forskjellen mellom manglende valg og tomme sett`(harTommeSett: Boolean) {
            // Arrange
            val kodeverkValg = if (harTommeSett) emptySet<UUID>() else null
            val sertifiseringValg = if (harTommeSett) emptySet<SertifiseringValg>() else null

            // Act
            service.lagreKategoriseringOgPrisinfo(
                gjennomforingId = gjennomforingId,
                kodeverkValg = kodeverkValg,
                sertifiseringValg = sertifiseringValg,
                prisinformasjon = null,
                kategoriseringForTiltak = kategoriseringForTiltak,
            )

            // Assert
            verify(exactly = 1) {
                OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
                    gjennomforingId,
                    if (harTommeSett) emptySet() else null,
                    sertifiseringValg,
                )
            }
            verify { listOf(PrisinfoRepoAdapter, vedtakService) wasNot Called }
        }

        @ParameterizedTest
        @ValueSource(booleans = [false, true])
        fun `kategorisering og sertifisering kan oppdateres hver for seg`(harKodeverkValg: Boolean) {
            // Arrange
            val kodeverkValg = if (harKodeverkValg) setOf(kodeverkId) else null
            val sertifiseringValg = if (harKodeverkValg) null else sertifiseringer

            // Act
            service.lagreKategoriseringOgPrisinfo(
                gjennomforingId = gjennomforingId,
                kodeverkValg = kodeverkValg,
                sertifiseringValg = sertifiseringValg,
                prisinformasjon = null,
                kategoriseringForTiltak = kategoriseringForTiltak,
            )

            // Assert
            verify(exactly = 1) {
                OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
                    gjennomforingId,
                    if (harKodeverkValg) forventetKategorisering else null,
                    sertifiseringValg,
                )
            }
            verify { listOf(PrisinfoRepoAdapter, vedtakService) wasNot Called }
        }

        @Test
        fun `feil ved lagring av prisinformasjon stopper før kategorisering lagres`() {
            // Arrange
            val prisinformasjon = Anskaffelse(1234)
            val feil = IllegalStateException("Prisinformasjon kunne ikke lagres")
            every { PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(any(), any()) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                service.lagreKategoriseringOgPrisinfo(
                    gjennomforingId,
                    setOf(kodeverkId),
                    sertifiseringer,
                    prisinformasjon,
                    kategoriseringForTiltak,
                )
            }

            // Assert
            kastetFeil shouldBe feil
            verify { listOf(OpplaringKategoriseringRepoAdapter, vedtakService) wasNot Called }
        }

        @Test
        fun `ugyldig kategoriseringsvalg videreføres etter prislagring uten å lagre valg`() {
            // Arrange
            val prisinformasjon = Anskaffelse(1234)
            val ugyldigId = UUID.randomUUID()

            // Act
            val feil = shouldThrow<IllegalArgumentException> {
                service.lagreKategoriseringOgPrisinfo(
                    gjennomforingId,
                    setOf(ugyldigId),
                    sertifiseringer,
                    prisinformasjon,
                    kategoriseringForTiltak,
                )
            }

            // Assert
            feil.message shouldContain "Ugyldig kategoriseringsvalg"
            verify(exactly = 1) { PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(gjennomforingId, prisinformasjon) }
            verify { listOf(OpplaringKategoriseringRepoAdapter, vedtakService) wasNot Called }
        }

        @Test
        fun `viderefører feil ved lagring av kategorisering etter at prisinformasjon er lagret`() {
            // Arrange
            val prisinformasjon = Anskaffelse(1234)
            val feil = IllegalStateException("Kategorisering kunne ikke lagres")
            every { OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(any(), any(), any()) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                service.lagreKategoriseringOgPrisinfo(
                    gjennomforingId,
                    setOf(kodeverkId),
                    sertifiseringer,
                    prisinformasjon,
                    kategoriseringForTiltak,
                )
            }

            // Assert
            kastetFeil shouldBe feil
            verifySequence {
                PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(gjennomforingId, prisinformasjon)
                OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
                    gjennomforingId,
                    forventetKategorisering,
                    sertifiseringer,
                )
            }
            verify { vedtakService wasNot Called }
        }
    }
}
