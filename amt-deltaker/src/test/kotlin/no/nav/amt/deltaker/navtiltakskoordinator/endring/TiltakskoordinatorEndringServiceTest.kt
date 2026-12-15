package no.nav.amt.deltaker.navtiltakskoordinator.endring

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.Called
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navtiltakskoordinator.EndringFraTiltakskoordinatorRepository
import no.nav.amt.deltaker.navtiltakskoordinator.TiltakskoordinatorEndringService
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerlisteMedTrengerGodkjenning
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.tiltakskoordinator.EndringFraTiltakskoordinator
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate

class TiltakskoordinatorEndringServiceTest {
    private val deltakerService = mockk<DeltakerService>()
    private val endringFraTiltakskoordinatorRepository = mockk<EndringFraTiltakskoordinatorRepository>()
    private val deltakerProducerService = mockk<DeltakerProducerService>()
    private val distribuerEndringService = mockk<DistribuerEndringService>()
    private val vedtakService = mockk<VedtakService>()
    private val service = TiltakskoordinatorEndringService(
        deltakerService = deltakerService,
        endringFraTiltakskoordinatorRepository = endringFraTiltakskoordinatorRepository,
        deltakerProducerService = deltakerProducerService,
        distribuerEndringService = distribuerEndringService,
        vedtakService = vedtakService,
    )
    private val navEnhet = lagNavEnhet()
    private val navAnsatt = lagNavAnsatt(navEnhetId = navEnhet.id)
    private val deltakerInTest = lagDeltaker(
        gjennomforing = lagDeltakerlisteMedTrengerGodkjenning(),
        status = lagDeltakerStatus(DeltakerStatus.Type.SOKT_INN),
        startdato = null,
        sluttdato = null,
    )
    private val deltakerTilLagring = slot<Deltaker>()
    private val lagredeEndringer = slot<List<EndringFraTiltakskoordinator>>()

    @BeforeEach
    fun setup() {
        every {
            deltakerService.transactionalDeltakerUpsert(capture(deltakerTilLagring), any(), any(), any(), any())
        } answers {
            val afterDeltakerUpsert = lastArg<(Deltaker) -> Deltaker>()
            runCatching { afterDeltakerUpsert(firstArg()) }
        }
        every { endringFraTiltakskoordinatorRepository.insert(capture(lagredeEndringer)) } just Runs
        every { vedtakService.navFattVedtak(any(), any(), any()) } returns mockk()
        every { deltakerProducerService.produce(any()) } just Runs
        every { distribuerEndringService.produserHendelseFraTiltaksansvarlig(any(), any(), any(), any()) } just Runs
    }

    @Nested
    inner class OppdaterDeltakerTests {
        @Test
        fun `lagrer ventelisteendring og publiserer i riktig rekkefølge`() {
            // Arrange
            val deltaker = deltakerInTest.copy(
                startdato = LocalDate.now().minusMonths(1),
                sluttdato = LocalDate.now().plusMonths(1),
            )
            val endringsType = EndringFraTiltakskoordinator.SettPaaVenteliste

            // Act
            val resultat = service.oppdaterDeltaker(deltaker, endringsType, navAnsatt, navEnhet)

            // Assert
            val oppdatertDeltaker = deltakerTilLagring.captured
            val lagretEndring = lagredeEndringer.captured.single()
            assertSoftly {
                resultat.deltakerId shouldBe deltaker.id
                resultat.isSuccess shouldBe true
                resultat.exception shouldBe null
                oppdatertDeltaker.status.type shouldBe DeltakerStatus.Type.VENTELISTE
                oppdatertDeltaker.startdato shouldBe null
                oppdatertDeltaker.sluttdato shouldBe null
                lagretEndring.deltakerId shouldBe deltaker.id
                lagretEndring.endring shouldBe endringsType
                lagretEndring.endretAv shouldBe navAnsatt.id
                lagretEndring.endretAvEnhet shouldBe navEnhet.id
            }
            verifyOrder {
                deltakerService.transactionalDeltakerUpsert(oppdatertDeltaker, true, null, any(), any())
                endringFraTiltakskoordinatorRepository.insert(listOf(lagretEndring))
                deltakerProducerService.produce(oppdatertDeltaker)
                distribuerEndringService.produserHendelseFraTiltaksansvarlig(oppdatertDeltaker, navAnsatt, navEnhet, endringsType)
            }
            verify { vedtakService wasNot Called }
        }

        @Test
        fun `beholder flagget for uendret sluttdato ved deling med arrangør`() {
            // Arrange
            val endringsType = EndringFraTiltakskoordinator.DelMedArrangor

            // Act
            val resultat = service.oppdaterDeltaker(deltakerInTest, endringsType, navAnsatt, navEnhet)

            // Assert
            resultat.isSuccess shouldBe true
            deltakerTilLagring.captured.erManueltDeltMedArrangor shouldBe true
            verify(exactly = 1) {
                deltakerService.transactionalDeltakerUpsert(deltakerTilLagring.captured, false, null, any(), any())
            }
            verify { vedtakService wasNot Called }
        }

        @Test
        fun `fatter vedtak før publisering ved tildeling av plass til Komet-deltaker`() {
            // Arrange
            val endringsType = EndringFraTiltakskoordinator.TildelPlass

            // Act
            val resultat = service.oppdaterDeltaker(deltakerInTest, endringsType, navAnsatt, navEnhet)

            // Assert
            resultat.isSuccess shouldBe true
            resultat.exception shouldBe null
            val oppdatertDeltaker = deltakerTilLagring.captured
            oppdatertDeltaker.status.type shouldBe DeltakerStatus.Type.VENTER_PA_OPPSTART
            verifyOrder {
                endringFraTiltakskoordinatorRepository.insert(lagredeEndringer.captured)
                vedtakService.navFattVedtak(oppdatertDeltaker, navAnsatt, navEnhet)
                deltakerProducerService.produce(oppdatertDeltaker)
                distribuerEndringService.produserHendelseFraTiltaksansvarlig(oppdatertDeltaker, navAnsatt, navEnhet, endringsType)
            }
            verify(exactly = 1) { vedtakService.navFattVedtak(oppdatertDeltaker, navAnsatt, navEnhet) }
        }

        @Test
        fun `fatter ikke vedtak ved tildeling av plass til Arena-deltaker`() {
            // Arrange
            val deltaker = deltakerInTest.copy(kilde = Kilde.ARENA)
            val endringsType = EndringFraTiltakskoordinator.TildelPlass

            // Act
            val resultat = service.oppdaterDeltaker(deltaker, endringsType, navAnsatt, navEnhet)

            // Assert
            resultat.isSuccess shouldBe true
            verify { vedtakService wasNot Called }
            verify(exactly = 1) { endringFraTiltakskoordinatorRepository.insert(any()) }
            verify(exactly = 1) { deltakerProducerService.produce(deltakerTilLagring.captured) }
            verify(exactly = 1) {
                distribuerEndringService.produserHendelseFraTiltaksansvarlig(deltakerTilLagring.captured, navAnsatt, navEnhet, endringsType)
            }
        }

        @Test
        fun `bruker innlest deltaker ved vedtaksfatting og publisering`() {
            // Arrange
            val endringsType = EndringFraTiltakskoordinator.TildelPlass
            val innlestDeltaker = deltakerInTest.copy(
                status = lagDeltakerStatus(DeltakerStatus.Type.VENTER_PA_OPPSTART),
                bakgrunnsinformasjon = "Oppdatert bakgrunnsinformasjon fra databasen",
            )
            every {
                deltakerService.transactionalDeltakerUpsert(any(), any(), any(), any(), any())
            } answers {
                val afterDeltakerUpsert = lastArg<(Deltaker) -> Deltaker>()
                Result.success(afterDeltakerUpsert(innlestDeltaker))
            }

            // Act
            val resultat = service.oppdaterDeltaker(deltakerInTest, endringsType, navAnsatt, navEnhet)

            // Assert
            resultat.deltakerId shouldBe innlestDeltaker.id
            resultat.isSuccess shouldBe true
            verify(exactly = 1) { vedtakService.navFattVedtak(innlestDeltaker, navAnsatt, navEnhet) }
            verify(exactly = 1) { deltakerProducerService.produce(innlestDeltaker) }
            verify(exactly = 1) {
                distribuerEndringService.produserHendelseFraTiltaksansvarlig(innlestDeltaker, navAnsatt, navEnhet, endringsType)
            }
        }

        @Test
        fun `returnerer feilresultat uten lagring når deltakeren allerede står på venteliste`() {
            // Arrange
            val deltaker = deltakerInTest.copy(status = lagDeltakerStatus(DeltakerStatus.Type.VENTELISTE))

            // Act
            val resultat = service.oppdaterDeltaker(deltaker, EndringFraTiltakskoordinator.SettPaaVenteliste, navAnsatt, navEnhet)

            // Assert
            resultat.deltakerId shouldBe deltaker.id
            resultat.isSuccess shouldBe false
            resultat.exception.shouldBeInstanceOf<IllegalStateException>().message shouldBe "Ingen gyldig deltakerendring"
            verify {
                listOf(
                    deltakerService,
                    endringFraTiltakskoordinatorRepository,
                    vedtakService,
                    deltakerProducerService,
                    distribuerEndringService,
                ) wasNot Called
            }
        }

        @Test
        fun `returnerer feil fra deltakertransaksjonen uten publisering`() {
            // Arrange
            val feil = IllegalStateException("Kunne ikke lagre deltaker")
            every {
                deltakerService.transactionalDeltakerUpsert(any(), any(), any(), any(), any())
            } returns Result.failure(feil)

            // Act
            val resultat = service.oppdaterDeltaker(deltakerInTest, EndringFraTiltakskoordinator.SettPaaVenteliste, navAnsatt, navEnhet)

            // Assert
            resultat.deltakerId shouldBe deltakerInTest.id
            resultat.isSuccess shouldBe false
            resultat.exception shouldBe feil
            verify {
                listOf(
                    endringFraTiltakskoordinatorRepository,
                    vedtakService,
                    deltakerProducerService,
                    distribuerEndringService,
                ) wasNot Called
            }
        }

        @Test
        fun `stopper før vedtak og publisering når endringshistorikken ikke kan lagres`() {
            // Arrange
            val feil = IllegalStateException("Kunne ikke lagre endringen")
            every { endringFraTiltakskoordinatorRepository.insert(any()) } throws feil

            // Act
            val resultat = service.oppdaterDeltaker(deltakerInTest, EndringFraTiltakskoordinator.TildelPlass, navAnsatt, navEnhet)

            // Assert
            resultat.deltakerId shouldBe deltakerInTest.id
            resultat.isSuccess shouldBe false
            resultat.exception shouldBe feil
            verify { listOf(vedtakService, deltakerProducerService, distribuerEndringService) wasNot Called }
        }

        @Test
        fun `stopper før publisering når vedtaksfatting feiler`() {
            // Arrange
            val feil = IllegalStateException("Kunne ikke fatte vedtak")
            every { vedtakService.navFattVedtak(any(), any(), any()) } throws feil

            // Act
            val resultat = service.oppdaterDeltaker(deltakerInTest, EndringFraTiltakskoordinator.TildelPlass, navAnsatt, navEnhet)

            // Assert
            resultat.deltakerId shouldBe deltakerInTest.id
            resultat.isSuccess shouldBe false
            resultat.exception shouldBe feil
            verify(exactly = 1) { endringFraTiltakskoordinatorRepository.insert(any()) }
            verify { listOf(deltakerProducerService, distribuerEndringService) wasNot Called }
        }

        @Test
        fun `lar manglende startdato kaste før transaksjonen starter`() {
            // Arrange
            val deltaker = deltakerInTest.copy(gjennomforing = deltakerInTest.gjennomforing.copy(startDato = null))

            // Act
            val feil = shouldThrow<IllegalStateException> {
                service.oppdaterDeltaker(deltaker, EndringFraTiltakskoordinator.TildelPlass, navAnsatt, navEnhet)
            }

            // Assert
            feil.message shouldBe "Kursdeltaker mangler startdato"
            verify {
                listOf(
                    deltakerService,
                    endringFraTiltakskoordinatorRepository,
                    vedtakService,
                    deltakerProducerService,
                    distribuerEndringService,
                ) wasNot Called
            }
        }
    }
}
