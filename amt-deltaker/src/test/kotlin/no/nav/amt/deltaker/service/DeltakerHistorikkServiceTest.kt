package no.nav.amt.deltaker.service

import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.amt.deltaker.extensions.toVurderingFraArrangorData
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattRepository
import no.nav.amt.deltaker.navenhet.NavEnhetRepository
import no.nav.amt.deltaker.navtiltakskoordinator.EndringFraTiltakskoordinatorRepository
import no.nav.amt.deltaker.repository.ImportertFraArenaRepository
import no.nav.amt.deltaker.repository.VedtakRepository
import no.nav.amt.deltaker.tiltaksarrangor.endring.EndringFraArrangorRepository
import no.nav.amt.deltaker.tiltaksarrangor.forslag.ForslagRepository
import no.nav.amt.deltaker.tiltaksarrangor.vurdering.VurderingRepository
import no.nav.amt.deltaker.utils.data.TestData
import no.nav.amt.deltaker.utils.data.TestRepository
import no.nav.amt.deltaker.veileder.InnsokRepository
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringRepository
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.ImportertFraArena
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringType
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringValg
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Anskaffelse
import no.nav.amt.lib.models.deltaker.extensions.getInnsoktDato
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.SertifiseringValg
import no.nav.amt.lib.testing.DatabaseTestExtension
import no.nav.amt.lib.testing.shouldBeCloseTo
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import no.nav.amt.lib.testing.utils.TestData as LibTestData

class DeltakerHistorikkServiceTest {
    private val navEnhetRepository = NavEnhetRepository()
    private val navAnsattRepository = NavAnsattRepository()
    private val deltakerEndringRepository = DeltakerEndringRepository()
    private val forslagRepository = ForslagRepository()
    private val endringFraArrangorRepository = EndringFraArrangorRepository()
    private val vurderingRepository = VurderingRepository()

    private val deltakerHistorikkService = DeltakerHistorikkService(
        deltakerEndringRepository,
        VedtakRepository(),
        forslagRepository,
        endringFraArrangorRepository,
        ImportertFraArenaRepository(),
        InnsokRepository(),
        EndringFraTiltakskoordinatorRepository(),
        vurderingRepository,
    )

    companion object {
        @RegisterExtension
        val dbExtension = DatabaseTestExtension()
    }

    @Nested
    inner class Enkeltplass {
        @Test
        fun `getForDeltaker - enkeltplass vedtak - returnerer vedtak med opplæringkategorisering`() {
            // Arrange
            val navEnhet = LibTestData.lagNavEnhet()
            navEnhetRepository.upsert(navEnhet)

            val navAnsatt = LibTestData.lagNavAnsatt()
            TestRepository.insert(navAnsatt)
            navAnsattRepository.upsert(navAnsatt)

            val kategorisering = OpplaringKategoriseringValg(
                valgteKategoriseringer = setOf(
                    OpplaringKategoriseringValg.ValgteFelt(
                        representerer = OpplaringKategoriseringType.BRANSJE_ID,
                        valg = mapOf(UUID.randomUUID() to "Bransje 1"),
                    ),
                ),
                valgteSertifiseringer = setOf(
                    SertifiseringValg(
                        id = 32143L,
                        navn = "Sertifisering 1",
                    ),
                ),
            )

            val deltaker = TestData
                .lagDeltaker(
                    gjennomforing = TestData.lagDeltakerliste(
                        opplaringKategorisering = kategorisering,
                    ),
                )

            val vedtak = TestData.lagVedtak(
                deltakerVedVedtak = deltaker,
                fattet = LocalDateTime.now().minusMonths(1),
                opprettetAv = navAnsatt,
                opprettetAvEnhet = navEnhet,
                sistEndret = LocalDateTime.now().minusMonths(1),
            )

            TestRepository.insert(deltaker)
            TestRepository.insert(vedtak)

            // Act
            val historikk = deltakerHistorikkService.getForDeltaker(deltaker.id)
            val vedtakResult = historikk.first()

            // Assert
            historikk.size shouldBe 1
            vedtakResult.shouldBeInstanceOf<DeltakerHistorikk.Vedtak>()
            vedtakResult.vedtak.deltakerVedVedtak.opplaringKategorisering shouldNotBe null
            DeltakerTestUtils.sammenlignHistorikk(vedtakResult, DeltakerHistorikk.Vedtak(vedtak))
        }

        @Test
        fun `inkluderer alle godkjente prisinfoendringer i kjernehistorikken`() {
            // Arrange
            val vedtakFattet = LocalDateTime.now()
            val deltaker = lagDeltakerMedGodkjentPrisinfo(
                vedtakFattet = vedtakFattet,
                godkjenninger = listOf(
                    GodkjentPrisinfo(pris = 34, endret = vedtakFattet.minusMinutes(1)),
                    GodkjentPrisinfo(pris = 90, endret = vedtakFattet, erHovedvedtak = true),
                    GodkjentPrisinfo(pris = 120, endret = vedtakFattet.plusMinutes(1)),
                ),
            )
            val vedtak = VedtakRepository().getForDeltaker(deltaker.id).shouldNotBeNull()

            // Act
            val kjernehistorikk = deltakerHistorikkService
                .getForDeltaker(deltaker.id, inkluderFullHistorikk = false)
                .filterGodkjentePrisinfoEndringer()
            val fullHistorikk = deltakerHistorikkService
                .getForDeltaker(deltaker.id)
                .filterGodkjentePrisinfoEndringer()

            // Assert
            kjernehistorikk.map { it.prisinformasjon } shouldBe listOf(
                Anskaffelse(pris = 120, begrunnelse = "Pris 120"),
                Anskaffelse(pris = 90, begrunnelse = "Pris 90"),
                Anskaffelse(pris = 34, begrunnelse = "Pris 34"),
            )
            kjernehistorikk.map { it.erHovedvedtak } shouldBe listOf(false, true, false)
            kjernehistorikk.map { it.vedtak } shouldBe listOf(null, vedtak, null)
            fullHistorikk shouldBe kjernehistorikk
        }

        @Test
        fun `inkluderer godkjent prisinfo uten hovedvedtak`() {
            // Arrange
            val deltaker = lagDeltakerMedGodkjentPrisinfo(
                vedtakFattet = null,
                godkjenninger = listOf(
                    GodkjentPrisinfo(pris = 34, endret = LocalDateTime.now().minusMinutes(2)),
                    GodkjentPrisinfo(pris = 90, endret = LocalDateTime.now().minusMinutes(1)),
                ),
                opprettVedtak = false,
            )

            // Act
            val godkjentPrisinfo = deltakerHistorikkService
                .getForDeltaker(deltaker.id)
                .filterGodkjentePrisinfoEndringer()

            // Assert
            godkjentPrisinfo.size shouldBe 2
            godkjentPrisinfo.all { !it.erHovedvedtak } shouldBe true
            godkjentPrisinfo.all { it.vedtak == null } shouldBe true
        }

        @Test
        fun `bevarer vedtakssnapshotet etter senere deltakerendringer`() {
            val vedtakFattet = LocalDateTime.now().minusDays(2)
            val deltaker = lagDeltakerMedGodkjentPrisinfo(
                vedtakFattet = vedtakFattet,
                godkjenninger = listOf(
                    GodkjentPrisinfo(pris = 34, endret = vedtakFattet.minusSeconds(1), erHovedvedtak = true),
                    GodkjentPrisinfo(pris = 90, endret = vedtakFattet.plusDays(1)),
                ),
            )
            val lagretVedtak = VedtakRepository().getForDeltaker(deltaker.id).shouldNotBeNull()
            val endretDeltaker = deltaker.copy(
                startdato = LocalDate.parse("2027-01-15"),
                sluttdato = LocalDate.parse("2027-12-15"),
                dagerPerUke = 2f,
                deltakelsesprosent = 40f,
                bakgrunnsinformasjon = "Oppdatert etter vedtak",
                deltakelsesinnhold = deltaker.deltakelsesinnhold?.copy(ledetekst = "Oppdatert innhold etter vedtak"),
                gjennomforing = deltaker.gjennomforing.copy(
                    opplaringKategorisering = OpplaringKategoriseringValg(
                        valgteKategoriseringer = setOf(
                            OpplaringKategoriseringValg.ValgteFelt(
                                representerer = OpplaringKategoriseringType.BRANSJE_ID,
                                valg = mapOf(UUID.randomUUID() to "Oppdatert bransje etter vedtak"),
                            ),
                        ),
                        valgteSertifiseringer = emptySet(),
                    ),
                ),
            )
            TestRepository.insert(endretDeltaker)

            val godkjentPrisinfo = deltakerHistorikkService
                .getForDeltaker(endretDeltaker)
                .filterGodkjentePrisinfoEndringer()
            val hovedvedtakGodkjenning = godkjentPrisinfo.single { it.erHovedvedtak }
            val historiskVedtak = hovedvedtakGodkjenning.vedtak.shouldNotBeNull()

            historiskVedtak shouldBe lagretVedtak
            historiskVedtak.deltakerVedVedtak.bakgrunnsinformasjon shouldNotBe "Oppdatert etter vedtak"
            historiskVedtak.deltakerVedVedtak.opplaringKategorisering shouldNotBe
                endretDeltaker.gjennomforing.opplaringKategorisering
            hovedvedtakGodkjenning.prisinformasjon shouldBe Anskaffelse(pris = 34, begrunnelse = "Pris 34")
            godkjentPrisinfo.single { !it.erHovedvedtak }.vedtak shouldBe null
        }

        private fun lagDeltakerMedGodkjentPrisinfo(
            vedtakFattet: LocalDateTime?,
            godkjenninger: List<GodkjentPrisinfo>,
            opprettVedtak: Boolean = true,
        ): Deltaker {
            val navEnhet = LibTestData.lagNavEnhet()
            navEnhetRepository.upsert(navEnhet)

            val navAnsatt = LibTestData.lagNavAnsatt(navEnhetId = navEnhet.id)
            TestRepository.insert(navAnsatt)
            navAnsattRepository.upsert(navAnsatt)

            val gjennomforing = TestData.lagDeltakerliste(
                gjennomforingstype = GjennomforingType.Enkeltplass,
            )
            val deltaker = TestData
                .lagDeltaker(
                    gjennomforing = gjennomforing,
                )
            TestRepository.insert(deltaker)

            val vedtak = if (opprettVedtak) {
                TestData
                    .lagVedtak(
                        deltakerId = deltaker.id,
                        deltakerVedVedtak = deltaker,
                        fattet = vedtakFattet,
                        opprettetAv = navAnsatt,
                        opprettetAvEnhet = navEnhet,
                        sistEndret = vedtakFattet ?: LocalDateTime.now(),
                    ).also(TestRepository::insert)
            } else {
                null
            }

            godkjenninger.forEach { godkjenning ->
                val prisinfoId = UUID.randomUUID()
                val endring = if (godkjenning.erHovedvedtak) {
                    DeltakerEndring.Endring.GodkjennPrisinfoHovedvedtak(
                        prisinformasjonId = prisinfoId,
                        prisinformasjon = Anskaffelse(
                            pris = godkjenning.pris,
                            begrunnelse = "Pris ${godkjenning.pris}",
                        ),
                        vedtak = checkNotNull(vedtak),
                    )
                } else {
                    DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak(
                        prisinformasjonId = prisinfoId,
                        prisinformasjon = Anskaffelse(
                            pris = godkjenning.pris,
                            begrunnelse = "Pris ${godkjenning.pris}",
                        ),
                    )
                }
                deltakerEndringRepository.upsert(
                    TestData.lagDeltakerEndring(
                        deltakerId = deltaker.id,
                        endretAv = navAnsatt.id,
                        endretAvEnhet = navEnhet.id,
                        endret = godkjenning.endret,
                        endring = endring,
                    ),
                )
            }

            return deltaker
        }
    }

    @Test
    fun `getForDeltaker - ett vedtak flere endringer og forslag - returner liste riktig sortert`() {
        // Arrange
        val navEnhet = LibTestData.lagNavEnhet()
        navEnhetRepository.upsert(navEnhet)

        val navAnsatt = LibTestData.lagNavAnsatt()
        TestRepository.insert(navAnsatt)
        navAnsattRepository.upsert(navAnsatt)

        val deltaker = TestData
            .lagDeltaker()
        val vedtak = TestData.lagVedtak(
            deltakerId = deltaker.id,
            fattet = LocalDateTime.now().minusMonths(1),
            opprettetAv = navAnsatt,
            opprettetAvEnhet = navEnhet,
            sistEndret = LocalDateTime.now().minusMonths(1),
        )
        val gammelEndring = TestData.lagDeltakerEndring(
            deltakerId = deltaker.id,
            endretAv = navAnsatt.id,
            endretAvEnhet = navEnhet.id,
            endret = LocalDateTime.now().minusDays(20),
        )
        val endringFraArrangor = TestData.lagEndringFraArrangor(
            deltakerId = deltaker.id,
            opprettet = LocalDateTime.now().minusDays(18),
        )
        val forslag = TestData.lagForslag(
            deltakerId = deltaker.id,
            status = ForslagFraTiltaksarrangor.Status.Tilbakekalt(
                tilbakekaltAvArrangorAnsattId = UUID.randomUUID(),
                tilbakekalt = LocalDateTime.now().minusDays(15),
            ),
        )
        val forslagVenter = TestData
            .lagForslag(deltakerId = deltaker.id)
        val nyEndring = TestData.lagDeltakerEndring(
            deltakerId = deltaker.id,
            endretAv = navAnsatt.id,
            endretAvEnhet = navEnhet.id,
            endret = LocalDateTime.now().minusDays(13),
        )
        val nyVurdering = TestData.lagVurdering(
            deltakerId = deltaker.id,
            gyldigFra = LocalDateTime.now().minusDays(10),
        )

        TestRepository.insert(deltaker)
        TestRepository.insert(vedtak)
        deltakerEndringRepository.upsert(gammelEndring)
        endringFraArrangorRepository.insert(endringFraArrangor)
        deltakerEndringRepository.upsert(nyEndring)
        forslagRepository.upsert(forslag)
        forslagRepository.upsert(forslagVenter)
        vurderingRepository.upsert(nyVurdering)

        // Act
        val historikk = deltakerHistorikkService.getForDeltaker(deltaker.id)

        // Assert
        historikk.size shouldBe 6
        DeltakerTestUtils.sammenlignHistorikk(
            historikk[0],
            DeltakerHistorikk.VurderingFraArrangor(nyVurdering.toVurderingFraArrangorData()),
        )
        DeltakerTestUtils.sammenlignHistorikk(historikk[1], DeltakerHistorikk.Endring(nyEndring))
        DeltakerTestUtils.sammenlignHistorikk(historikk[2], DeltakerHistorikk.Forslag(forslag))
        DeltakerTestUtils.sammenlignHistorikk(historikk[3], DeltakerHistorikk.EndringFraArrangor(endringFraArrangor))
        DeltakerTestUtils.sammenlignHistorikk(historikk[4], DeltakerHistorikk.Endring(gammelEndring))
        DeltakerTestUtils.sammenlignHistorikk(historikk[5], DeltakerHistorikk.Vedtak(vedtak))
    }

    @Test
    fun `getForDeltaker - ingen endringer - returner tom liste`() {
        // Arrange
        val deltaker = TestData
            .lagDeltaker()
        TestRepository.insert(deltaker)

        // Act & Assert
        deltakerHistorikkService.getForDeltaker(deltaker.id) shouldBe emptyList()
    }

    @Test
    fun `getForDeltaker med inkluderFullHistorikk false inkluderer InnsokPaaFellesOppstart`() {
        // Arrange
        val deltaker = TestData
            .lagDeltaker()
        val navAnsatt = LibTestData.lagNavAnsatt()
        val navEnhet = LibTestData.lagNavEnhet()
        TestRepository.insert(deltaker)
        TestRepository.insert(navAnsatt)
        navEnhetRepository.upsert(navEnhet)

        val innsok = TestData.lagInnsok(
            deltakerId = deltaker.id,
            innsoktAv = navAnsatt.id,
            innsoktAvEnhet = navEnhet.id,
        )
        InnsokRepository().insert(innsok)

        // Act
        val historikk = deltakerHistorikkService.getForDeltaker(deltaker.id, inkluderFullHistorikk = false)

        // Assert
        historikk.filterIsInstance<DeltakerHistorikk.InnsokPaaFellesOppstart>().size shouldBe 1
    }

    @Test
    fun `getForDeltaker med inkluderFullHistorikk false inkluderer EndringFraArrangor`() {
        // Arrange
        // EndringFraArrangor er en del av kjernehistorikken fordi `LeggTilOppstartsdato` brukes
        // av `toDeltakelsesmengder.avgrensPeriodeTilStartdato` for å justere første gyldigFra.
        val deltaker = TestData
            .lagDeltaker()
        TestRepository.insert(deltaker)

        val endringFraArrangor = TestData.lagEndringFraArrangor(
            deltakerId = deltaker.id,
        )
        endringFraArrangorRepository.insert(endringFraArrangor)

        // Act
        val historikk = deltakerHistorikkService.getForDeltaker(deltaker.id, inkluderFullHistorikk = false)

        // Assert
        historikk.filterIsInstance<DeltakerHistorikk.EndringFraArrangor>().size shouldBe 1
    }

    @Test
    fun `getInnsoktDato via kjernehistorikk - ingen data - returnerer null`() {
        // Arrange
        val deltaker = TestData
            .lagDeltaker()
        TestRepository.insert(deltaker)

        // Act
        val historikk = deltakerHistorikkService.getForDeltaker(deltaker.id, inkluderFullHistorikk = false)

        // Assert
        historikk.getInnsoktDato() shouldBe null
    }

    @Test
    fun `getInnsoktDato via kjernehistorikk - importert fra arena - returnerer innsoktDato`() {
        // Arrange
        val innsoktDato = LocalDate.now().minusMonths(2)
        val deltaker = TestData
            .lagDeltaker()
        TestRepository.insert(deltaker)

        val importertFraArena = ImportertFraArena(
            deltakerId = deltaker.id,
            importertDato = LocalDateTime.now(),
            deltakerVedImport = deltaker.toDeltakerVedImport(innsoktDato = innsoktDato),
        )
        ImportertFraArenaRepository().upsert(importertFraArena)

        // Act
        val historikk = deltakerHistorikkService.getForDeltaker(deltaker.id, inkluderFullHistorikk = false)

        // Assert
        historikk.getInnsoktDato() shouldBe innsoktDato.atStartOfDay()
    }

    @Test
    fun `getInnsoktDato via kjernehistorikk - innsøk på felles oppstart - returnerer innsoktDato`() {
        // Arrange
        val innsoktDato = LocalDateTime.now().minusMonths(1)
        val deltaker = TestData
            .lagDeltaker()
        val navAnsatt = LibTestData.lagNavAnsatt()
        val navEnhet = LibTestData.lagNavEnhet()
        TestRepository.insert(deltaker)
        TestRepository.insert(navAnsatt)
        navEnhetRepository.upsert(navEnhet)

        val innsok = TestData.lagInnsok(
            deltakerId = deltaker.id,
            innsokt = innsoktDato,
            innsoktAv = navAnsatt.id,
            innsoktAvEnhet = navEnhet.id,
        )
        InnsokRepository().insert(innsok)

        // Act
        val historikk = deltakerHistorikkService.getForDeltaker(deltaker.id, inkluderFullHistorikk = false)

        // Assert
        historikk.getInnsoktDato() shouldBeCloseTo innsoktDato
    }

    @Test
    fun `getInnsoktDato via kjernehistorikk - vedtak uten arena eller innsøk - returnerer vedtak opprettet dato`() {
        // Arrange
        val navEnhet = LibTestData.lagNavEnhet()
        navEnhetRepository.upsert(navEnhet)
        val navAnsatt = LibTestData.lagNavAnsatt()
        TestRepository.insert(navAnsatt)

        val deltaker = TestData
            .lagDeltaker()
        val vedtakOpprettet = LocalDateTime.now().minusWeeks(3)
        val vedtak = TestData.lagVedtak(
            deltakerId = deltaker.id,
            opprettet = vedtakOpprettet,
            opprettetAv = navAnsatt,
            opprettetAvEnhet = navEnhet,
        )
        TestRepository.insert(deltaker)
        TestRepository.insert(vedtak)

        // Act
        val historikk = deltakerHistorikkService.getForDeltaker(deltaker.id, inkluderFullHistorikk = false)

        // Assert
        historikk.getInnsoktDato() shouldBeCloseTo vedtakOpprettet
    }

    @Test
    fun `getInnsoktDato via kjernehistorikk - importert fra arena prioriteres over innsøk og vedtak`() {
        // Arrange
        val innsoktDato = LocalDate.now().minusMonths(3)
        val navEnhet = LibTestData.lagNavEnhet()
        navEnhetRepository.upsert(navEnhet)
        val navAnsatt = LibTestData.lagNavAnsatt()
        TestRepository.insert(navAnsatt)

        val deltaker = TestData
            .lagDeltaker()
        TestRepository.insert(deltaker)

        val importertFraArena = ImportertFraArena(
            deltakerId = deltaker.id,
            importertDato = LocalDateTime.now(),
            deltakerVedImport = deltaker.toDeltakerVedImport(innsoktDato = innsoktDato),
        )
        ImportertFraArenaRepository().upsert(importertFraArena)

        val innsok = TestData.lagInnsok(
            deltakerId = deltaker.id,
            innsokt = LocalDateTime.now().minusMonths(1),
            innsoktAv = navAnsatt.id,
            innsoktAvEnhet = navEnhet.id,
        )
        InnsokRepository().insert(innsok)

        val vedtak = TestData.lagVedtak(
            deltakerId = deltaker.id,
            opprettet = LocalDateTime.now().minusWeeks(1),
            opprettetAv = navAnsatt,
            opprettetAvEnhet = navEnhet,
        )
        TestRepository.insert(vedtak)

        // Act
        val historikk = deltakerHistorikkService.getForDeltaker(deltaker.id, inkluderFullHistorikk = false)

        // Assert
        historikk.getInnsoktDato() shouldBe innsoktDato.atStartOfDay()
    }
}

private data class GodkjentPrisinfo(
    val pris: Int,
    val endret: LocalDateTime,
    val erHovedvedtak: Boolean = false,
)

private fun List<DeltakerHistorikk>.filterGodkjentePrisinfoEndringer(): List<DeltakerHistorikk.Endring> =
    filterIsInstance<DeltakerHistorikk.Endring>().filter {
        it.endring.endring is DeltakerEndring.Endring.GodkjennPrisinfoHovedvedtak ||
            it.endring.endring is DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak
    }

private val DeltakerHistorikk.Endring.prisinformasjon
    get() = when (val godkjenning = endring.endring) {
        is DeltakerEndring.Endring.GodkjennPrisinfoHovedvedtak -> godkjenning.prisinformasjon
        is DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak -> godkjenning.prisinformasjon
        else -> error("Endringen er ikke en godkjent prisinfo-endring")
    }

private val DeltakerHistorikk.Endring.erHovedvedtak: Boolean
    get() = endring.endring is DeltakerEndring.Endring.GodkjennPrisinfoHovedvedtak

private val DeltakerHistorikk.Endring.vedtak
    get() = when (val godkjenning = endring.endring) {
        is DeltakerEndring.Endring.GodkjennPrisinfoHovedvedtak -> godkjenning.vedtak
        is DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak -> null
        else -> error("Endringen er ikke en godkjent prisinfo-endring")
    }
