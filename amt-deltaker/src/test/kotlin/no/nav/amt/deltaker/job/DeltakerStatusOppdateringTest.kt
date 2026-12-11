package no.nav.amt.deltaker.job

import io.kotest.assertions.assertSoftly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.Environment.Companion.DELTAKER_EKSTERN_V1_TOPIC
import no.nav.amt.deltaker.Environment.Companion.DELTAKER_V1_TOPIC
import no.nav.amt.deltaker.Environment.Companion.DELTAKER_V2_TOPIC
import no.nav.amt.deltaker.kafka.payload.DeltakerEksternV1Dto
import no.nav.amt.deltaker.kafka.payload.DeltakerV1Dto
import no.nav.amt.deltaker.repository.DeltakerStatusRepository
import no.nav.amt.deltaker.utils.IntegrationTestWithDbBase
import no.nav.amt.deltaker.utils.assertProduced
import no.nav.amt.deltaker.utils.assertProducedHendelse
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagTiltakstype
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.deltaker.utils.data.TestRepository
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltakerliste.GjennomforingStatusType
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.Oppstartstype
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.models.kafka.DeltakerKafkaPayload
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDate
import java.time.LocalDateTime

class DeltakerStatusOppdateringTest : IntegrationTestWithDbBase() {
    private val sistEndretAvNavEnhet = lagNavEnhet()
    private val sistEndretAvNavAnsatt = lagNavAnsatt(navEnhetId = sistEndretAvNavEnhet.id)

    @BeforeEach
    fun setup() {
        navEnhetRepository.upsert(sistEndretAvNavEnhet)
        navAnsattRepository.upsert(sistEndretAvNavAnsatt)
    }

    @Nested
    inner class BatcherTests {
        @ParameterizedTest
        @CsvSource(
            "DELTAR, GJENNOMFORES, -1, HAR_SLUTTET",
            "DELTAR, AVSLUTTET, 10, HAR_SLUTTET",
            "VENTER_PA_OPPSTART, GJENNOMFORES, 10, DELTAR",
        )
        fun `behandler alle deltakere i batcher på høyst hundre`(
            status: DeltakerStatus.Type,
            listestatus: GjennomforingStatusType,
            dagerTilSluttdato: Long,
            forventetStatus: DeltakerStatus.Type,
        ) {
            // Arrange
            val deltakerliste = lagDeltakerliste(oppstart = Oppstartstype.LOPENDE, status = listestatus)
            val deltakere = List(101) {
                lagDeltaker(
                    status = lagDeltakerStatus(status),
                    gjennomforing = deltakerliste,
                    startdato = LocalDate.now().minusWeeks(1),
                    sluttdato = LocalDate.now().plusDays(dagerTilSluttdato),
                ).also { deltaker ->
                    TestRepository.insert(
                        deltaker,
                        lagVedtak(
                            deltakerId = deltaker.id,
                            deltakerVedVedtak = deltaker,
                            opprettetAv = sistEndretAvNavAnsatt,
                            opprettetAvEnhet = sistEndretAvNavEnhet,
                            fattet = LocalDateTime.now(),
                        ),
                    )
                }
            }
            val foersteBatch = deltakerRepository.getDeltakereHvorSluttdatoHarPassert() +
                deltakerRepository.getDeltakereSomDeltarPaAvsluttetDeltakerliste() +
                deltakerRepository.skalHaStatusDeltar()
            val forsokteStatusIder = foersteBatch.map { it.status.id }.toSet()
            val nesteBatch = deltakerRepository.getDeltakereHvorSluttdatoHarPassert(forsokteStatusIder) +
                deltakerRepository.getDeltakereSomDeltarPaAvsluttetDeltakerliste(forsokteStatusIder) +
                deltakerRepository.skalHaStatusDeltar(forsokteStatusIder)

            // Act
            deltakerService.oppdaterDeltakerStatuser()

            // Assert
            foersteBatch.size shouldBe 100
            nesteBatch.map { it.status.id }.toSet() shouldBe deltakere.map { it.status.id }.toSet() - forsokteStatusIder
            deltakerRepository.getDeltakereHvorSluttdatoHarPassert().size shouldBe 0
            deltakerRepository.getDeltakereSomDeltarPaAvsluttetDeltakerliste().size shouldBe 0
            deltakerRepository.skalHaStatusDeltar().size shouldBe 0
            deltakere.forEach { deltaker ->
                val oppdatertDeltaker = deltakerRepository.get(deltaker.id).shouldNotBeNull()
                oppdatertDeltaker.status.type shouldBe forventetStatus
                outboxService.assertProduced<DeltakerKafkaPayload>(deltaker.id, DELTAKER_V2_TOPIC)
            }
        }

        @ParameterizedTest
        @CsvSource("DELTAR, -1", "VENTER_PA_OPPSTART, 10")
        fun `forsøker hver status bare én gang per uttrekk`(
            status: DeltakerStatus.Type,
            dagerTilSluttdato: Long,
        ) {
            // Arrange
            val deltaker = lagDeltaker(
                status = lagDeltakerStatus(status),
                gjennomforing = lagDeltakerliste(oppstart = Oppstartstype.LOPENDE),
                startdato = LocalDate.now().minusWeeks(1),
                sluttdato = LocalDate.now().plusDays(dagerTilSluttdato),
            )
            TestRepository.insert(
                deltaker,
                lagVedtak(
                    deltakerId = deltaker.id,
                    deltakerVedVedtak = deltaker,
                    opprettetAv = sistEndretAvNavAnsatt,
                    opprettetAvEnhet = sistEndretAvNavEnhet,
                    fattet = LocalDateTime.now(),
                ),
            )
            val service = spyk(deltakerService)
            every { service.avsluttDeltakere(any()) } returns Unit
            every { outboxService.insertRecord(any(), any(), any(), any()) } throws IllegalStateException("Feil ved publisering")

            // Act
            service.oppdaterDeltakerStatuser()

            // Assert
            if (status == DeltakerStatus.Type.DELTAR) {
                verify(exactly = 1) { service.avsluttDeltakere(any()) }
            } else {
                verify(exactly = 1) { outboxService.insertRecord(any(), any(), any(), any()) }
            }
            val oppdatertDeltaker = deltakerRepository.get(deltaker.id).shouldNotBeNull()
            oppdatertDeltaker.status.id shouldBe deltaker.status.id
        }
    }

    @Test
    fun `oppdaterDeltakerStatuser - startdato er passert - setter status DELTAR`() = runTest {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.VENTER_PA_OPPSTART),
            startdato = LocalDate.now().minusDays(1),
            sluttdato = LocalDate.now().plusWeeks(2),
        )
        val vedtak = lagVedtak(
            deltakerId = deltaker.id,
            deltakerVedVedtak = deltaker,
            opprettetAv = sistEndretAvNavAnsatt,
            opprettetAvEnhet = sistEndretAvNavEnhet,
            fattet = LocalDateTime.now(),
        )
        TestRepository.insert(deltaker, vedtak)

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        assertSoftly(deltakerRepository.get(deltaker.id).shouldNotBeNull()) {
            status.type shouldBe DeltakerStatus.Type.DELTAR
            status.aarsak shouldBe null
            sluttdato shouldBe deltaker.sluttdato
        }
    }

    @Test
    fun `oppdaterDeltakerStatuser - startdato er passert men komet er ikke master - setter status til DELTAR`() = runTest {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.VENTER_PA_OPPSTART),
            startdato = LocalDate.now().minusDays(1),
            sluttdato = LocalDate.now().plusWeeks(2),
            kilde = Kilde.ARENA,
        )
        val vedtak = lagVedtak(
            deltakerId = deltaker.id,
            deltakerVedVedtak = deltaker,
            opprettetAv = sistEndretAvNavAnsatt,
            opprettetAvEnhet = sistEndretAvNavEnhet,
            fattet = LocalDateTime.now(),
        )
        TestRepository.insert(deltaker, vedtak)

        every { unleashToggle.erKometMasterForTiltakstype(any<Tiltakskode>()) } returns false
        every { unleashToggle.skalLeseArenaDataForTiltakstype(any<Tiltakskode>()) } returns true

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        val deltakerFraDb = deltakerRepository.get(deltaker.id).shouldNotBeNull()
        deltakerFraDb.status.type shouldBe DeltakerStatus.Type.DELTAR
    }

    @Test
    fun `oppdaterDeltakerStatuser - sluttdato er passert, ikke kurs - setter status HAR_SLUTTET`() = runTest {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
            startdato = LocalDate.now().minusWeeks(1),
            sluttdato = LocalDate.now().minusDays(2),
            gjennomforing = lagDeltakerliste(
                oppstart = Oppstartstype.LOPENDE,
                sluttDato = LocalDate.now().plusMonths(3),
            ),
        )
        val vedtak = lagVedtak(
            deltakerId = deltaker.id,
            deltakerVedVedtak = deltaker,
            opprettetAv = sistEndretAvNavAnsatt,
            opprettetAvEnhet = sistEndretAvNavEnhet,
            fattet = LocalDateTime.now(),
        )
        TestRepository.insert(deltaker, vedtak)

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        assertSoftly(deltakerRepository.get(deltaker.id).shouldNotBeNull()) {
            status.type shouldBe DeltakerStatus.Type.HAR_SLUTTET
            status.aarsak shouldBe null
            sluttdato shouldBe deltaker.sluttdato
        }
    }

    @Test
    fun `oppdaterDeltakerStatuser - sluttdato er passert, ikke kurs, har fremtidig status - bruker fremtidig status HAR_SLUTTET`() =
        runTest {
            // Arrange
            val deltaker = lagDeltaker(
                status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
                startdato = LocalDate.now().minusWeeks(1),
                sluttdato = LocalDate.now().minusDays(2),
                gjennomforing = lagDeltakerliste(
                    oppstart = Oppstartstype.LOPENDE,
                    sluttDato = LocalDate.now().plusMonths(3),
                ),
            )
            val vedtak = lagVedtak(
                deltakerId = deltaker.id,
                deltakerVedVedtak = deltaker,
                opprettetAv = sistEndretAvNavAnsatt,
                opprettetAvEnhet = sistEndretAvNavEnhet,
                fattet = LocalDateTime.now(),
            )
            TestRepository.insert(deltaker, vedtak)

            val fremtidigStatus = lagDeltakerStatus(
                statusType = DeltakerStatus.Type.HAR_SLUTTET,
                aarsakType = DeltakerStatus.Aarsak.Type.FATT_JOBB,
                gyldigFra = LocalDateTime.now().minusMinutes(1),
                gyldigTil = null,
            )
            DeltakerStatusRepository.lagreStatus(deltaker.id, fremtidigStatus)

            // Act
            deltakerService.oppdaterDeltakerStatuser()

            // Assert
            assertSoftly(deltakerRepository.get(deltaker.id).shouldNotBeNull()) {
                status.type shouldBe DeltakerStatus.Type.HAR_SLUTTET
                status.aarsak?.type shouldBe DeltakerStatus.Aarsak.Type.FATT_JOBB
                sluttdato shouldBe deltaker.sluttdato
            }
        }

    @Test
    fun `oppdaterDeltakerStatuser - sluttdato er passert, kurs - setter status FULLFORT`() = runTest {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
            startdato = LocalDate.now().minusWeeks(1),
            sluttdato = LocalDate.now().minusDays(2),
            gjennomforing = lagDeltakerliste(
                oppstart = Oppstartstype.FELLES,
                sluttDato = LocalDate.now().minusDays(2),
            ),
        )
        val vedtak = lagVedtak(
            deltakerId = deltaker.id,
            deltakerVedVedtak = deltaker,
            opprettetAv = sistEndretAvNavAnsatt,
            opprettetAvEnhet = sistEndretAvNavEnhet,
            fattet = LocalDateTime.now(),
        )
        TestRepository.insert(deltaker, vedtak)

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        assertSoftly(deltakerRepository.get(deltaker.id).shouldNotBeNull()) {
            status.type shouldBe DeltakerStatus.Type.FULLFORT
            sluttdato shouldBe deltaker.sluttdato
        }
    }

    @Test
    fun `oppdaterDeltakerStatuser - sluttdato er passert og tidligere enn kursets sluttdato - setter status FULLFORT`() = runTest {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
            startdato = LocalDate.now().minusWeeks(1),
            sluttdato = LocalDate.now().minusDays(2),
            gjennomforing = lagDeltakerliste(
                oppstart = Oppstartstype.FELLES,
                sluttDato = LocalDate.now().plusDays(2),
            ),
        )
        val vedtak = lagVedtak(
            deltakerId = deltaker.id,
            deltakerVedVedtak = deltaker,
            opprettetAv = sistEndretAvNavAnsatt,
            opprettetAvEnhet = sistEndretAvNavEnhet,
            fattet = LocalDateTime.now(),
        )
        TestRepository.insert(deltaker, vedtak)

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        assertSoftly(deltakerRepository.get(deltaker.id).shouldNotBeNull()) {
            status.type shouldBe DeltakerStatus.Type.FULLFORT
            sluttdato shouldBe deltaker.sluttdato
        }
    }

    @Test
    fun `oppdaterDeltakerStatuser - deltakerliste avsluttet, status DELTAR - setter status HAR_SLUTTET, oppdatert sluttdato`() = runTest {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
            startdato = LocalDate.now().minusMonths(1),
            sluttdato = LocalDate.now().plusDays(2),
            gjennomforing = lagDeltakerliste(
                oppstart = Oppstartstype.LOPENDE,
                sluttDato = LocalDate.now().minusDays(2),
                status = GjennomforingStatusType.AVSLUTTET,
            ),
        )
        val vedtak = lagVedtak(
            deltakerId = deltaker.id,
            deltakerVedVedtak = deltaker,
            opprettetAv = sistEndretAvNavAnsatt,
            opprettetAvEnhet = sistEndretAvNavEnhet,
            fattet = LocalDateTime.now(),
        )
        TestRepository.insert(deltaker, vedtak)

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        assertSoftly(deltakerRepository.get(deltaker.id).shouldNotBeNull()) {
            status.type shouldBe DeltakerStatus.Type.HAR_SLUTTET
            status.aarsak shouldBe null
            sluttdato shouldBe deltaker.gjennomforing.sluttDato
        }
    }

    @Test
    fun `oppdaterDeltakerStatuser - deltakerliste avsluttet, status VENTER_PA_OPPSTART - setter status IKKE_AKTUELL`() = runTest {
        // Arrange*
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.VENTER_PA_OPPSTART),
            startdato = null,
            sluttdato = null,
            gjennomforing = lagDeltakerliste(
                oppstart = Oppstartstype.LOPENDE,
                sluttDato = LocalDate.now().minusDays(2),
                status = GjennomforingStatusType.AVSLUTTET,
            ),
        )
        val vedtak = lagVedtak(
            deltakerId = deltaker.id,
            deltakerVedVedtak = deltaker,
            opprettetAv = sistEndretAvNavAnsatt,
            opprettetAvEnhet = sistEndretAvNavEnhet,
            fattet = LocalDateTime.now(),
        )
        TestRepository.insert(deltaker, vedtak)

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        assertSoftly(deltakerRepository.get(deltaker.id).shouldNotBeNull()) {
            status.type shouldBe DeltakerStatus.Type.IKKE_AKTUELL
            status.aarsak shouldBe null
            sluttdato shouldBe null
        }
    }

    @Test
    fun `oppdaterDeltakerStatuser - deltakerliste avlyst, status DELTAR - setter status HAR_SLUTTET med sluttårsak`() = runTest {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
            startdato = LocalDate.now().minusMonths(1),
            sluttdato = LocalDate.now().plusDays(2),
            gjennomforing = lagDeltakerliste(
                oppstart = Oppstartstype.LOPENDE,
                sluttDato = LocalDate.now().minusDays(2),
                status = GjennomforingStatusType.AVLYST,
            ),
        )
        val vedtak = lagVedtak(
            deltakerId = deltaker.id,
            deltakerVedVedtak = deltaker,
            opprettetAv = sistEndretAvNavAnsatt,
            opprettetAvEnhet = sistEndretAvNavEnhet,
            fattet = LocalDateTime.now(),
        )
        TestRepository.insert(deltaker, vedtak)

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        assertSoftly(deltakerRepository.get(deltaker.id).shouldNotBeNull()) {
            status.type shouldBe DeltakerStatus.Type.HAR_SLUTTET
            status.aarsak?.type shouldBe DeltakerStatus.Aarsak.Type.SAMARBEIDET_MED_ARRANGOREN_ER_AVBRUTT
            sluttdato shouldBe deltaker.gjennomforing.sluttDato
        }
    }

    @Test
    fun `oppdaterDeltakerStatuser - deltakerliste avbrutt, status VENTER_PA_OPPSTART - setter status IKKE_AKTUELL med sluttårsak`() =
        runTest {
            // Arrange
            val deltaker = lagDeltaker(
                status = lagDeltakerStatus(DeltakerStatus.Type.VENTER_PA_OPPSTART),
                startdato = null,
                sluttdato = null,
                gjennomforing = lagDeltakerliste(
                    oppstart = Oppstartstype.LOPENDE,
                    sluttDato = LocalDate.now().minusDays(2),
                    status = GjennomforingStatusType.AVBRUTT,
                ),
            )
            val vedtak = lagVedtak(
                deltakerId = deltaker.id,
                deltakerVedVedtak = deltaker,
                opprettetAv = sistEndretAvNavAnsatt,
                opprettetAvEnhet = sistEndretAvNavEnhet,
                fattet = LocalDateTime.now(),
            )
            TestRepository.insert(deltaker, vedtak)

            // Act
            deltakerService.oppdaterDeltakerStatuser()

            // Assert
            assertSoftly(deltakerRepository.get(deltaker.id).shouldNotBeNull()) {
                status.type shouldBe DeltakerStatus.Type.IKKE_AKTUELL
                status.aarsak?.type shouldBe DeltakerStatus.Aarsak.Type.SAMARBEIDET_MED_ARRANGOREN_ER_AVBRUTT
                sluttdato shouldBe null
            }
        }

    @Test
    fun `oppdaterDeltakerStatuser - deltakerliste avbrutt, status UTKAST_TIL_PAMELDING - setter status AVBRUTT_UTKAST`() = runTest {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.UTKAST_TIL_PAMELDING),
            startdato = null,
            sluttdato = null,
            gjennomforing = lagDeltakerliste(
                oppstart = Oppstartstype.LOPENDE,
                sluttDato = LocalDate.now().minusDays(2),
                status = GjennomforingStatusType.AVBRUTT,
            ),
        )
        val vedtak = lagVedtak(
            deltakerId = deltaker.id,
            deltakerVedVedtak = deltaker,
            opprettetAv = sistEndretAvNavAnsatt,
            opprettetAvEnhet = sistEndretAvNavEnhet,
        )
        TestRepository.insert(deltaker, vedtak)

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        assertSoftly(deltakerRepository.get(deltaker.id).shouldNotBeNull()) {
            status.type shouldBe DeltakerStatus.Type.AVBRUTT_UTKAST
            status.aarsak.shouldNotBeNull().type shouldBe DeltakerStatus.Aarsak.Type.SAMARBEIDET_MED_ARRANGOREN_ER_AVBRUTT
            sluttdato shouldBe null
        }

        outboxService.assertProducedHendelse<HendelseType.AvbrytUtkast>(deltaker.id)
    }

    @Test
    fun `oppdaterDeltakerStatuser - startdato er passert - publiserer til kafka`() = runTest {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.VENTER_PA_OPPSTART),
            startdato = LocalDate.now().minusDays(1),
            sluttdato = LocalDate.now().plusWeeks(2),
        )
        val vedtak = lagVedtak(
            deltakerId = deltaker.id,
            deltakerVedVedtak = deltaker,
            opprettetAv = sistEndretAvNavAnsatt,
            opprettetAvEnhet = sistEndretAvNavEnhet,
        )
        TestRepository.insert(deltaker, vedtak)

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        outboxService.assertProduced<DeltakerKafkaPayload>(deltaker.id, DELTAKER_V2_TOPIC)
        outboxService.assertProduced<DeltakerV1Dto>(deltaker.id, DELTAKER_V1_TOPIC)
        outboxService.assertProduced<DeltakerEksternV1Dto>(deltaker.id, DELTAKER_EKSTERN_V1_TOPIC)
    }

    @ParameterizedTest
    @CsvSource("1, 101", "100, 1")
    fun `oppdaterDeltakerStatuser - feil for deltakere - oppdaterer de andre`(
        antallMedFeil: Int,
        antallUtenFeil: Int,
    ) = runTest {
        // Arrange
        val deltakere = List(antallMedFeil + antallUtenFeil) {
            val deltaker = lagDeltaker(
                status = lagDeltakerStatus(DeltakerStatus.Type.VENTER_PA_OPPSTART),
                startdato = LocalDate.now().minusDays(1),
                sluttdato = LocalDate.now().plusWeeks(2),
            )
            val vedtak = lagVedtak(
                deltakerId = deltaker.id,
                deltakerVedVedtak = deltaker,
                opprettetAv = sistEndretAvNavAnsatt,
                opprettetAvEnhet = sistEndretAvNavEnhet,
            )
            TestRepository.insert(deltaker, vedtak)
            deltaker
        }
        // Velg feilende deltakere fra første uttrekk, slik at de kan fylle hele batchen.
        val deltakereMedFeil = deltakerRepository.skalHaStatusDeltar().take(antallMedFeil)
        val feilendeDeltakerIder = deltakereMedFeil.map { it.id }.toSet()
        val deltakereUtenFeil = deltakere.filterNot { it.id in feilendeDeltakerIder }
        val nesteBatch = deltakerRepository.skalHaStatusDeltar(deltakereMedFeil.map { it.status.id }.toSet())

        every {
            outboxService.insertRecord(
                key = match { it in feilendeDeltakerIder },
                value = any(),
                topic = any(),
                suppressOutsideTxWarning = any(),
            )
        } throws RuntimeException("Simulert feil for deltaker")

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        nesteBatch.size shouldBe minOf(antallUtenFeil, 100)
        deltakereUtenFeil.forEach { deltaker ->
            val oppdatertDeltaker = deltakerRepository.get(deltaker.id).shouldNotBeNull()
            oppdatertDeltaker.status.type shouldBe DeltakerStatus.Type.DELTAR
        }

        deltakereMedFeil.forEach { deltaker ->
            verify(exactly = 1) {
                outboxService.insertRecord(
                    key = deltaker.id,
                    value = any(),
                    topic = any(),
                    suppressOutsideTxWarning = any(),
                )
            }
            val uendretDeltaker = deltakerRepository.get(deltaker.id).shouldNotBeNull()
            uendretDeltaker.status.id shouldBe deltaker.status.id
        }
    }

    @Test
    fun `oppdaterDeltakerStatuser - enkeltplass-deltakerliste avsluttet, status DELTAR - beholder status DELTAR`() = runTest {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
            startdato = LocalDate.now().minusMonths(1),
            sluttdato = LocalDate.now().plusDays(2),
            gjennomforing = lagDeltakerliste(
                gjennomforingstype = GjennomforingType.Enkeltplass,
                tiltakstype = lagTiltakstype(tiltakskode = Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING),
                oppstart = Oppstartstype.LOPENDE,
                sluttDato = LocalDate.now().minusDays(2),
                status = GjennomforingStatusType.AVSLUTTET,
            ),
        )
        val vedtak = lagVedtak(
            deltakerId = deltaker.id,
            deltakerVedVedtak = deltaker,
            opprettetAv = sistEndretAvNavAnsatt,
            opprettetAvEnhet = sistEndretAvNavEnhet,
            fattet = LocalDateTime.now(),
        )
        TestRepository.insert(deltaker, vedtak)

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        deltakerRepository
            .get(deltaker.id)
            .shouldNotBeNull()
            .status.type shouldBe DeltakerStatus.Type.DELTAR
    }

    @Test
    fun `oppdaterDeltakerStatuser - enkeltplass-deltakerliste avbrutt, status DELTAR - beholder status DELTAR`() = runTest {
        // Arrange
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
            startdato = LocalDate.now().minusMonths(1),
            sluttdato = LocalDate.now().plusDays(2),
            gjennomforing = lagDeltakerliste(
                gjennomforingstype = GjennomforingType.Enkeltplass,
                tiltakstype = lagTiltakstype(tiltakskode = Tiltakskode.ENKELTPLASS_FAG_OG_YRKESOPPLAERING),
                oppstart = Oppstartstype.LOPENDE,
                sluttDato = LocalDate.now().minusDays(2),
                status = GjennomforingStatusType.AVBRUTT,
            ),
        )
        val vedtak = lagVedtak(
            deltakerId = deltaker.id,
            deltakerVedVedtak = deltaker,
            opprettetAv = sistEndretAvNavAnsatt,
            opprettetAvEnhet = sistEndretAvNavEnhet,
            fattet = LocalDateTime.now(),
        )
        TestRepository.insert(deltaker, vedtak)

        // Act
        deltakerService.oppdaterDeltakerStatuser()

        // Assert
        deltakerRepository
            .get(deltaker.id)
            .shouldNotBeNull()
            .status.type shouldBe DeltakerStatus.Type.DELTAR
    }

    @Test
    fun `oppdaterDeltakerStatuser - enkeltplass-deltakerliste avlyst, status VENTER_PA_OPPSTART - beholder status VENTER_PA_OPPSTART`() =
        runTest {
            // Arrange
            val deltaker = lagDeltaker(
                status = lagDeltakerStatus(DeltakerStatus.Type.VENTER_PA_OPPSTART),
                startdato = null,
                sluttdato = null,
                gjennomforing = lagDeltakerliste(
                    gjennomforingstype = GjennomforingType.Enkeltplass,
                    tiltakstype = lagTiltakstype(tiltakskode = Tiltakskode.HOYERE_UTDANNING),
                    oppstart = Oppstartstype.LOPENDE,
                    sluttDato = LocalDate.now().minusDays(2),
                    status = GjennomforingStatusType.AVLYST,
                ),
            )
            val vedtak = lagVedtak(
                deltakerId = deltaker.id,
                deltakerVedVedtak = deltaker,
                opprettetAv = sistEndretAvNavAnsatt,
                opprettetAvEnhet = sistEndretAvNavEnhet,
                fattet = LocalDateTime.now(),
            )
            TestRepository.insert(deltaker, vedtak)

            // Act
            deltakerService.oppdaterDeltakerStatuser()

            // Assert
            deltakerRepository
                .get(deltaker.id)
                .shouldNotBeNull()
                .status.type shouldBe DeltakerStatus.Type.VENTER_PA_OPPSTART
        }
}
