package no.nav.amt.deltaker.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.Called
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifyOrder
import no.nav.amt.deltaker.extensions.tilVedtaksInformasjon
import no.nav.amt.deltaker.innbygger.toUtkastDto
import no.nav.amt.deltaker.job.DeltakerProgresjonHandler
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.utils.database.Database
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class DeltakerStatusOppdateringServiceTest {
    private val deltakerRepository = mockk<DeltakerRepository>()
    private val deltakerOppslagService = mockk<DeltakerOppslagService>()
    private val deltakerStatusLagringService = mockk<DeltakerStatusLagringService>()
    private val deltakerProducerService = mockk<DeltakerProducerService>()
    private val vedtakService = mockk<VedtakService>()
    private val distribuerEndringService = mockk<DistribuerEndringService>()
    private val service = DeltakerStatusOppdateringService(
        deltakerRepository = deltakerRepository,
        deltakerOppslagService = deltakerOppslagService,
        deltakerStatusLagringService = deltakerStatusLagringService,
        deltakerProducerService = deltakerProducerService,
        vedtakService = vedtakService,
        distribuerEndringService = distribuerEndringService,
    )

    @BeforeEach
    fun setup() {
        mockkObject(Database, DeltakerProgresjonHandler)
        every { Database.transaction<Any>(any()) } answers { firstArg<() -> Any>().invoke() }
        every { DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(any()) } returns emptyList()
        every { deltakerRepository.getDeltakereHvorSluttdatoHarPassert(any(), any()) } returns emptyList()
        every { deltakerRepository.getDeltakereSomDeltarPaAvsluttetDeltakerliste(any(), any()) } returns emptyList()
        every { deltakerRepository.skalHaStatusDeltar(any(), any()) } returns emptyList()
        every { deltakerRepository.upsert(any()) } just Runs
        every { deltakerStatusLagringService.lagreDeltakerStatus(any(), any(), any()) } answers { secondArg() }
        every { deltakerProducerService.produce(any<Deltaker>()) } just Runs
        every { distribuerEndringService.hendelseFraSystem(any(), any()) } just Runs
    }

    @AfterEach
    fun cleanup() = unmockkObject(Database, DeltakerProgresjonHandler)

    @Nested
    inner class AvsluttDeltakereTests {
        @Test
        fun `lagrer beregnet utfall og publiserer ferskt oppslag uten å starte transaksjon`() {
            // Arrange
            val deltaker = lagDeltaker()
            val utfall = deltaker.copy(status = lagDeltakerStatus(DeltakerStatus.Type.FULLFORT))
            val fraDatabase = utfall.copy(bakgrunnsinformasjon = "Oppdatert")
            val lagretDeltaker = slot<Deltaker>()
            val lagretStatus = slot<DeltakerStatus>()
            every { DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(listOf(deltaker)) } returns listOf(utfall)
            every { deltakerRepository.upsert(capture(lagretDeltaker)) } just Runs
            every { deltakerStatusLagringService.lagreDeltakerStatus(deltaker.id, capture(lagretStatus), true) } answers {
                secondArg()
            }
            every { deltakerOppslagService.getOrThrow(deltaker.id) } returns fraDatabase
            val forOppdatering = LocalDateTime.now()

            // Act
            service.avsluttDeltakere(listOf(deltaker))

            // Assert
            val etterOppdatering = LocalDateTime.now()
            lagretDeltaker.captured shouldBe utfall.copy(sistEndret = lagretDeltaker.captured.sistEndret)
            lagretDeltaker.captured.sistEndret.isBefore(forOppdatering) shouldBe false
            lagretDeltaker.captured.sistEndret.isAfter(etterOppdatering) shouldBe false
            lagretStatus.captured shouldBe utfall.status.copy(gyldigFra = lagretStatus.captured.gyldigFra)
            lagretStatus.captured.gyldigFra.isBefore(forOppdatering) shouldBe false
            lagretStatus.captured.gyldigFra.isAfter(etterOppdatering) shouldBe false
            verifyOrder {
                DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(listOf(deltaker))
                deltakerRepository.upsert(any())
                deltakerStatusLagringService.lagreDeltakerStatus(deltaker.id, any(), true)
                deltakerOppslagService.getOrThrow(deltaker.id)
                deltakerProducerService.produce(fraDatabase)
            }
            verify { listOf(Database, vedtakService, distribuerEndringService) wasNot Called }
        }

        @Test
        fun `oppdaterer alle utkastvedtak og systemhendelser før deltakerne lagres`() {
            // Arrange
            val deltakere = List(2) { lagDeltaker(status = lagDeltakerStatus(DeltakerStatus.Type.AVBRUTT_UTKAST)) }
            val vedtak = deltakere.map { lagVedtak(deltakerVedVedtak = it, gyldigTil = LocalDateTime.now()) }
            every { DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(deltakere) } returns deltakere
            deltakere.zip(vedtak).forEach { (deltaker, avbruttVedtak) ->
                every { vedtakService.avbrytVedtakVedAvsluttetDeltakerliste(deltaker) } returns avbruttVedtak
                every { deltakerOppslagService.getOrThrow(deltaker.id) } returns deltaker
            }

            // Act
            service.avsluttDeltakere(deltakere)

            // Assert
            verifyOrder {
                vedtakService.avbrytVedtakVedAvsluttetDeltakerliste(deltakere[0])
                distribuerEndringService.hendelseFraSystem(deltakere[0], any())
                vedtakService.avbrytVedtakVedAvsluttetDeltakerliste(deltakere[1])
                distribuerEndringService.hendelseFraSystem(deltakere[1], any())
                deltakerRepository.upsert(match { it.id == deltakere[0].id })
                deltakerProducerService.produce(deltakere[0])
                deltakerRepository.upsert(match { it.id == deltakere[1].id })
                deltakerProducerService.produce(deltakere[1])
            }
            deltakere.zip(vedtak).forEach { (deltaker, avbruttVedtak) ->
                verify(exactly = 1) {
                    deltakerRepository.upsert(
                        match { it.id == deltaker.id && it.vedtaksinformasjon == avbruttVedtak.tilVedtaksInformasjon() },
                    )
                    distribuerEndringService.hendelseFraSystem(
                        deltaker,
                        withArg { it(deltaker.toUtkastDto()) shouldBe HendelseType.AvbrytUtkast(deltaker.toUtkastDto()) },
                    )
                }
            }
        }

        @Test
        fun `skriver ingenting når beregningen ikke gir avsluttende utfall`() {
            // Arrange
            val deltakere = listOf(lagDeltaker())

            // Act
            service.avsluttDeltakere(deltakere)

            // Assert
            verify(exactly = 1) { DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(deltakere) }
            verify {
                listOf(
                    deltakerRepository,
                    deltakerStatusLagringService,
                    deltakerOppslagService,
                    deltakerProducerService,
                    vedtakService,
                    distribuerEndringService,
                    Database,
                ) wasNot Called
            }
        }

        @Test
        fun `kaster beregningsfeil videre uten å lagre`() {
            // Arrange
            val feil = IllegalStateException("Kunne ikke beregne status")
            every { DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(any()) } throws feil

            // Act
            val kastet = shouldThrow<IllegalStateException> { service.avsluttDeltakere(listOf(lagDeltaker())) }

            // Assert
            kastet shouldBe feil
            verify { listOf(deltakerRepository, deltakerStatusLagringService, deltakerProducerService) wasNot Called }
        }

        @Test
        fun `kaster vedtaksfeil videre før hendelse og deltakerlagring`() {
            // Arrange
            val deltaker = lagDeltaker(status = lagDeltakerStatus(DeltakerStatus.Type.AVBRUTT_UTKAST))
            val feil = IllegalStateException("Kunne ikke avbryte vedtak")
            every { DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(any()) } returns listOf(deltaker)
            every { vedtakService.avbrytVedtakVedAvsluttetDeltakerliste(deltaker) } throws feil

            // Act
            val kastet = shouldThrow<IllegalStateException> { service.avsluttDeltakere(listOf(deltaker)) }

            // Assert
            kastet shouldBe feil
            verify { listOf(distribuerEndringService, deltakerRepository, deltakerStatusLagringService) wasNot Called }
        }

        @Test
        fun `stopper avslutningen ved statuslagringsfeil uten å publisere eller behandle neste deltaker`() {
            // Arrange
            val deltakere = List(2) { lagDeltaker() }
            val feil = IllegalStateException("Kunne ikke lagre status")
            every { DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(deltakere) } returns deltakere
            every { deltakerStatusLagringService.lagreDeltakerStatus(deltakere[0].id, any(), true) } throws feil

            // Act
            val kastet = shouldThrow<IllegalStateException> { service.avsluttDeltakere(deltakere) }

            // Assert
            kastet shouldBe feil
            verify(exactly = 1) { deltakerRepository.upsert(match { it.id == deltakere[0].id }) }
            verify(exactly = 0) { deltakerRepository.upsert(match { it.id == deltakere[1].id }) }
            verify { listOf(deltakerOppslagService, deltakerProducerService) wasNot Called }
        }
    }

    @Nested
    inner class OppdaterDeltakerStatuserTests {
        @Test
        fun `avslutter deltakere før overganger til DELTAR`() {
            // Arrange
            val avsluttet = lagDeltaker()
            val starter = lagDeltaker()
            val gjeldendeStatus = lagDeltakerStatus(DeltakerStatus.Type.DELTAR)
            var iTransaksjon = false
            every { Database.transaction<Any>(any()) } answers {
                iTransaksjon shouldBe false
                iTransaksjon = true
                try {
                    firstArg<() -> Any>().invoke()
                } finally {
                    iTransaksjon = false
                }
            }
            every { deltakerRepository.getDeltakereHvorSluttdatoHarPassert(any(), any()) } returns listOf(avsluttet)
            every { deltakerRepository.getDeltakereSomDeltarPaAvsluttetDeltakerliste(any(), any()) } returns emptyList()
            every { DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(listOf(avsluttet)) } answers {
                iTransaksjon shouldBe true
                listOf(avsluttet)
            }
            every { deltakerOppslagService.getOrThrow(avsluttet.id) } returns avsluttet
            every { deltakerRepository.skalHaStatusDeltar(any(), any()) } answers {
                iTransaksjon shouldBe false
                listOf(starter)
            }
            every {
                deltakerStatusLagringService.lagreDeltakerStatus(starter.id, match { it.type == DeltakerStatus.Type.DELTAR }, true)
            } answers {
                iTransaksjon shouldBe true
                gjeldendeStatus
            }
            every { deltakerProducerService.produce(any<Deltaker>()) } answers { iTransaksjon shouldBe true }

            // Act
            service.oppdaterDeltakerStatuser()

            // Assert
            verifyOrder {
                deltakerRepository.getDeltakereHvorSluttdatoHarPassert(any(), any())
                DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(listOf(avsluttet))
                deltakerProducerService.produce(avsluttet)
                deltakerRepository.getDeltakereSomDeltarPaAvsluttetDeltakerliste(any(), any())
                deltakerRepository.skalHaStatusDeltar(any(), any())
                deltakerStatusLagringService.lagreDeltakerStatus(starter.id, any(), true)
                deltakerProducerService.produce(starter.copy(status = gjeldendeStatus))
            }
            verify(exactly = 2) { Database.transaction<Any>(any()) }
            verify(exactly = 1) {
                DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(listOf(avsluttet))
                deltakerStatusLagringService.lagreDeltakerStatus(starter.id, any(), true)
                deltakerProducerService.produce(starter.copy(status = gjeldendeStatus))
            }
            verify(exactly = 0) {
                deltakerRepository.upsert(match { it.id == starter.id })
                deltakerOppslagService.getOrThrow(starter.id)
            }
        }

        @Test
        fun `ekskluderer deltaker med avslutningsfeil fra overgang til DELTAR`() {
            // Arrange
            val deltaker = lagDeltaker()
            val feil = IllegalStateException("Kunne ikke avslutte")
            every { deltakerRepository.getDeltakereHvorSluttdatoHarPassert(any(), any()) } returns listOf(deltaker)
            every { DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(listOf(deltaker)) } throws feil
            every { deltakerRepository.getDeltakereSomDeltarPaAvsluttetDeltakerliste(any(), any()) } returns emptyList()
            every { deltakerRepository.skalHaStatusDeltar(any(), any()) } returns emptyList()

            // Act
            service.oppdaterDeltakerStatuser()

            // Assert
            verify(exactly = 1) { Database.transaction<Any>(any()) }
            verify { deltakerRepository.skalHaStatusDeltar(setOf(deltaker.id), any()) }
            verify { listOf(deltakerStatusLagringService, deltakerProducerService) wasNot Called }
        }

        @Test
        fun `fortsetter med neste deltaker når statuslagring for DELTAR feiler`() {
            // Arrange
            val deltakere = List(2) { lagDeltaker() }
            every { deltakerRepository.skalHaStatusDeltar(any(), any()) } returns deltakere
            every {
                deltakerStatusLagringService.lagreDeltakerStatus(deltakere[0].id, any(), true)
            } throws IllegalStateException("Kunne ikke lagre status")

            // Act
            service.oppdaterDeltakerStatuser()

            // Assert
            verify(exactly = 2) { Database.transaction<Any>(any()) }
            verify(exactly = 0) { deltakerProducerService.produce(match<Deltaker> { it.id == deltakere[0].id }) }
            verify(exactly = 1) {
                deltakerProducerService.produce(
                    match<Deltaker> { it.id == deltakere[1].id && it.status.type == DeltakerStatus.Type.DELTAR },
                )
            }
        }

        @Test
        fun `fortsetter med neste deltaker når publisering av DELTAR feiler`() {
            // Arrange
            val deltakere = List(2) { lagDeltaker() }
            every { deltakerRepository.skalHaStatusDeltar(any(), any()) } returns deltakere
            every {
                deltakerProducerService.produce(match<Deltaker> { it.id == deltakere[0].id })
            } throws IllegalStateException("Kunne ikke publisere")

            // Act
            service.oppdaterDeltakerStatuser()

            // Assert
            verify(exactly = 2) { Database.transaction<Any>(any()) }
            verifyOrder {
                deltakerStatusLagringService.lagreDeltakerStatus(deltakere[0].id, any(), true)
                deltakerProducerService.produce(match<Deltaker> { it.id == deltakere[0].id })
                deltakerStatusLagringService.lagreDeltakerStatus(deltakere[1].id, any(), true)
                deltakerProducerService.produce(match<Deltaker> { it.id == deltakere[1].id })
            }
        }

        @Test
        fun `kaster oppslagsfeil videre før transaksjon og skriving`() {
            // Arrange
            val feil = IllegalStateException("Kunne ikke hente deltakere")
            every { deltakerRepository.getDeltakereHvorSluttdatoHarPassert(any(), any()) } throws feil

            // Act
            val kastet = shouldThrow<IllegalStateException> { service.oppdaterDeltakerStatuser() }

            // Assert
            kastet shouldBe feil
            verify {
                listOf(Database, DeltakerProgresjonHandler, deltakerStatusLagringService, deltakerProducerService) wasNot Called
            }
        }
    }
}
