package no.nav.amt.deltaker.enkeltplass.kafka

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.innbygger.NavBrukerService
import no.nav.amt.deltaker.kafka.DeltakerEksternV1Producer
import no.nav.amt.deltaker.kafka.DeltakerProducer
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.kafka.payload.DeltakerKafkaPayloadBuilder
import no.nav.amt.deltaker.kafka.payload.EnkeltplassDeltakerPayload
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.model.Gjennomforing
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.repository.ImportertFraArenaRepository
import no.nav.amt.deltaker.service.DeltakerOppslagService
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DeltakerStatusLagringService
import no.nav.amt.deltaker.tiltak.TiltakRepository
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorService
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagTiltakstype
import no.nav.amt.deltaker.utils.data.TestRepository
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.ImportertFraArena
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltakerliste.GjennomforingPameldingType
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.models.kafka.DeltakerKafkaPayload
import no.nav.amt.lib.testing.DatabaseTestExtension
import no.nav.amt.lib.testing.shouldBeEqualTo
import no.nav.amt.lib.testing.utils.TestData.lagNavBruker
import no.nav.amt.lib.utils.unleash.CommonUnleashToggle
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.time.LocalDate
import java.time.LocalDateTime

class EnkeltplassDeltakerConsumerTest {
    private val unleashToggle = mockk<CommonUnleashToggle>()
    private val navBrukerService = mockk<NavBrukerService>()
    private val deltakerKafkaPayloadBuilder = mockk<DeltakerKafkaPayloadBuilder>()
    private val deltakerProducer = mockk<DeltakerProducer>()
    private val deltakerEksternV1Producer = mockk<DeltakerEksternV1Producer>()
    private val deltakerRepository = DeltakerRepository()
    private val importertFraArenaRepository = ImportertFraArenaRepository()
    private val gjennomforingRepository = GjennomforingRepository()
    private val tiltakRepository = TiltakRepository()
    private val arrangorService = mockk<ArrangorService>()
    private val deltakerProducerService = DeltakerProducerService(
        deltakerKafkaPayloadBuilder = deltakerKafkaPayloadBuilder,
        deltakerProducer = deltakerProducer,
        deltakerV1Producer = mockk(),
        deltakerEksternV1Producer = deltakerEksternV1Producer,
        unleashToggle = unleashToggle,
    )
    private val deltakerService = DeltakerService(
        deltakerRepository = deltakerRepository,
        deltakerProducerService = deltakerProducerService,
        importertFraArenaRepository = importertFraArenaRepository,
        deltakerEndringRepository = mockk(),
        vedtakRepository = mockk(),
        deltakerProgresjonService = mockk(),
        distribuerEndringService = mockk(),
        endringFraArrangorRepository = mockk(),
        deltakerOppslagService = DeltakerOppslagService(
            deltakerRepository = deltakerRepository,
            arrangorService = arrangorService,
        ),
        endringFraTiltakskoordinatorRepository = mockk(),
        forslagRepository = mockk(),
        deltakerStatusLagringService = DeltakerStatusLagringService(),
    )

    private val consumer = EnkeltplassDeltakerConsumer(
        deltakerRepository,
        deltakerService,
        gjennomforingRepository,
        navBrukerService,
        importertFraArenaRepository,
        unleashToggle,
        deltakerProducerService,
    )

    @BeforeEach
    fun setup() {
        every { deltakerProducer.produce(any()) } just Runs
        every { deltakerEksternV1Producer.produce(any()) } just Runs
        every { deltakerKafkaPayloadBuilder.buildDeltakerV1Record(any()) } returns mockk()
        every { deltakerKafkaPayloadBuilder.buildDeltakerEksternV1Record(any()) } returns mockk()
        every { deltakerKafkaPayloadBuilder.buildDeltakerV2Record(any()) } answers {
            val deltaker = firstArg<Deltaker>()
            mockk<DeltakerKafkaPayload> {
                every { sistEndret } returns deltaker.sistEndret
            }
        }
    }

    private fun mockArenaFlagsAndNavBruker(deltaker: Deltaker) {
        every { unleashToggle.skalLeseArenaDataForTiltakstype(Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING) } returns true
        every { unleashToggle.erKometMasterForTiltakstype(Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING) } returns false
        every { arrangorService.getFunksjonellArrangorForGjennomforing(any()) } answers {
            firstArg<Gjennomforing>().arrangor
        }
        coEvery { navBrukerService.get(deltaker.navBruker.personident) } returns Result.success(deltaker.navBruker)
    }

    @Test
    fun `consumeDeltaker - skalLeseArenaDataForTiltakstype=false - lagrer ikke enkeltplasser og produserer ikke til deltaker-v2 topic`() {
        // Arrange
        val deltakerListe = lagEnkeltplassDeltakerliste()
        TestRepository.insert(deltakerListe)

        val deltaker = lagArenaDeltaker(gjennomforing = deltakerListe)

        every { unleashToggle.skalLeseArenaDataForTiltakstype(Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING) } returns false

        // Act
        runTest {
            consumer.consumeDeltaker(toPayload(deltaker))
        }

        // Assert - når unleash-toggle er false returnerer consumer tidlig og ingenting skal skje
        // Sjekk at deltaker IKKE ble lagret
        deltakerRepository.get(deltaker.id).shouldBeNull()

        // Verifiser at ingen service-kall ble gjort
        coVerify(exactly = 0) { navBrukerService.get(any()) }
    }

    @Test
    fun `consumeDeltaker - gjennomføring er allerede lagret - lagrer enkeltplasser og produserer til deltaker-v2`() {
        // Arrange
        val deltakerListe = lagEnkeltplassDeltakerliste()
        TestRepository.insert(deltakerListe)

        val deltaker = lagArenaDeltaker(gjennomforing = deltakerListe)
        val registrertDato = LocalDateTime.now().minusYears(5)
        TestRepository.insert(deltaker.navBruker)

        val importertFraArena = lagImportertFraArenaHistorikk(deltaker)

        mockArenaFlagsAndNavBruker(deltaker)

        // Act
        runTest {
            consumer.consumeDeltaker(
                toPayload(
                    deltaker = deltaker,
                    registrertDato = registrertDato,
                ),
            )
        }

        // Assert - at consumer faktisk behandlet deltakeren
        coVerify(exactly = 1) { navBrukerService.get(deltaker.navBruker.personident) }

        val deltakerFromDb = deltakerRepository.get(deltaker.id).shouldNotBeNull()
        val publishedPayload = slot<DeltakerKafkaPayload>()
        verify(exactly = 1) { deltakerProducer.produce(capture(publishedPayload)) }
        publishedPayload.captured.sistEndret shouldBe deltakerFromDb.sistEndret

        assertSoftly(deltakerFromDb) {
            id shouldBe deltaker.id
            gjennomforing.id shouldBe deltaker.gjennomforing.id
            status.type shouldBe deltaker.status.type
            bakgrunnsinformasjon.shouldBeNull() // kommer fra payload
        }

        val importertFraArenaFromDb = importertFraArenaRepository.getForDeltaker(deltaker.id)
        assertSoftly(importertFraArenaFromDb.shouldNotBeNull()) {
            deltakerId shouldBe importertFraArena.importertFraArena.deltakerId
            deltakerVedImport.innsoktDato shouldBe registrertDato.toLocalDate()
            deltakerVedImport.status.type shouldBe importertFraArena.importertFraArena.deltakerVedImport.status.type
            deltakerVedImport.status.opprettet shouldBe deltakerFromDb.status.opprettet
            importertDato.shouldBeEqualTo(importertFraArena.importertFraArena.importertDato)
        }
    }

    @Test
    fun `consumeDeltaker - gjennomføring eksisterer ikke i db - kaster exception`() {
        // Arrange
        val deltakerListe = lagDeltakerliste(
            tiltakstype = lagTiltakstype(tiltakskode = Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING),
            oppmoteSted = null,
            pameldingType = GjennomforingPameldingType.DIREKTE_VEDTAK,
        )

        val deltaker = lagArenaDeltaker(gjennomforing = deltakerListe)
        tiltakRepository.upsert(deltakerListe.tiltakstype)
        TestRepository.insert(deltaker.navBruker)

        // Act & Assert
        runTest {
            val thrown = shouldThrow<IllegalStateException> {
                consumer.consumeDeltaker(toPayload(deltaker))
            }

            thrown.message shouldBe "Deltakerliste ${deltakerListe.id} ikke mottatt fra Mulighetsrommet ennå"
        }
    }

    @Test
    fun `consumeDeltaker - databasefeil ved oppslag av deltaker - kaster videre`() = runTest {
        // Arrange
        val deltakerliste = lagEnkeltplassDeltakerliste()
        val deltaker = lagArenaDeltaker(gjennomforing = deltakerliste)
        val databaseFeil = IllegalStateException("Database er utilgjengelig")
        val mockDeltakerRepository = mockk<DeltakerRepository>()
        val mockGjennomforingRepository = mockk<GjennomforingRepository>()
        val mockNavBrukerService = mockk<NavBrukerService>()
        val mockToggle = mockk<CommonUnleashToggle>()
        every { mockGjennomforingRepository.get(deltakerliste.id) } returns deltakerliste
        every { mockToggle.skalLeseArenaDataForTiltakstype(Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING) } returns true
        every { mockDeltakerRepository.get(deltaker.id) } throws databaseFeil
        val consumerWithMockedRepositories = EnkeltplassDeltakerConsumer(
            deltakerRepository = mockDeltakerRepository,
            deltakerService = mockk(),
            gjennomforingRepository = mockGjennomforingRepository,
            navBrukerService = mockNavBrukerService,
            importertFraArenaRepository = mockk(),
            unleashToggle = mockToggle,
            deltakerProducerService = mockk(),
        )

        // Act
        val kastetFeil = shouldThrow<IllegalStateException> {
            consumerWithMockedRepositories.consumeDeltaker(toPayload(deltaker))
        }

        // Assert
        kastetFeil.message shouldBe databaseFeil.message
        coVerify(exactly = 0) { mockNavBrukerService.get(any()) }
    }

    @Test
    fun `consumeDeltaker - eksisterende deltaker - status endres fra DELTAR til FULLFORT - oppdaterer og produserer`() {
        // Arrange
        val deltakerListe = lagEnkeltplassDeltakerliste()
        val deltaker = lagArenaDeltaker(gjennomforing = deltakerListe)

        val nyStatus = lagDeltakerStatus(
            statusType = DeltakerStatus.Type.FULLFORT,
            opprettet = LocalDate.now().atStartOfDay(),
        )

        val deltakerMedEndringer = deltaker.copy(
            status = nyStatus,
            sluttdato = LocalDate.now().minusDays(1),
        )

        TestRepository.insert(deltaker)
        tiltakRepository.upsert(deltakerListe.tiltakstype)

        val importertFraArena = lagImportertFraArenaHistorikk(deltakerMedEndringer)

        mockArenaFlagsAndNavBruker(deltaker)

        // Act
        runTest {
            consumer.consumeDeltaker(toPayload(deltakerMedEndringer))
        }

        // Assert - at consumer behandlet statusendringen
        coVerify(exactly = 1) { navBrukerService.get(deltaker.navBruker.personident) }

        val deltakerFromDb = deltakerRepository.get(deltaker.id).shouldNotBeNull()

        val expectedDeltaker = deltakerMedEndringer.copy(
            status = deltakerMedEndringer.status.copy(
                id = deltakerFromDb.status.id,
                opprettet = deltakerFromDb.status.opprettet,
            ),
            bakgrunnsinformasjon = null,
            sistEndret = deltakerFromDb.sistEndret,
            opprettet = deltakerFromDb.opprettet,
        )

        expectedDeltaker shouldBe deltakerFromDb

        val importertFraArenaFromDb = importertFraArenaRepository.getForDeltaker(deltaker.id)
        assertSoftly(importertFraArenaFromDb.shouldNotBeNull()) {
            deltakerId shouldBe importertFraArena.importertFraArena.deltakerId
            deltakerVedImport.status.type shouldBe importertFraArena.importertFraArena.deltakerVedImport.status.type
            importertDato.shouldBeEqualTo(importertFraArena.importertFraArena.importertDato)
        }
    }

    @Test
    fun `consumeDeltaker - eksisterende deltaker - samme status - andre endringer på deltaker - oppdaterer og produserer`() {
        // Arrange
        val deltakerListe = lagEnkeltplassDeltakerliste()
        val deltaker = lagArenaDeltaker(gjennomforing = deltakerListe)

        val deltakerMedEndringer = deltaker.copy(
            sluttdato = LocalDate.now().plusDays(1),
        )

        TestRepository.insert(deltaker)
        tiltakRepository.upsert(deltakerListe.tiltakstype)
        val importertFraArena = lagImportertFraArenaHistorikk(deltakerMedEndringer)

        mockArenaFlagsAndNavBruker(deltaker)

        // Act
        runTest {
            consumer.consumeDeltaker(toPayload(deltakerMedEndringer))
        }

        // Assert - at consumer behandlet endringene
        coVerify(exactly = 1) { navBrukerService.get(deltaker.navBruker.personident) }

        val deltakerFromDb = deltakerRepository.get(deltaker.id).shouldNotBeNull()

        val expectedDeltaker = deltakerMedEndringer.copy(
            status = deltakerMedEndringer.status.copy(
                id = deltakerFromDb.status.id,
                opprettet = deltakerFromDb.status.opprettet,
            ),
            bakgrunnsinformasjon = null,
            sistEndret = deltakerFromDb.sistEndret,
            opprettet = deltakerFromDb.opprettet,
        )

        expectedDeltaker shouldBe deltakerFromDb

        val importertFraArenaFromDb = importertFraArenaRepository.getForDeltaker(deltaker.id)
        assertSoftly(importertFraArenaFromDb.shouldNotBeNull()) {
            deltakerId shouldBe importertFraArena.importertFraArena.deltakerId
            deltakerVedImport.status.type shouldBe importertFraArena.importertFraArena.deltakerVedImport.status.type
            importertDato.shouldBeEqualTo(importertFraArena.importertFraArena.importertDato)
        }
    }

    companion object {
        @RegisterExtension
        val dbExtension = DatabaseTestExtension()

        private fun lagEnkeltplassDeltakerliste() = lagDeltakerliste(
            tiltakstype = lagTiltakstype(tiltakskode = Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING),
        )

        private fun lagArenaDeltaker(
            gjennomforing: Gjennomforing,
            statusOpprettet: LocalDateTime = LocalDateTime.now().minusWeeks(1),
            sistEndret: LocalDateTime = LocalDateTime.now().minusDays(1),
        ) = lagDeltaker(
            kilde = Kilde.ARENA,
            gjennomforing = gjennomforing,
            innhold = null,
            navBruker = lagNavBruker(navEnhetId = null, navVeilederId = null),
            status = lagDeltakerStatus(statusType = DeltakerStatus.Type.DELTAR, opprettet = statusOpprettet),
            sistEndret = sistEndret,
        )

        private fun lagImportertFraArenaHistorikk(deltaker: Deltaker) = DeltakerHistorikk.ImportertFraArena(
            importertFraArena = ImportertFraArena(
                deltakerId = deltaker.id,
                importertDato = LocalDateTime.now(),
                deltakerVedImport = deltaker.toDeltakerVedImport(LocalDate.now()),
            ),
        )

        private fun toPayload(
            deltaker: Deltaker,
            registrertDato: LocalDateTime = deltaker.opprettet,
            statusEndretDato: LocalDateTime = deltaker.status.gyldigFra,
            innsokBegrunnelse: String? = null,
        ) = EnkeltplassDeltakerPayload(
            id = deltaker.id,
            gjennomforingId = deltaker.gjennomforing.id,
            personIdent = deltaker.navBruker.personident,
            startDato = deltaker.startdato,
            sluttDato = deltaker.sluttdato,
            status = deltaker.status.type,
            statusAarsak = deltaker.status.aarsak?.type,
            dagerPerUke = deltaker.dagerPerUke,
            prosentDeltid = deltaker.deltakelsesprosent,
            registrertDato = registrertDato,
            statusEndretDato = statusEndretDato,
            innsokBegrunnelse = innsokBegrunnelse,
        )
    }
}
