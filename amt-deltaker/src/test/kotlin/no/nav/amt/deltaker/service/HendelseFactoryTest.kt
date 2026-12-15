package no.nav.amt.deltaker.service

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifyOrder
import no.nav.amt.deltaker.innbygger.toHendelseDeltaker
import no.nav.amt.deltaker.innbygger.toUtkastDto
import no.nav.amt.deltaker.repository.OpplaringKategoriseringRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagOpplaringKategorisering
import no.nav.amt.deltaker.utils.data.TestData.lagTiltakstype
import no.nav.amt.internapi.hendelse.HendelseAnsvarlig
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class HendelseFactoryTest {
    private val historikkService = mockk<DeltakerHistorikkService>()
    private val factory = HendelseFactory(historikkService)
    private val deltaker = lagDeltaker()
    private val navEnhet = lagNavEnhet()
    private val navAnsatt = lagNavAnsatt(navEnhetId = navEnhet.id)
    private val forsteVedtakFattet = LocalDate.of(2026, 1, 15)

    @BeforeEach
    fun setup() {
        mockkObject(PrisinfoRepoAdapter, OpplaringKategoriseringRepoAdapter)
        every { historikkService.getForsteVedtakFattet(any()) } returns forsteVedtakFattet
        every { PrisinfoRepoAdapter.hentPrisinfo(any()) } throws AssertionError("Uventet prisinfooppslag")
        every { OpplaringKategoriseringRepoAdapter.hentOpplaringKategoriseringValg(any()) } throws
            AssertionError("Uventet oppslag av opplæringsvalg")
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(PrisinfoRepoAdapter, OpplaringKategoriseringRepoAdapter)
    }

    @Nested
    inner class NyHendelseFraNavAnsatt {
        @Test
        fun `bygger hendelse med veileder som ansvarlig og bevart deltakergrunnlag`() {
            // Arrange
            val endring = HendelseType.EndreBakgrunnsinformasjon("Oppdatert bakgrunn")
            val forOpprettelse = LocalDateTime.now()
            val forventetDeltaker = deltaker.toHendelseDeltaker(forsteVedtakFattet, null, null)

            // Act
            val hendelse = factory.nyHendelseFraNavAnsatt(deltaker, navAnsatt, navEnhet, endring)

            // Assert
            assertSoftly(hendelse) {
                ansvarlig shouldBe HendelseAnsvarlig.NavVeileder(
                    id = navAnsatt.id,
                    navn = navAnsatt.navn,
                    navIdent = navAnsatt.navIdent,
                    enhet = HendelseAnsvarlig.NavVeileder.Enhet(navEnhet.id, navEnhet.enhetsnummer),
                )
                this.deltaker shouldBe forventetDeltaker
                payload shouldBe endring
                opprettet.isBefore(forOpprettelse) shouldBe false
                opprettet.isAfter(LocalDateTime.now()) shouldBe false
            }
            verify(exactly = 1) { historikkService.getForsteVedtakFattet(deltaker.id) }
            verify(exactly = 0) { PrisinfoRepoAdapter.hentPrisinfo(any()) }
            verify(exactly = 0) { OpplaringKategoriseringRepoAdapter.hentOpplaringKategoriseringValg(any()) }
        }

        @Test
        fun `beriker enkeltplassopplæring med historikk prisinfo og opplæringsvalg i samme rekkefølge`() {
            // Arrange
            val enkeltplassDeltaker = lagDeltaker(
                gjennomforing = lagDeltakerliste(
                    gjennomforingstype = GjennomforingType.Enkeltplass,
                    tiltakstype = lagTiltakstype(Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING),
                ),
            )
            val gjennomforingId = enkeltplassDeltaker.gjennomforing.id
            val prisinformasjon = PrisinformasjonDto.IngenKostnader()
            val opplaringKategorisering = lagOpplaringKategorisering()
            every { PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId) } returns prisinformasjon
            every {
                OpplaringKategoriseringRepoAdapter.hentOpplaringKategoriseringValg(gjennomforingId)
            } returns opplaringKategorisering

            // Act
            val hendelse = factory.nyHendelseFraNavAnsatt(
                enkeltplassDeltaker,
                navAnsatt,
                navEnhet,
                HendelseType.TildelPlass,
            )

            // Assert
            hendelse.deltaker shouldBe enkeltplassDeltaker.toHendelseDeltaker(
                forsteVedtakFattet,
                opplaringKategorisering,
                prisinformasjon,
            )
            verifyOrder {
                historikkService.getForsteVedtakFattet(enkeltplassDeltaker.id)
                PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId)
                OpplaringKategoriseringRepoAdapter.hentOpplaringKategoriseringValg(gjennomforingId)
            }
        }
    }

    @Nested
    inner class NyHendelseFraKoordinator {
        @Test
        fun `bygger hendelse med koordinator og enhetsnavn som ansvarlig`() {
            // Arrange
            val endring = HendelseType.TildelPlass

            // Act
            val hendelse = factory.nyHendelseFraKoordinator(deltaker, navAnsatt, navEnhet, endring)

            // Assert
            hendelse.ansvarlig shouldBe HendelseAnsvarlig.NavTiltakskoordinator(
                id = navAnsatt.id,
                navn = navAnsatt.navn,
                navIdent = navAnsatt.navIdent,
                enhet = HendelseAnsvarlig.NavTiltakskoordinator.Enhet(
                    id = navEnhet.id,
                    enhetsnummer = navEnhet.enhetsnummer,
                    navn = navEnhet.navn,
                ),
            )
            hendelse.payload shouldBe endring
        }

        @Test
        fun `bevarer manglende vedtaksdato og oppretter en ny hendelsesid for hvert kall`() {
            // Arrange
            every { historikkService.getForsteVedtakFattet(deltaker.id) } returns null

            // Act
            val forste = factory.nyHendelseFraKoordinator(deltaker, navAnsatt, navEnhet, HendelseType.TildelPlass)
            val andre = factory.nyHendelseFraKoordinator(deltaker, navAnsatt, navEnhet, HendelseType.TildelPlass)

            // Assert
            forste.deltaker.forsteVedtakFattet shouldBe null
            forste.id shouldNotBe andre.id
        }

        @Test
        fun `propagerer feil fra historikkoppslag`() {
            // Arrange
            val feil = IllegalStateException("Historikk kunne ikke hentes")
            every { historikkService.getForsteVedtakFattet(deltaker.id) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                factory.nyHendelseFraKoordinator(deltaker, navAnsatt, navEnhet, HendelseType.TildelPlass)
            }

            // Assert
            kastetFeil shouldBe feil
        }
    }

    @Test
    fun `bygger hendelse med arrangørens enhet som ansvarlig`() {
        // Arrange
        val endring = HendelseType.EndreBakgrunnsinformasjon("Oppdatert bakgrunn")

        // Act
        val hendelse = factory.nyHendelseForEndringFraArrangor(deltaker, navEnhet, endring)

        // Assert
        hendelse.ansvarlig shouldBe HendelseAnsvarlig.Arrangor(
            enhet = HendelseAnsvarlig.Arrangor.Enhet(navEnhet.id, navEnhet.enhetsnummer),
        )
        hendelse.payload shouldBe endring
    }

    @Test
    fun `bygger hendelse med systemet som ansvarlig`() {
        // Arrange
        val endring = HendelseType.AvbrytUtkast(deltaker.toUtkastDto())

        // Act
        val hendelse = factory.nyHendelseFraSystem(deltaker, endring)

        // Assert
        hendelse.ansvarlig shouldBe HendelseAnsvarlig.System
        hendelse.payload shouldBe endring
    }

    @Test
    fun `minimal prisendringshendelse gjør ingen historikk eller berikingsoppslag`() {
        // Arrange
        val enkeltplassDeltaker = lagDeltaker(
            gjennomforing = lagDeltakerliste(
                gjennomforingstype = GjennomforingType.Enkeltplass,
                tiltakstype = lagTiltakstype(Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING),
            ),
        )
        val endring = HendelseType.EnkeltplassTilbakekallPrisendring(UUID.randomUUID())

        // Act
        val hendelse = factory.nyMinimalHendelseFraNavAnsatt(enkeltplassDeltaker, navAnsatt, navEnhet, endring)

        // Assert
        hendelse.deltaker shouldBe enkeltplassDeltaker.toHendelseDeltaker(null, null, null)
        hendelse.ansvarlig shouldBe HendelseAnsvarlig.NavVeileder(
            id = navAnsatt.id,
            navn = navAnsatt.navn,
            navIdent = navAnsatt.navIdent,
            enhet = HendelseAnsvarlig.NavVeileder.Enhet(navEnhet.id, navEnhet.enhetsnummer),
        )
        hendelse.payload shouldBe endring
        verify(exactly = 0) { historikkService.getForsteVedtakFattet(any()) }
        verify(exactly = 0) { PrisinfoRepoAdapter.hentPrisinfo(any()) }
        verify(exactly = 0) { OpplaringKategoriseringRepoAdapter.hentOpplaringKategoriseringValg(any()) }
    }
}
