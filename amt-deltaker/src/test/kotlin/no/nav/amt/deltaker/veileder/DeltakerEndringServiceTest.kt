package no.nav.amt.deltaker.veileder

import io.kotest.assertions.assertSoftly
import io.kotest.matchers.result.shouldBeFailure
import io.kotest.matchers.result.shouldBeSuccess
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.amt.deltaker.extensions.tilVedtaksInformasjon
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.service.DeltakerTestUtils
import no.nav.amt.deltaker.utils.IntegrationTestWithDbBase
import no.nav.amt.deltaker.utils.assertProducedForslag
import no.nav.amt.deltaker.utils.assertProducedHendelse
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerEndring
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagForslag
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.deltaker.utils.data.TestRepository
import no.nav.amt.deltaker.veileder.endring.VellykketEndring
import no.nav.amt.internapi.deltaker.request.BakgrunnsinformasjonRequest
import no.nav.amt.internapi.deltaker.request.EndretInnholdRequest
import no.nav.amt.internapi.deltaker.request.EndretPrisinfoRequest
import no.nav.amt.internapi.deltaker.request.FjernOppstartsdatoRequest
import no.nav.amt.internapi.deltaker.request.ForlengDeltakelseRequest
import no.nav.amt.internapi.deltaker.request.IkkeAktuellRequest
import no.nav.amt.internapi.deltaker.request.InnholdsElementRequest
import no.nav.amt.internapi.deltaker.request.TilbakekaltPrisendringRequest
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.arrangor.melding.EndringAarsak
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Innhold
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengde
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengder
import no.nav.amt.lib.testing.utils.TestData
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class DeltakerEndringServiceTest : IntegrationTestWithDbBase() {
    private val navEnhetInTest = TestData.lagNavEnhet(enhetsnummer = "0326")
    private val navAnsattInTest = TestData.lagNavAnsatt(navEnhetId = navEnhetInTest.id)

    @BeforeEach
    fun setup() {
        navEnhetRepository.upsert(navEnhetInTest)
        navAnsattRepository.upsert(navAnsattInTest)
    }

    @Test
    fun `upsertEndring - endret bakgrunnsinformasjon - upserter endring og returnerer deltaker`() {
        // Arrange
        val deltaker = lagDeltaker()
        val endringResultat = VellykketEndring(deltaker = deltaker)
        TestRepository.insert(deltaker)

        val endringsrequest = BakgrunnsinformasjonRequest(
            endretAv = navAnsattInTest.navIdent,
            endretAvEnhet = navEnhetInTest.enhetsnummer,
            bakgrunnsinformasjon = "Nye opplysninger",
        )

        // Act
        deltakerEndringService.upsertEndring(
            endringResultat = endringResultat,
            endringRequest = endringsrequest,
            endretAvNavAnsatt = navAnsattInTest,
        )

        // Assert
        assertSoftly(deltakerEndringRepository.getForDeltaker(deltaker.id).first()) {
            endretAv shouldBe navAnsattInTest.id
            endretAvEnhet shouldBe navEnhetInTest.id

            assertSoftly(endring.shouldBeInstanceOf<DeltakerEndring.Endring.EndreBakgrunnsinformasjon>()) {
                bakgrunnsinformasjon shouldBe endringsrequest.bakgrunnsinformasjon
            }
        }

        outboxService.assertProducedHendelse<HendelseType.EndreBakgrunnsinformasjon>(deltaker.id)
    }

    @Test
    fun `upsertEndring - endret innhold - upserter og returnerer endring`() {
        // Arrange
        val deltaker = lagDeltaker()
        val tiltaksinnhold = deltaker.gjennomforing.tiltakstype.innhold!!
            .innholdselementer[0]
        val nyttInnhold = InnholdsElementRequest(innholdskode = tiltaksinnhold.innholdskode, beskrivelse = null)
        val expectedInnhold = Innhold(
            innholdskode = nyttInnhold.innholdskode,
            beskrivelse = nyttInnhold.beskrivelse,
            valgt = true,
            tekst = tiltaksinnhold.tekst,
        )
        TestRepository.insert(deltaker)

        val endringsrequest = EndretInnholdRequest(
            endretAv = navAnsattInTest.navIdent,
            endretAvEnhet = navEnhetInTest.enhetsnummer,
            innholdselementer = listOf(nyttInnhold),
        )

        // Act
        val resultat = deltakerEndringService
            .upsertEndring(
                endringResultat = VellykketEndring(deltaker),
                endringRequest = endringsrequest,
                endretAvNavAnsatt = navAnsattInTest,
            ).endring

        // Assert
        assertSoftly(resultat.shouldBeInstanceOf<DeltakerEndring.Endring.EndreInnhold>()) {
            innhold shouldBe listOf(expectedInnhold)
            ledetekst shouldBe deltaker.gjennomforing.tiltakstype.innhold!!
                .ledetekst
        }

        assertSoftly(deltakerEndringRepository.getForDeltaker(deltaker.id).first()) {
            endretAv shouldBe navAnsattInTest.id
            endretAvEnhet shouldBe navEnhetInTest.id

            assertSoftly(endring.shouldBeInstanceOf<DeltakerEndring.Endring.EndreInnhold>()) {
                innhold shouldBe listOf(expectedInnhold)
                ledetekst shouldBe deltaker.gjennomforing.tiltakstype.innhold!!
                    .ledetekst
            }
        }

        outboxService.assertProducedHendelse<HendelseType.EndreInnhold>(deltaker.id)
    }

    @Test
    fun `upsertEndring - forleng deltakelse - upserter endring og returnerer deltaker`() {
        // Arrange
        val deltaker = lagDeltaker()
        val forslag = lagForslag(deltakerId = deltaker.id)
        TestRepository.insertAll(deltaker, forslag)

        val endringsrequest = ForlengDeltakelseRequest(
            endretAv = navAnsattInTest.navIdent,
            endretAvEnhet = navEnhetInTest.enhetsnummer,
            sluttdato = LocalDate.now().plusMonths(1),
            begrunnelse = "begrunnelse",
            pavirkerPris = false,
            forslagId = forslag.id,
        )

        // Act
        deltakerEndringService.upsertEndring(
            endringResultat = VellykketEndring(deltaker),
            endringRequest = endringsrequest,
            endretAvNavAnsatt = navAnsattInTest,
        )

        // Assert
        assertSoftly(deltakerEndringRepository.getForDeltaker(deltaker.id).first()) {
            endretAv shouldBe navAnsattInTest.id
            endretAvEnhet shouldBe navEnhetInTest.id

            assertSoftly(endring.shouldBeInstanceOf<DeltakerEndring.Endring.ForlengDeltakelse>()) {
                sluttdato shouldBe endringsrequest.sluttdato
                begrunnelse shouldBe endringsrequest.begrunnelse
            }
        }

        val forslagFraDb = forslagRepository.getOrThrow(forslag.id)
        assertSoftly(forslagFraDb.status.shouldBeInstanceOf<ForslagFraTiltaksarrangor.Status.Godkjent>()) {
            godkjentAv shouldBe ForslagFraTiltaksarrangor.NavAnsatt(
                id = navAnsattInTest.id,
                enhetId = navEnhetInTest.id,
            )
        }

        outboxService.assertProducedHendelse<HendelseType.ForlengDeltakelse>(deltaker.id)
        outboxService.assertProducedForslag<ForslagFraTiltaksarrangor.Status.Godkjent>(forslag.id)
    }

    @Test
    fun `upsertEndring - ikke aktuell - upserter endring og returnerer deltaker`() {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.VENTER_PA_OPPSTART),
        )
        val forslag = lagForslag(
            deltakerId = deltaker.id,
            endring = ForslagFraTiltaksarrangor.IkkeAktuell(EndringAarsak.FattJobb),
        )
        TestRepository.insertAll(deltaker, forslag)

        val endringsrequest = IkkeAktuellRequest(
            endretAv = navAnsattInTest.navIdent,
            endretAvEnhet = navEnhetInTest.enhetsnummer,
            aarsak = DeltakerEndring.Aarsak(DeltakerEndring.Aarsak.Type.FATT_JOBB, null),
            begrunnelse = "begrunnelse",
            forslagId = forslag.id,
        )

        // Act
        deltakerEndringService.upsertEndring(
            endringResultat = VellykketEndring(deltaker),
            endringRequest = endringsrequest,
            endretAvNavAnsatt = navAnsattInTest,
        )

        // Assert
        assertSoftly(deltakerEndringRepository.getForDeltaker(deltaker.id).first()) {
            endretAv shouldBe navAnsattInTest.id
            endretAvEnhet shouldBe navEnhetInTest.id

            assertSoftly(endring.shouldBeInstanceOf<DeltakerEndring.Endring.IkkeAktuell>()) {
                aarsak shouldBe endringsrequest.aarsak
                begrunnelse shouldBe endringsrequest.begrunnelse
            }
        }

        val forslagFraDb = forslagRepository.getOrThrow(forslag.id)
        assertSoftly(forslagFraDb.status.shouldBeInstanceOf<ForslagFraTiltaksarrangor.Status.Godkjent>()) {
            godkjentAv shouldBe ForslagFraTiltaksarrangor.NavAnsatt(
                id = navAnsattInTest.id,
                enhetId = navEnhetInTest.id,
            )
        }

        outboxService.assertProducedHendelse<HendelseType.IkkeAktuell>(deltaker.id)
        outboxService.assertProducedForslag<ForslagFraTiltaksarrangor.Status.Godkjent>(forslag.id)
    }

    @Test
    fun `upsertEndring - fjern oppstartsdato - upserter endring og returnerer deltaker`() {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.VENTER_PA_OPPSTART),
            startdato = LocalDate.now().plusDays(3),
            sluttdato = LocalDate.now().plusWeeks(4),
        )
        TestRepository.insert(deltaker)

        val endringsrequest = FjernOppstartsdatoRequest(
            endretAv = navAnsattInTest.navIdent,
            endretAvEnhet = navEnhetInTest.enhetsnummer,
            forslagId = null,
            begrunnelse = "begrunnelse",
        )

        // Act
        deltakerEndringService.upsertEndring(
            endringResultat = VellykketEndring(deltaker),
            endringRequest = endringsrequest,
            endretAvNavAnsatt = navAnsattInTest,
        )

        // Assert
        assertSoftly(deltakerEndringRepository.getForDeltaker(deltaker.id).first()) {
            endretAv shouldBe navAnsattInTest.id
            endretAvEnhet shouldBe navEnhetInTest.id

            assertSoftly(endring.shouldBeInstanceOf<DeltakerEndring.Endring.FjernOppstartsdato>()) {
                begrunnelse shouldBe endringsrequest.begrunnelse
            }
        }

        outboxService.assertProducedHendelse<HendelseType.FjernOppstartsdato>(deltaker.id)
    }

    @Test
    fun `upsertEndring - tilbakekalt prisinfo - lagrer status=tilbakekalt med prisinfo persistert`() {
        val deltaker = lagDeltaker()
        TestRepository.insert(deltaker)
        val prisinfo = PrisinformasjonDto.Anskaffelse(pris = 7500)
        val prisinformasjonId = PrisinfoRepoAdapter.lagreNyVentendePrisinfo(
            gjennomforingId = deltaker.gjennomforing.id,
            prisinformasjon = prisinfo,
            begrunnelse = "Begrunnelse",
        )
        val endringsrequest = TilbakekaltPrisendringRequest(
            endretAv = navAnsattInTest.navIdent,
            endretAvEnhet = navEnhetInTest.enhetsnummer,
        )

        val resultat = deltakerEndringService.upsertEndring(
            endringResultat = VellykketEndring(deltaker),
            endringRequest = endringsrequest,
            endretAvNavAnsatt = navAnsattInTest,
            prisinformasjonId = prisinformasjonId,
        )

        assertSoftly(resultat.endring.shouldBeInstanceOf<DeltakerEndring.Endring.EndrePrisinfo>()) {
            this.prisinfo shouldBe prisinfo.copy(begrunnelse = "Begrunnelse")
            this.status shouldBe DeltakerEndring.Endring.EndrePrisinfo.Status.TILBAKEKALT
            this.prisinformasjonId shouldBe prisinformasjonId
        }
    }

    @Test
    fun `upsertEndring - tilbakekalt prisinfo med ukjent id - kaster IllegalArgumentException`() {
        val deltaker = lagDeltaker()
        TestRepository.insert(deltaker)

        val exception = kotlin
            .runCatching {
                deltakerEndringService.upsertEndring(
                    endringResultat = VellykketEndring(deltaker),
                    endringRequest = TilbakekaltPrisendringRequest(
                        endretAv = navAnsattInTest.navIdent,
                        endretAvEnhet = navEnhetInTest.enhetsnummer,
                    ),
                    endretAvNavAnsatt = navAnsattInTest,
                    prisinformasjonId = UUID.randomUUID(),
                )
            }.exceptionOrNull()

        exception.shouldBeInstanceOf<IllegalArgumentException>().message shouldStartWith "Fant ingen matchende prisinformasjon"
    }

    @Nested
    inner class HentEndringFraRequestPrisinfoStatus {
        private val endretPrisinfoRequest = EndretPrisinfoRequest(
            endretAv = navAnsattInTest.navIdent,
            endretAvEnhet = navEnhetInTest.enhetsnummer,
            prisinfo = PrisinformasjonDto.Anskaffelse(pris = 5000),
            begrunnelse = "Begrunnelse",
        )

        private fun hentPrisinfoStatus(deltaker: Deltaker) = deltakerEndringService
            .opprettModellFraRequest(endretPrisinfoRequest, deltaker)
            .shouldBeInstanceOf<DeltakerEndring.Endring.EndrePrisinfo>()
            .status

        @Test
        fun `komet-deltaker uten vedtak - ENDRET_DIREKTE`() {
            val deltaker = lagDeltaker(kilde = Kilde.KOMET, vedtaksinformasjon = null)

            hentPrisinfoStatus(deltaker) shouldBe DeltakerEndring.Endring.EndrePrisinfo.Status.ENDRET_DIREKTE
        }

        @Test
        fun `komet-deltaker med vedtak som ikke er fattet - ENDRET_DIREKTE`() {
            val deltaker = lagDeltaker(
                kilde = Kilde.KOMET,
                vedtaksinformasjon = lagVedtak(fattet = null).tilVedtaksInformasjon(),
            )

            hentPrisinfoStatus(deltaker) shouldBe DeltakerEndring.Endring.EndrePrisinfo.Status.ENDRET_DIREKTE
        }

        @Test
        fun `komet-deltaker med fattet vedtak - SENDT_TIL_GODKJENNING`() {
            val deltaker = lagDeltaker(
                kilde = Kilde.KOMET,
                vedtaksinformasjon = lagVedtak(fattet = LocalDateTime.now()).tilVedtaksInformasjon(),
            )

            hentPrisinfoStatus(deltaker) shouldBe DeltakerEndring.Endring.EndrePrisinfo.Status.SENDT_TIL_GODKJENNING
        }

        @Test
        fun `arenadeltaker med fattet vedtak - SENDT_TIL_GODKJENNING`() {
            val deltaker = lagDeltaker(
                kilde = Kilde.ARENA,
                vedtaksinformasjon = lagVedtak(fattet = LocalDateTime.now()).tilVedtaksInformasjon(),
            )

            hentPrisinfoStatus(deltaker) shouldBe DeltakerEndring.Endring.EndrePrisinfo.Status.SENDT_TIL_GODKJENNING
        }

        @Test
        fun `arenadeltaker uten vedtak - SENDT_TIL_GODKJENNING`() {
            val deltaker = lagDeltaker(kilde = Kilde.ARENA, vedtaksinformasjon = null)

            hentPrisinfoStatus(deltaker) shouldBe DeltakerEndring.Endring.EndrePrisinfo.Status.SENDT_TIL_GODKJENNING
        }

        @Test
        fun `arenadeltaker med vedtak som ikke er fattet - SENDT_TIL_GODKJENNING`() {
            val deltaker = lagDeltaker(
                kilde = Kilde.ARENA,
                vedtaksinformasjon = lagVedtak(fattet = null).tilVedtaksInformasjon(),
            )

            hentPrisinfoStatus(deltaker) shouldBe DeltakerEndring.Endring.EndrePrisinfo.Status.SENDT_TIL_GODKJENNING
        }
    }

    @Test
    fun `behandleLagretEndring - ubehandlet gyldig endring - oppdaterer deltaker og upserter endring med behandlet`() {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
        )
        TestRepository.insert(deltaker)

        val deltakelsesprosent = 50F
        val dagerPerUke = 3F
        val id = UUID.randomUUID()

        val ubehandletEndring = upsertEndring(
            lagDeltakerEndring(
                id = id,
                deltakerId = deltaker.id,
                endretAv = navAnsattInTest.id,
                endretAvEnhet = navEnhetInTest.id,
                endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                    deltakelsesprosent = deltakelsesprosent,
                    dagerPerUke = dagerPerUke,
                    gyldigFra = LocalDate.now(),
                    begrunnelse = "begrunnelse",
                ),
                endret = LocalDateTime.now().minusDays(1),
            ),
        )

        // Act
        val resultat = deltakerEndringService
            .behandleLagretDeltakelsesmengde(
                deltakerEndring = ubehandletEndring,
                deltaker = deltaker,
            ).shouldBeSuccess()

        // Assert
        assertSoftly(resultat.deltaker) {
            deltakelsesprosent shouldBe deltakelsesprosent
            dagerPerUke shouldBe dagerPerUke
        }

        val ubehandlete = deltakerEndringRepository.getUbehandletDeltakelsesmengder()
        ubehandlete.size shouldBe 0
    }

    @Test
    fun `behandleLagretEndring - ubehandlet ugyldig endring - oppdaterer ikke deltaker og upserter endring med behandlet`() {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
        )
        val vedtak = lagVedtak(
            deltakerVedVedtak = deltaker,
            opprettetAv = navAnsattInTest,
            opprettetAvEnhet = navEnhetInTest,
            fattet = LocalDateTime.now().minusHours(1),
        )
        TestRepository.insertAll(deltaker, vedtak)

        val ugyldigEndring = upsertEndring(
            lagDeltakerEndring(
                deltakerId = deltaker.id,
                endretAv = navAnsattInTest.id,
                endretAvEnhet = navEnhetInTest.id,
                endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                    deltakelsesprosent = 90F,
                    dagerPerUke = null,
                    gyldigFra = LocalDate.now(),
                    begrunnelse = "begrunnelse",
                ),
                endret = LocalDateTime.now().minusSeconds(2),
            ),
        )

        val gyldigEndring = upsertEndring(
            lagDeltakerEndring(
                deltakerId = deltaker.id,
                endretAv = navAnsattInTest.id,
                endretAvEnhet = navEnhetInTest.id,
                endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                    deltakelsesprosent = 80F,
                    dagerPerUke = null,
                    gyldigFra = LocalDate.now(),
                    begrunnelse = "begrunnelse",
                ),
                endret = LocalDateTime.now().minusSeconds(1),
            ),
        )

        // Act
        deltakerEndringService
            .behandleLagretDeltakelsesmengde(
                deltakerEndring = ugyldigEndring,
                deltaker = deltaker,
            ).shouldBeFailure()

        // Assert
        val ubehandlete = deltakerEndringRepository.getUbehandletDeltakelsesmengder()

        ubehandlete.size shouldBe 1
        DeltakerTestUtils.sammenlignDeltakerEndring(ubehandlete.first(), gyldigEndring)
    }

    @Test
    fun `behandleLagretEndring - endringen er utført pga endret startdato - oppdaterer ikke deltaker og upserter endring med behandlet`() {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
        )
        val vedtak = lagVedtak(
            deltakerVedVedtak = deltaker,
            opprettetAv = navAnsattInTest,
            opprettetAvEnhet = navEnhetInTest,
            fattet = LocalDateTime.now().minusWeeks(2),
        )

        val startdato = LocalDate.now().plusWeeks(1)

        val startdatoEndring = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endretAv = navAnsattInTest.id,
            endretAvEnhet = navEnhetInTest.id,
            endring = DeltakerEndring.Endring.EndreStartdato(
                startdato = startdato,
                sluttdato = null,
                begrunnelse = null,
            ),
            endret = LocalDateTime.now().minusMinutes(2),
        )

        TestRepository.insertAll(deltaker, vedtak, startdatoEndring)

        val fremtidigDeltakelsesprosent = 90F
        val fremtidigDagerPerUke = null

        val fremtidigEndring = upsertEndring(
            lagDeltakerEndring(
                deltakerId = deltaker.id,
                endretAv = navAnsattInTest.id,
                endretAvEnhet = navEnhetInTest.id,
                endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                    deltakelsesprosent = fremtidigDeltakelsesprosent,
                    dagerPerUke = fremtidigDagerPerUke,
                    gyldigFra = startdato,
                    begrunnelse = "begrunnelse",
                ),
                endret = LocalDateTime.now().minusDays(2),
            ),
        )

        // Act
        val resultat = deltakerEndringService.behandleLagretDeltakelsesmengde(
            deltakerEndring = fremtidigEndring,
            deltaker = deltaker.copy(
                deltakelsesprosent = fremtidigDeltakelsesprosent,
                dagerPerUke = fremtidigDagerPerUke,
            ), // deltaker skal være oppdatert pga startdatoendringen...
        )

        // Assert
        resultat.shouldBeFailure()

        val ubehandlete = deltakerEndringRepository.getUbehandletDeltakelsesmengder()
        ubehandlete.size shouldBe 0

        assertSoftly(deltakerHistorikkService.getForDeltaker(deltaker.id).toDeltakelsesmengder()) {
            size shouldBe 1
            gjeldende shouldBe null
            neste shouldBe fremtidigEndring.toDeltakelsesmengde()
        }
    }

    private fun upsertEndring(endring: DeltakerEndring): DeltakerEndring {
        deltakerEndringRepository.upsert(
            deltakerEndring = endring,
            behandletTidspunkt = null,
        )
        return deltakerEndringRepository.get(endring.id).shouldBeSuccess()
    }
}
