package no.nav.amt.aktivitetskort.service

import io.getunleash.DefaultUnleash
import io.kotest.assertions.assertSoftly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import no.nav.amt.aktivitetskort.client.AktivitetArenaAclClient
import no.nav.amt.aktivitetskort.client.AmtArenaAclClient
import no.nav.amt.aktivitetskort.client.AmtDeltakerClient
import no.nav.amt.aktivitetskort.client.VeilarboppfolgingClient
import no.nav.amt.aktivitetskort.database.TestData
import no.nav.amt.aktivitetskort.domain.AktivitetStatus
import no.nav.amt.aktivitetskort.domain.Aktivitetskort
import no.nav.amt.aktivitetskort.domain.Deltaker
import no.nav.amt.aktivitetskort.domain.DeltakerDbo
import no.nav.amt.aktivitetskort.domain.DeltakerStatusModel
import no.nav.amt.aktivitetskort.domain.Detalj
import no.nav.amt.aktivitetskort.domain.Melding
import no.nav.amt.aktivitetskort.domain.Oppfolgingsperiode
import no.nav.amt.aktivitetskort.domain.Tiltak
import no.nav.amt.aktivitetskort.exceptions.FeilOppfolgingsperiodeException
import no.nav.amt.aktivitetskort.exceptions.HistoriskArenaDeltakerException
import no.nav.amt.aktivitetskort.kafka.producer.AktivitetskortProducer
import no.nav.amt.aktivitetskort.mock.mockCluster
import no.nav.amt.aktivitetskort.repositories.ArrangorRepository
import no.nav.amt.aktivitetskort.repositories.DeltakerRepository
import no.nav.amt.aktivitetskort.repositories.DeltakerlisteRepository
import no.nav.amt.aktivitetskort.repositories.MeldingRepository
import no.nav.amt.aktivitetskort.repositories.OppfolgingsperiodeRepository
import no.nav.amt.aktivitetskort.utils.shouldBeCloseTo
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.utils.unleash.CommonUnleashToggle
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import java.util.function.Consumer

@TestPropertySource(properties = ["NAIS_CLUSTER_NAME=dev-gcp"])
class AktivitetskortServiceTest {
    private val meldingRepository = mockk<MeldingRepository>(relaxUnitFun = true)
    private val arrangorRepository = mockk<ArrangorRepository>()
    private val deltakerlisteRepository = mockk<DeltakerlisteRepository>()
    private val deltakerRepository = mockk<DeltakerRepository>()
    private val aktivitetArenaAclClient = mockk<AktivitetArenaAclClient>()
    private val amtArenaAclClient = mockk<AmtArenaAclClient>()
    private val amtDeltakerClient = mockk<AmtDeltakerClient>()
    private val unleash = mockk<DefaultUnleash>()
    private val veilarboppfolgingClient = mockk<VeilarboppfolgingClient>()
    private val oppfolgingsperiodeRepository = mockk<OppfolgingsperiodeRepository>()
    private val aktivitetskortProducer = mockk<AktivitetskortProducer>(relaxed = true)
    private val transactionTemplate = mockk<TransactionTemplate>()

    private val aktivitetskortService = AktivitetskortService(
        meldingRepository = meldingRepository,
        arrangorRepository = arrangorRepository,
        aktivitetArenaAclClient = aktivitetArenaAclClient,
        amtArenaAclClient = amtArenaAclClient,
        unleashToggle = CommonUnleashToggle(unleash),
        veilarboppfolgingClient = veilarboppfolgingClient,
        oppfolgingsperiodeRepository = oppfolgingsperiodeRepository,
        deltakerRepository = deltakerRepository,
        aktivitetskortProducer = aktivitetskortProducer,
        transactionTemplate = transactionTemplate,
        amtDeltakerClient = amtDeltakerClient,
        veilederUrlBasePath = TestData.VEILEDER_URL_BASEPATH,
        deltakerUrlBasePath = TestData.DELTAKER_URL_BASEPATH,
    )
    private val nyPeriode = Oppfolgingsperiode(
        UUID.randomUUID(),
        LocalDateTime.now().minusDays(5),
        null,
    )

    @BeforeEach
    fun setup() {
        every { oppfolgingsperiodeRepository.upsert(any()) } returns TestData.oppfolgingsperiode()
        every { transactionTemplate.executeWithoutResult(any<Consumer<TransactionStatus>>()) } answers {
            firstArg<Consumer<TransactionStatus>>().accept(SimpleTransactionStatus())
        }
    }

    private fun TestData.MockContext.deltakerModel(deltaker: DeltakerDbo = this.deltaker): Deltaker = Deltaker.fromDeltakerResponse(
        TestData.lagDeltakerResponse(
            deltaker = deltaker,
            deltakerliste = this.deltakerliste,
            arrangor = this.arrangor,
        ),
    )

    private fun TestData.MockContext.stubDeltakerFraAmtDeltaker(deltaker: DeltakerDbo = this.deltaker): Deltaker =
        deltakerModel(deltaker).also {
            every { amtDeltakerClient.getDeltaker(deltaker.id) } returns TestData.lagDeltakerResponse(
                deltaker = deltaker,
                deltakerliste = this.deltakerliste,
                arrangor = this.arrangor,
            )
        }

    @Nested
    inner class OppdaterAktivitetskortForSlettetDeltaker {
        @Test
        fun `beholder datoer og avtalt med Nav fra eksisterende aktivitetskort`() {
            // Arrange
            val deltaker = TestData.lagDeltaker(
                status = DeltakerStatusModel(DeltakerStatus.Type.UTKAST_TIL_PAMELDING, null),
                oppstartsdato = LocalDate.now().plusDays(10),
                sluttdato = LocalDate.now().plusDays(20),
            )
            val aktivitetskort = TestData.aktivitetskort(
                personIdent = "tidligere-personident",
                startDato = LocalDate.now().minusDays(10),
                sluttDato = LocalDate.now().minusDays(1),
                avtaltMedNav = false,
                detaljer = listOf(Detalj(Aktivitetskort.STATUS_FOR_DELTAKELSE, "Utkast til påmelding")),
            )
            val melding = TestData.melding(
                deltakerId = deltaker.id,
                aktivitetskort = aktivitetskort,
            )
            val lagretMelding = slot<Melding>()
            every { meldingRepository.upsert(capture(lagretMelding)) } returns Unit
            every { deltakerRepository.delete(deltaker.id) } returns Unit

            // Act
            aktivitetskortService.oppdaterAktivitetskortForSlettetDeltaker(deltaker, melding)

            // Assert
            lagretMelding.captured.aktivitetskort.startDato shouldBe aktivitetskort.startDato
            lagretMelding.captured.aktivitetskort.sluttDato shouldBe aktivitetskort.sluttDato
            lagretMelding.captured.aktivitetskort.avtaltMedNav shouldBe aktivitetskort.avtaltMedNav
            lagretMelding.captured.aktivitetskort.aktivitetStatus shouldBe AktivitetStatus.AVBRUTT
        }
    }

    @Nested
    inner class ErAktivitetskortUtdatert {
        @Test
        fun `uendret kort er ikke utdatert selv om endretTidspunkt er forskjellig`() {
            // Arrange
            val ctx = TestData.MockContext()
            val melding = ctx.melding.copy(
                aktivitetskort = ctx.aktivitetskort.copy(endretTidspunkt = LocalDateTime.now().minusDays(1)),
            )

            // Act
            val erUtdatert = aktivitetskortService.erAktivitetskortUtdatert(ctx.deltakerModel(), melding)

            // Assert
            erUtdatert shouldBe false
            verify(exactly = 0) { amtArenaAclClient.getArenaIdForAmtId(any()) }
            verify(exactly = 0) { aktivitetArenaAclClient.getAktivitetIdForArenaId(any()) }
            verify(exactly = 0) { veilarboppfolgingClient.hentOppfolgingperiode(any()) }
        }

        @Test
        fun `endret deltakerstatus oppdages selv om aktivitetsstatus er den samme`() {
            // Arrange
            val ctx = TestData.MockContext(
                deltaker = TestData.lagDeltaker(
                    status = DeltakerStatusModel(DeltakerStatus.Type.AVBRUTT, null),
                ),
            )
            val deltaker = ctx.deltakerModel().copy(
                status = DeltakerStatusModel(DeltakerStatus.Type.IKKE_AKTUELL, null),
            )

            // Act
            val erUtdatert = aktivitetskortService.erAktivitetskortUtdatert(deltaker, ctx.melding)

            // Assert
            erUtdatert shouldBe true
        }

        @Test
        fun `endret sluttdato gjør kortet utdatert selv om deltakerstatus og aktivitetsstatus er uendret`() {
            // Arrange
            val ctx = TestData.MockContext()
            val deltaker = ctx.deltakerModel().copy(sluttdato = LocalDate.now().plusMonths(2))

            // Act
            val erUtdatert = aktivitetskortService.erAktivitetskortUtdatert(deltaker, ctx.melding)

            // Assert
            erUtdatert shouldBe true
        }
    }

    @Nested
    inner class ForberedMelding {
        @Test
        fun `avviser nytt historisk Arena-kort selv om en annen melding finnes for deltakeren`() {
            // Arrange
            val avsluttet = nyPeriode.startDato.minusDays(10)
            val ctx = TestData.MockContext(
                deltaker = TestData.lagDeltaker(
                    kilde = Kilde.ARENA,
                    status = DeltakerStatusModel(DeltakerStatus.Type.HAR_SLUTTET, null, avsluttet),
                    oppstartsdato = avsluttet.toLocalDate().minusMonths(3),
                    sluttdato = avsluttet.toLocalDate(),
                ),
                oppfolgingsperiodeId = UUID.randomUUID(),
            )
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns listOf(ctx.melding)
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            val forberedt = aktivitetskortService.forberedMelding(ctx.deltakerModel(), UUID.randomUUID())

            // Assert
            val avvist = forberedt.shouldBeInstanceOf<AktivitetskortService.ForberedtMelding.Avvist>()
            avvist.feil.shouldBeInstanceOf<FeilOppfolgingsperiodeException>()
            verify(exactly = 0) { amtArenaAclClient.getArenaIdForAmtId(any()) }
            verify(exactly = 0) { aktivitetArenaAclClient.getAktivitetIdForArenaId(any()) }
            verify(exactly = 0) { meldingRepository.upsert(any()) }
            verify(exactly = 0) { aktivitetskortProducer.send(any()) }
        }

        @Test
        fun `forbereder kort uten a lagre eller publisere`() {
            val ctx = TestData.MockContext()
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { veilarboppfolgingClient.hentOppfolgingperiode(any()) } returns nyPeriode

            val forberedt = aktivitetskortService.forberedMelding(ctx.deltakerModel(), ctx.aktivitetskortId)

            (forberedt is AktivitetskortService.ForberedtMelding.Klar) shouldBe true
            verify(exactly = 0) { oppfolgingsperiodeRepository.upsert(any()) }
            verify(exactly = 0) { meldingRepository.upsert(any()) }
            verify(exactly = 0) { aktivitetskortProducer.send(any()) }
            verify(exactly = 0) { transactionTemplate.executeWithoutResult(any()) }
            verify(exactly = 0) { amtArenaAclClient.getArenaIdForAmtId(any()) }
        }

        @Test
        fun `avvist oppfolgingsperiode lagres forst nar det forberedte resultatet lagres`() {
            val ctx = TestData.MockContext(
                deltaker = TestData.lagDeltaker(
                    status = DeltakerStatusModel(DeltakerStatus.Type.FULLFORT, null, nyPeriode.startDato.minusDays(1)),
                ),
            )
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { veilarboppfolgingClient.hentOppfolgingperiode(any()) } returns nyPeriode

            val forberedt = aktivitetskortService.forberedMelding(ctx.deltakerModel())

            verify(exactly = 0) { oppfolgingsperiodeRepository.upsert(any()) }
            aktivitetskortService.lagreAktivitetskort(forberedt) shouldBe null
            verify(exactly = 1) { oppfolgingsperiodeRepository.upsert(nyPeriode) }
            verify(exactly = 0) { meldingRepository.upsert(any()) }
            verify(exactly = 0) { aktivitetskortProducer.send(any()) }
            verify(exactly = 0) { amtArenaAclClient.getArenaIdForAmtId(any()) }
        }

        @Test
        fun `direkte opprettMelding lagrer avvist periode og kaster fortsatt domenefeilen`() {
            val ctx = TestData.MockContext(
                deltaker = TestData.lagDeltaker(
                    status = DeltakerStatusModel(DeltakerStatus.Type.FULLFORT, null, nyPeriode.startDato.minusDays(1)),
                ),
            )
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { veilarboppfolgingClient.hentOppfolgingperiode(any()) } returns nyPeriode

            assertThrows<FeilOppfolgingsperiodeException> {
                aktivitetskortService.opprettMelding(ctx.deltakerModel())
            }

            verify(exactly = 1) { oppfolgingsperiodeRepository.upsert(nyPeriode) }
            verify(exactly = 0) { meldingRepository.upsert(any()) }
            verify(exactly = 0) { aktivitetskortProducer.send(any()) }
        }
    }

    @Nested
    inner class LagAktivitetskort {
        @ParameterizedTest
        @CsvSource(
            "HAR_SLUTTET,false",
            "HAR_SLUTTET,true",
            "FULLFORT,false",
            "FULLFORT,true",
            "AVBRUTT,false",
            "AVBRUTT,true",
            "IKKE_AKTUELL,false",
            "IKKE_AKTUELL,true",
            "FEILREGISTRERT,false",
            "FEILREGISTRERT,true",
            "AVBRUTT_UTKAST,false",
            "AVBRUTT_UTKAST,true",
        )
        fun `oppretter ikke nytt kort i nyere periode for avsluttet Arena-deltaker med eksisterende kort`(
            status: DeltakerStatus.Type,
            harLagretOppfolgingsperiode: Boolean,
        ) {
            // Arrange
            val avsluttet = nyPeriode.startDato.minusDays(10)
            val ctx = TestData.MockContext(
                deltaker = TestData.lagDeltaker(
                    kilde = Kilde.ARENA,
                    status = DeltakerStatusModel(status, null, avsluttet),
                    oppstartsdato = avsluttet.toLocalDate().minusMonths(3),
                    sluttdato = avsluttet.toLocalDate(),
                ),
                oppfolgingsperiodeId = if (harLagretOppfolgingsperiode) UUID.randomUUID() else null,
            )
            val nyAktivitetskortId = UUID.randomUUID()
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns listOf(ctx.melding)
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode
            every { amtArenaAclClient.getArenaIdForAmtId(ctx.deltaker.id) } returns 1L
            every { aktivitetArenaAclClient.getAktivitetIdForArenaId(1L) } returns nyAktivitetskortId

            // Act
            val aktivitetskort = aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())

            // Assert
            assertSoftly {
                if (aktivitetskort != null) {
                    aktivitetskort.id shouldBe ctx.aktivitetskortId
                }
                verify(exactly = 0) {
                    meldingRepository.upsert(
                        match { it.id != ctx.aktivitetskortId || it.oppfolgingperiode != ctx.melding.oppfolgingperiode },
                    )
                }
                verify(exactly = 0) { aktivitetskortProducer.send(match { it.id != ctx.aktivitetskortId }) }
                verify(exactly = 0) { amtArenaAclClient.getArenaIdForAmtId(any()) }
                verify(exactly = 0) { aktivitetArenaAclClient.getAktivitetIdForArenaId(any()) }
            }
        }

        @ParameterizedTest
        @ValueSource(longs = [0, 1])
        fun `oppdaterer eksisterende Arena-kort ved avslutning på eller etter periodestart`(dagerEtterPeriodestart: Long) {
            // Arrange
            val avsluttet = nyPeriode.startDato.plusDays(dagerEtterPeriodestart)
            val ctx = TestData.MockContext(
                deltaker = TestData.lagDeltaker(
                    kilde = Kilde.ARENA,
                    status = DeltakerStatusModel(DeltakerStatus.Type.FULLFORT, null, avsluttet),
                    oppstartsdato = nyPeriode.startDato.toLocalDate(),
                    sluttdato = avsluttet.toLocalDate(),
                ),
                oppfolgingsperiodeId = nyPeriode.id,
            )
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns listOf(ctx.melding)
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode
            every { amtArenaAclClient.getArenaIdForAmtId(ctx.deltaker.id) } returns 1L
            every { aktivitetArenaAclClient.getAktivitetIdForArenaId(1L) } returns ctx.aktivitetskortId

            // Act
            val aktivitetskort = aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())

            // Assert
            val oppdatertKort = aktivitetskort.shouldNotBeNull()
            oppdatertKort.id shouldBe ctx.aktivitetskortId
            oppdatertKort.aktivitetStatus shouldBe AktivitetStatus.FULLFORT
            verify(exactly = 1) {
                meldingRepository.upsert(match { it.id == ctx.aktivitetskortId && it.oppfolgingperiode == nyPeriode.id })
            }
            verify(exactly = 1) { aktivitetskortProducer.send(oppdatertKort) }
        }

        @Test
        fun `oppretter nytt Arena-kort i ny periode for aktiv deltaker med historisk kort`() {
            // Arrange
            val ctx = TestData.MockContext(
                deltaker = TestData.lagDeltaker(
                    kilde = Kilde.ARENA,
                    status = DeltakerStatusModel(DeltakerStatus.Type.DELTAR, null, nyPeriode.startDato),
                    oppstartsdato = nyPeriode.startDato.toLocalDate(),
                ),
                oppfolgingsperiodeId = UUID.randomUUID(),
            )
            val nyAktivitetskortId = UUID.randomUUID()
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns listOf(ctx.melding)
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode
            every { amtArenaAclClient.getArenaIdForAmtId(ctx.deltaker.id) } returns 1L
            every { aktivitetArenaAclClient.getAktivitetIdForArenaId(1L) } returns nyAktivitetskortId

            // Act
            val aktivitetskort = aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())

            // Assert
            val opprettetKort = aktivitetskort.shouldNotBeNull()
            opprettetKort.id shouldBe nyAktivitetskortId
            verify(exactly = 1) {
                meldingRepository.upsert(match { it.id == nyAktivitetskortId && it.oppfolgingperiode == nyPeriode.id })
            }
            verify(exactly = 0) { meldingRepository.upsert(match { it.id == ctx.aktivitetskortId }) }
            verify(exactly = 1) { aktivitetskortProducer.send(opprettetKort) }
        }

        @Test
        fun `lagAktivitetskort - kilde=ARENA - lager nytt aktivitetskort`() {
            // Arrange
            val ctx = TestData.MockContext()
            val aktivitetskordId = UUID.randomUUID()
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { amtArenaAclClient.getArenaIdForAmtId(ctx.deltaker.id) } returns 1L
            every { aktivitetArenaAclClient.getAktivitetIdForArenaId(1L) } returns aktivitetskordId
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            val aktivitetskort = aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())

            // Assert
            verify(exactly = 1) { meldingRepository.upsert(any()) }

            assertSoftly(aktivitetskort.shouldNotBeNull()) {
                id shouldBe aktivitetskordId
                personident shouldBe ctx.aktivitetskort.personident
                tittel shouldBe ctx.aktivitetskort.tittel
                aktivitetStatus shouldBe ctx.aktivitetskort.aktivitetStatus
                startDato shouldBe ctx.aktivitetskort.startDato
                sluttDato shouldBe ctx.aktivitetskort.sluttDato
                beskrivelse shouldBe ctx.aktivitetskort.beskrivelse
                endretAv shouldBe ctx.aktivitetskort.endretAv
                endretTidspunkt shouldBeCloseTo ctx.aktivitetskort.endretTidspunkt
                avtaltMedNav shouldBe ctx.aktivitetskort.avtaltMedNav
                oppgave shouldBe ctx.aktivitetskort.oppgave
                handlinger shouldBe ctx.aktivitetskort.handlinger
                detaljer shouldBe ctx.aktivitetskort.detaljer
                etiketter shouldBe ctx.aktivitetskort.etiketter
            }
        }

        @Test
        fun `lagAktivitetskort - henter deltaker fra amt-deltaker`() = mockCluster {
            // Arrange
            val deltaker = TestData.lagDeltaker(kilde = Kilde.KOMET)
            val ctx = TestData.MockContext(deltaker = deltaker)

            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            val aktivitetskort = aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())

            // Assert
            aktivitetskort shouldNotBe null
        }

        @Test
        fun `lagAktivitetskort - kilde=KOMET - lager nytt aktivitetskort med lenker`() {
            // Arrange
            val deltakerliste = TestData.lagDeltakerliste(
                tiltak = Tiltak("Arbeidsforberedende trening", Tiltakskode.ARBEIDSFORBEREDENDE_TRENING),
            )
            val deltaker =
                TestData.lagDeltaker(kilde = Kilde.KOMET, deltakerlisteId = deltakerliste.id, prosentStilling = null, dagerPerUke = null)
            val ctx = TestData.MockContext(deltaker = deltaker, deltakerliste = deltakerliste)

            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            val aktivitetskort = aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())

            // Assert
            verify(exactly = 1) { meldingRepository.upsert(any()) }

            assertSoftly(aktivitetskort.shouldNotBeNull()) {
                personident shouldBe ctx.aktivitetskort.personident
                tittel shouldBe ctx.aktivitetskort.tittel
                aktivitetStatus shouldBe ctx.aktivitetskort.aktivitetStatus
                startDato shouldBe ctx.aktivitetskort.startDato
                sluttDato shouldBe ctx.aktivitetskort.sluttDato
                beskrivelse shouldBe ctx.aktivitetskort.beskrivelse
                endretAv shouldBe ctx.aktivitetskort.endretAv
                endretTidspunkt shouldBeCloseTo ctx.aktivitetskort.endretTidspunkt
                avtaltMedNav shouldBe ctx.aktivitetskort.avtaltMedNav
                oppgave shouldBe ctx.aktivitetskort.oppgave
                handlinger shouldBe ctx.aktivitetskort.handlinger
                detaljer shouldBe ctx.aktivitetskort.detaljer
                etiketter shouldBe ctx.aktivitetskort.etiketter
            }
        }

        @Test
        fun `lagAktivitetskort - kilde=ARENA, kall til amt-arena-acl feiler - oppretting feiler`() {
            // Arrange
            val ctx = TestData.MockContext()
            val aktivitetskordId = UUID.randomUUID()
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { amtArenaAclClient.getArenaIdForAmtId(ctx.deltaker.id) } throws IllegalStateException("Noe gikk galt")
            every { aktivitetArenaAclClient.getAktivitetIdForArenaId(any()) } returns aktivitetskordId
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            assertThrows<IllegalStateException> {
                aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())
            }

            // Assert
            verify(exactly = 0) { meldingRepository.upsert(any()) }
            verify(exactly = 0) { aktivitetArenaAclClient.getAktivitetIdForArenaId(any()) }
        }

        @Test
        fun `lagAktivitetskort - kilde=KOMET, arenaId finnes ikke - oppretter med ny aktivitetskortId`() = mockCluster {
            // Arrange
            val deltakerliste = TestData.lagDeltakerliste(
                tiltak = Tiltak("Arbeidsforberedende trening", Tiltakskode.ARBEIDSFORBEREDENDE_TRENING),
            )
            val deltaker = TestData.lagDeltaker(kilde = Kilde.KOMET, deltakerlisteId = deltakerliste.id)
            val ctx = TestData.MockContext(deltaker = deltaker, deltakerliste = deltakerliste)

            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { amtArenaAclClient.getArenaIdForAmtId(ctx.deltaker.id) } returns null
            every { unleash.isEnabled(any()) } returns true
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())

            // Assert
            verify(exactly = 1) { meldingRepository.upsert(any()) }
            verify(exactly = 0) { aktivitetArenaAclClient.getAktivitetIdForArenaId(any()) }
        }

        @Test
        fun `lagAktivitetskort - oppdatering på hist deltaker - oppretter ikke aktivitetskort`() {
            // Arrange
            val ctx = TestData.MockContext()
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { amtArenaAclClient.getArenaIdForAmtId(ctx.deltaker.id) } throws HistoriskArenaDeltakerException("Noe gikk galt")
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            val aktivitetskort = aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())

            // Assert
            aktivitetskort shouldBe null
        }

        @Test
        fun `lagAktivitetskort - kilde=ARENA klarer ikke hente id - oppretting feiler`() {
            // Arrange
            val ctx = TestData.MockContext()
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { amtArenaAclClient.getArenaIdForAmtId(ctx.deltaker.id) } returns 1L
            every { aktivitetArenaAclClient.getAktivitetIdForArenaId(1L) } throws IllegalStateException("Noe gikk galt")
            every { unleash.isEnabled(any()) } returns false
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            assertThrows<IllegalStateException> {
                aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())
            }

            // Assert
            verify(exactly = 0) { meldingRepository.upsert(any()) }
            verify(exactly = 1) { aktivitetArenaAclClient.getAktivitetIdForArenaId(any()) }
        }

        @Test
        fun `lagAktivitetskort - tidligere meldinger uten oppfølgingsperiode - oppdaterer eksisterende aktivitetskort`() {
            // Arrange
            val ctx = TestData.MockContext(oppfolgingsperiodeId = null, deltaker = TestData.lagDeltaker(kilde = Kilde.KOMET))
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns listOf(ctx.melding)
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            val aktivitetskort = aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())

            // Assert
            verify(exactly = 1) { meldingRepository.upsert(any()) }
            aktivitetskort shouldBe ctx.aktivitetskort
        }

        @Test
        fun `lagAktivitetskort - meldinger finnes med en annen oppfølgingsperiode - lager nytt aktivitetskort`() {
            // Arrange
            val ctx = TestData.MockContext(
                oppfolgingsperiodeId = UUID.randomUUID(),
                deltaker = TestData.lagDeltaker(kilde = Kilde.KOMET),
            )
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns listOf(ctx.melding)
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            val aktivitetskort = aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())

            // Assert
            verify(exactly = 1) { meldingRepository.upsert(any()) }
            aktivitetskort?.id shouldNotBe ctx.aktivitetskort.id
        }

        @Test
        fun `lagAktivitetskort - gamle arenameldinger fra tidligere oppfølgingsperiode - ignorerer`() {
            // Arrange
            val ctx = TestData.MockContext(
                deltaker = TestData.lagDeltaker(
                    kilde = Kilde.ARENA,
                    status = DeltakerStatusModel(DeltakerStatus.Type.FULLFORT, null, nyPeriode.startDato.minusDays(10)),
                ),
            )
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            val aktivitetskort = aktivitetskortService.lagAktivitetskort(ctx.deltakerModel())

            // Assert
            aktivitetskort shouldBe null
        }
    }

    @Nested
    inner class OppdaterAktivitetskortDeltakerliste {
        @ParameterizedTest
        @ValueSource(booleans = [false, true])
        fun `flytter ikke historisk Arena-kort til gjeldende periode ved oppdatering av deltakerliste`(
            harLagretOppfolgingsperiode: Boolean,
        ) {
            // Arrange
            val avsluttet = nyPeriode.startDato.minusDays(10)
            val ctx = TestData.MockContext(
                deltaker = TestData.lagDeltaker(
                    kilde = Kilde.ARENA,
                    status = DeltakerStatusModel(DeltakerStatus.Type.HAR_SLUTTET, null, avsluttet),
                    oppstartsdato = avsluttet.toLocalDate().minusMonths(3),
                    sluttdato = avsluttet.toLocalDate(),
                ),
                oppfolgingsperiodeId = if (harLagretOppfolgingsperiode) UUID.randomUUID() else null,
            )
            ctx.stubDeltakerFraAmtDeltaker()
            every { meldingRepository.getByDeltakerlisteId(ctx.deltakerliste.id) } returns listOf(ctx.melding)
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns listOf(ctx.melding)
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            aktivitetskortService.oppdaterAktivitetskort(ctx.deltakerliste.id)

            // Assert
            verify(exactly = 0) {
                meldingRepository.upsert(match { it.oppfolgingperiode != ctx.melding.oppfolgingperiode })
            }
            verify(exactly = 1) {
                meldingRepository.upsert(match { it.id == ctx.aktivitetskortId && it.oppfolgingperiode == ctx.melding.oppfolgingperiode })
            }
            verify(exactly = 1) { aktivitetskortProducer.send(match { it.id == ctx.aktivitetskortId }) }
            verify(exactly = 0) { aktivitetArenaAclClient.getAktivitetIdForArenaId(any()) }
        }

        @Test
        fun `oppdaterAktivitetskort(deltakerliste) - meldinger finnes - lager nye aktivitetskort`() {
            // Arrange
            val ctx = TestData.MockContext()
            ctx.stubDeltakerFraAmtDeltaker()

            every { meldingRepository.getByDeltakerlisteId(ctx.deltakerliste.id) } returns listOf(ctx.melding)
            every { deltakerRepository.get(ctx.deltaker.id) } returns ctx.deltaker
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode
            val lagredeMeldinger = mutableListOf<Melding>()
            every { meldingRepository.upsert(capture(lagredeMeldinger)) } returns Unit

            // Act
            aktivitetskortService.oppdaterAktivitetskort(ctx.deltakerliste.id)

            // Assert
            verify(exactly = 1) { meldingRepository.upsert(any()) }

            lagredeMeldinger.map { it.aktivitetskort } shouldBe listOf(ctx.aktivitetskort)
        }
    }

    @Nested
    inner class OppdaterAktivitetskortArrangor {
        @ParameterizedTest
        @ValueSource(booleans = [false, true])
        fun `flytter ikke historisk Arena-kort til gjeldende periode ved oppdatering av arrangør`(harLagretOppfolgingsperiode: Boolean) {
            // Arrange
            val avsluttet = nyPeriode.startDato.minusDays(1)
            val ctx = TestData.MockContext(
                deltaker = TestData.lagDeltaker(
                    kilde = Kilde.ARENA,
                    status = DeltakerStatusModel(DeltakerStatus.Type.HAR_SLUTTET, null, avsluttet),
                    oppstartsdato = avsluttet.toLocalDate().minusMonths(3),
                    sluttdato = avsluttet.toLocalDate(),
                ),
                oppfolgingsperiodeId = if (harLagretOppfolgingsperiode) UUID.randomUUID() else null,
            )
            ctx.stubDeltakerFraAmtDeltaker()
            every { arrangorRepository.getUnderordnedeArrangorer(ctx.arrangor.id) } returns emptyList()
            every { meldingRepository.getByArrangorId(ctx.arrangor.id) } returns listOf(ctx.melding)
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns listOf(ctx.melding)
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode

            // Act
            aktivitetskortService.oppdaterAktivitetskort(ctx.arrangor)

            // Assert
            verify(exactly = 0) {
                meldingRepository.upsert(match { it.oppfolgingperiode != ctx.melding.oppfolgingperiode })
            }
            verify(exactly = 1) {
                meldingRepository.upsert(match { it.id == ctx.aktivitetskortId && it.oppfolgingperiode == ctx.melding.oppfolgingperiode })
            }
            verify(exactly = 1) { aktivitetskortProducer.send(match { it.id == ctx.aktivitetskortId }) }
            verify(exactly = 0) { aktivitetArenaAclClient.getAktivitetIdForArenaId(any()) }
        }

        @Test
        fun `oppdaterAktivitetskort(arrangor) - meldinger finnes, deltaker er aktiv - oppdaterer aktivitetskort`() {
            // Arrange
            val ctx = TestData.MockContext()
            val deltakerSluttdato = LocalDate.now().plusWeeks(3)
            val mockAktivitetskort = ctx.aktivitetskort.copy(sluttDato = deltakerSluttdato)
            ctx.stubDeltakerFraAmtDeltaker(ctx.deltaker.copy(sluttdato = deltakerSluttdato))

            every {
                meldingRepository.getByArrangorId(ctx.arrangor.id)
            } returns listOf(
                ctx.melding.copy(
                    aktivitetskort = mockAktivitetskort,
                ),
            )
            every { deltakerRepository.get(ctx.deltaker.id) } returns ctx.deltaker.copy(sluttdato = deltakerSluttdato)
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { arrangorRepository.getUnderordnedeArrangorer(ctx.arrangor.id) } returns emptyList()
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode
            val lagredeMeldinger = mutableListOf<Melding>()
            every { meldingRepository.upsert(capture(lagredeMeldinger)) } returns Unit

            // Act
            aktivitetskortService.oppdaterAktivitetskort(ctx.arrangor)

            // Assert
            verify(exactly = 1) { meldingRepository.upsert(any()) }

            lagredeMeldinger.map { it.aktivitetskort } shouldBe listOf(mockAktivitetskort)
        }

        @Test
        fun `meldinger finnes, deltaker er aktiv, arrangør har underarrangører - lager nye aktivitetskort`() {
            // Arrange
            val ctx = TestData.MockContext()
            val ctxUnderarrangor = TestData.MockContext()
            val deltakerSluttdato = LocalDate.now().plusWeeks(3)
            val mockAktivitetskort = ctx.aktivitetskort.copy(sluttDato = deltakerSluttdato)
            val mockAktivitetskortUnderarrangor = ctxUnderarrangor.aktivitetskort.copy(sluttDato = deltakerSluttdato)
            val underarrangor =
                ctxUnderarrangor.arrangor.copy(navn = "Underordnet arrangør", overordnetArrangorId = ctx.arrangor.id)
            val underarrangorMelding = ctxUnderarrangor.melding.copy(
                aktivitetskort = mockAktivitetskortUnderarrangor,
            )
            ctx.stubDeltakerFraAmtDeltaker(ctx.deltaker.copy(sluttdato = deltakerSluttdato))
            ctxUnderarrangor.stubDeltakerFraAmtDeltaker(ctxUnderarrangor.deltaker.copy(sluttdato = deltakerSluttdato))

            every {
                meldingRepository.getByArrangorId(ctx.arrangor.id)
            } returns listOf(
                ctx.melding.copy(
                    aktivitetskort = mockAktivitetskort,
                ),
            )
            every { meldingRepository.getByArrangorId(underarrangor.id) } returns listOf(underarrangorMelding)
            every { meldingRepository.getByDeltakerId(ctxUnderarrangor.deltaker.id) } returns emptyList()
            every { meldingRepository.getByDeltakerId(ctx.deltaker.id) } returns emptyList()

            every { deltakerRepository.get(ctx.deltaker.id) } returns ctx.deltaker.copy(sluttdato = deltakerSluttdato)
            every {
                deltakerRepository.get(ctxUnderarrangor.deltaker.id)
            } returns ctxUnderarrangor.deltaker.copy(
                sluttdato = deltakerSluttdato,
            )
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { deltakerlisteRepository.get(ctxUnderarrangor.deltakerliste.id) } returns ctxUnderarrangor.deltakerliste.copy(
                arrangorId = underarrangor.id,
            )
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { arrangorRepository.get(underarrangor.id) } returns underarrangor
            every { arrangorRepository.getUnderordnedeArrangorer(ctx.arrangor.id) } returns listOf(underarrangor)
            every { aktivitetArenaAclClient.getAktivitetIdForArenaId(1L) } returns mockAktivitetskort.id
            every { aktivitetArenaAclClient.getAktivitetIdForArenaId(2L) } returns mockAktivitetskortUnderarrangor.id
            every { veilarboppfolgingClient.hentOppfolgingperiode(ctx.deltaker.personident) } returns nyPeriode
            val lagredeMeldinger = mutableListOf<Melding>()
            every { meldingRepository.upsert(capture(lagredeMeldinger)) } returns Unit

            // Act
            aktivitetskortService.oppdaterAktivitetskort(ctx.arrangor)

            // Assert
            verify(exactly = 2) { meldingRepository.upsert(any()) }

            lagredeMeldinger.map { it.aktivitetskort } shouldBe listOf(mockAktivitetskort, mockAktivitetskortUnderarrangor)
        }

        @Test
        fun `oppdaterAktivitetskort(arrangor) - meldinger finnes, deltaker er ikke aktiv - lager ikke nye aktivitetskort`() {
            // Arrange
            val ctx = TestData.MockContext()
            val deltakerSluttdato = LocalDate.now().minusWeeks(3)
            val mockAktivitetskort = ctx.aktivitetskort.copy(sluttDato = deltakerSluttdato)
            ctx.stubDeltakerFraAmtDeltaker(ctx.deltaker.copy(sluttdato = deltakerSluttdato))

            every {
                meldingRepository.getByArrangorId(ctx.arrangor.id)
            } returns listOf(
                ctx.melding.copy(
                    aktivitetskort = mockAktivitetskort,
                ),
            )
            every { deltakerRepository.get(ctx.deltaker.id) } returns ctx.deltaker.copy(sluttdato = deltakerSluttdato)
            every { deltakerlisteRepository.get(ctx.deltakerliste.id) } returns ctx.deltakerliste
            every { arrangorRepository.get(ctx.arrangor.id) } returns ctx.arrangor
            every { arrangorRepository.getUnderordnedeArrangorer(ctx.arrangor.id) } returns emptyList()

            // Act
            aktivitetskortService.oppdaterAktivitetskort(ctx.arrangor)

            // Assert
            verify(exactly = 0) { meldingRepository.upsert(any()) }
        }
    }
}
