package no.nav.amt.deltaker.kafka

import io.kotest.matchers.shouldBe
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.job.DeltakerProgresjonHandler
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.model.Gjennomforing
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DeltakerStatusOppdateringService
import no.nav.amt.deltaker.tiltak.TiltakRepository
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorService
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerlistePayload
import no.nav.amt.deltaker.utils.data.TestData.lagEnkeltplassDeltakerlistePayload
import no.nav.amt.deltaker.utils.data.TestData.lagTiltakstype
import no.nav.amt.deltaker.veileder.KladdService
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltakerliste.GjennomforingPameldingType
import no.nav.amt.lib.models.deltakerliste.GjennomforingStatusType
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.models.kafka.AmtGjennomforingPayload
import no.nav.amt.lib.outbox.OutboxRecord
import no.nav.amt.lib.testing.utils.TestData.lagArrangor
import no.nav.amt.lib.utils.database.Database
import no.nav.amt.lib.utils.objectMapper
import no.nav.amt.lib.utils.unleash.CommonUnleashToggle
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class GjennomforingConsumerTest {
    private val gjennomforingRepository = mockk<GjennomforingRepository>()
    private val deltakerRepository = mockk<DeltakerRepository>()
    private val tiltakRepository = mockk<TiltakRepository>()
    private val arrangorService = mockk<ArrangorService>()
    private val deltakerService = mockk<DeltakerService>()
    private val deltakerStatusOppdateringService = mockk<DeltakerStatusOppdateringService>()
    private val deltakerProducerService = mockk<DeltakerProducerService>()
    private val kladdService = mockk<KladdService>()
    private val amtGjennomforingProducer = mockk<AmtGjennomforingProducer>()
    private val unleashToggle = mockk<CommonUnleashToggle>()

    private val consumer = GjennomforingConsumer(
        gjennomforingRepository = gjennomforingRepository,
        deltakerRepository = deltakerRepository,
        tiltakRepository = tiltakRepository,
        arrangorService = arrangorService,
        deltakerService = deltakerService,
        deltakerStatusOppdateringService = deltakerStatusOppdateringService,
        deltakerProducerService = deltakerProducerService,
        kladdService = kladdService,
        amtGjennomforingProducer = amtGjennomforingProducer,
        unleashToggle = unleashToggle,
    )

    @BeforeEach
    fun setup() {
        clearAllMocks()

        mockkObject(Database)
        mockkObject(DeltakerProgresjonHandler)
        every { Database.transaction<Any>(any()) } answers {
            firstArg<() -> Any>().invoke()
        }
        every { DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(any()) } answers { firstArg() }
        every { unleashToggle.skalLeseGjennomforing(any<String>()) } returns true

        coEvery { arrangorService.hentArrangor(any<String>()) } answers {
            lagArrangor(organisasjonsnummer = firstArg())
        }

        every { tiltakRepository.get(any<Tiltakskode>()) } answers {
            lagTiltakstype(tiltakskode = firstArg())
        }

        every { gjennomforingRepository.upsert(any<Gjennomforing>()) } just runs
        every { deltakerRepository.getAntallDeltakereForDeltakerliste(any()) } returns 0
        every { deltakerRepository.getKladderForDeltakerliste(any()) } returns emptyList()
        every { deltakerProducerService.produce(any<Deltaker>(), any<Boolean>()) } just runs
        every { deltakerProducerService.produce(any<Deltaker>()) } just runs
        every { deltakerStatusOppdateringService.avsluttDeltaker(any<Deltaker>()) } just runs
        every { kladdService.slettKladd(any()) } just runs
        every { amtGjennomforingProducer.produce(any()) } just runs
        every { amtGjennomforingProducer.produceTombstone(any()) } returns mockk<OutboxRecord>()
    }

    @AfterEach
    fun cleanup() = unmockkObject(Database, DeltakerProgresjonHandler)

    private fun stubEksisterendeDeltakerliste(gjennomforing: Gjennomforing) {
        gjennomforing.arrangor?.let { arrangor ->
            coEvery { arrangorService.hentArrangor(arrangor.organisasjonsnummer) } returns arrangor
        }
        every { gjennomforingRepository.get(gjennomforing.id) } returns gjennomforing
    }

    private suspend fun consumePayloadFor(gjennomforing: Gjennomforing) {
        val payload = when (gjennomforing.gjennomforingstype) {
            GjennomforingType.Enkeltplass -> lagEnkeltplassDeltakerlistePayload(
                gjennomforing = gjennomforing.copy(
                    pameldingstype = GjennomforingPameldingType.TRENGER_GODKJENNING,
                ),
            ).copy(
                id = gjennomforing.id,
                status = gjennomforing.status,
            )

            GjennomforingType.Gruppe -> lagDeltakerlistePayload(gjennomforing = gjennomforing)
        }

        consumer.consume(
            key = gjennomforing.id,
            value = objectMapper.writeValueAsString(payload),
        )
    }

    @Nested
    inner class PubliserEnkeltplassDeltakerTest {
        @Test
        fun `skal produsere deltaker når gjennomføring er enkeltplass i KLADD`() {
            // Arrange
            val enkeltplassDeltakerliste = lagEnkeltplassDeltakerliste()
            val deltaker = lagDeltaker(
                gjennomforing = enkeltplassDeltakerliste,
            )
            every { deltakerRepository.getEnkeltplassdeltakerOrThrow(enkeltplassDeltakerliste.id) } returns deltaker

            // Act
            consumer.publiserEnkeltplassDeltaker(enkeltplassDeltakerliste)

            // Assert
            verify { deltakerProducerService.produce(deltaker) }
        }

        @Test
        fun `skal ikke hente eller produsere deltaker når gjennomføring ikke er KLADD`() {
            // Arrange
            val enkeltplassDeltakerliste = lagEnkeltplassDeltakerliste(GjennomforingStatusType.GJENNOMFORES)

            // Act
            consumer.publiserEnkeltplassDeltaker(enkeltplassDeltakerliste)

            // Assert
            verify(exactly = 0) { deltakerRepository.getEnkeltplassdeltakerOrThrow(any()) }
            verify(exactly = 0) { deltakerProducerService.produce(any<Deltaker>()) }
        }

        @Test
        fun `skal ikke gjøre noe for gruppedeltakerliste`() {
            // Arrange
            val gruppeDeltakerliste = lagGruppeDeltakerliste()

            // Act
            consumer.publiserEnkeltplassDeltaker(gruppeDeltakerliste)

            // Assert
            verify(exactly = 0) { deltakerRepository.getEnkeltplassdeltakerOrThrow(any()) }
            verify(exactly = 0) { deltakerProducerService.produce(any<Deltaker>()) }
        }
    }

    @Nested
    inner class GruppeGjennomforingTest {
        @Test
        fun `skal ikke kalle handterDeltakere for Arena-enkeltplass tiltakskoder`() = runTest {
            // Arrange
            val gruppeDeltakerliste = lagGruppeDeltakerliste()
            val arenaEnkeltplassTiltakstype = lagTiltakstype(
                tiltakskode = Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING,
            )

            every { tiltakRepository.get(any()) } returns arenaEnkeltplassTiltakstype
            stubEksisterendeDeltakerliste(gruppeDeltakerliste)

            // Act
            consumePayloadFor(gruppeDeltakerliste)

            // Assert
            verify(exactly = 0) { deltakerStatusOppdateringService.avsluttDeltaker(any()) }
        }

        @Test
        fun `skal kalle handterDeltakere for ordinære gruppetiltakskoder`() = runTest {
            // Arrange
            val aktivGruppeDeltakerliste = lagGruppeDeltakerliste()
            val avbruttGruppeDeltakerliste = lagGruppeDeltakerliste(
                status = GjennomforingStatusType.AVBRUTT,
            ).copy(id = aktivGruppeDeltakerliste.id)
            val deltaker = lagDeltaker(gjennomforing = aktivGruppeDeltakerliste)
            val deltaker2 = lagDeltaker(gjennomforing = aktivGruppeDeltakerliste)

            every { tiltakRepository.get(any()) } returns
                lagTiltakstype(tiltakskode = Tiltakskode.ARBEIDSFORBEREDENDE_TRENING)
            stubEksisterendeDeltakerliste(aktivGruppeDeltakerliste)
            every {
                deltakerRepository.getDeltakereForAvsluttetDeltakerliste(aktivGruppeDeltakerliste.id)
            } returns listOf(deltaker, deltaker2)

            // Act
            consumePayloadFor(avbruttGruppeDeltakerliste)

            // Assert
            verify(exactly = 1) {
                DeltakerProgresjonHandler.getAvsluttendeStatusUtfall(
                    match { deltakere ->
                        deltakere.map { it.id }.toSet() == setOf(deltaker.id, deltaker2.id)
                    },
                )
            }
            verify { deltakerStatusOppdateringService.avsluttDeltaker(match { it.id == deltaker.id }) }
            verify { deltakerStatusOppdateringService.avsluttDeltaker(match { it.id == deltaker2.id }) }
        }

        @Test
        fun `skal avslutte deltakere når gruppedeltakerliste blir avbrutt`() = runTest {
            // Arrange
            val aktivGruppeDeltakerliste = lagGruppeDeltakerliste()
            val avbruttGruppeDeltakerliste = lagGruppeDeltakerliste(
                status = GjennomforingStatusType.AVBRUTT,
            ).copy(id = aktivGruppeDeltakerliste.id)
            val deltaker = lagDeltaker(gjennomforing = aktivGruppeDeltakerliste)

            every { tiltakRepository.get(any()) } returns lagTiltakstype()
            stubEksisterendeDeltakerliste(aktivGruppeDeltakerliste)
            every { deltakerRepository.getDeltakereForAvsluttetDeltakerliste(aktivGruppeDeltakerliste.id) } returns listOf(deltaker)

            // Act
            consumePayloadFor(avbruttGruppeDeltakerliste)

            // Assert
            verify { deltakerStatusOppdateringService.avsluttDeltaker(any()) }
        }

        @Test
        fun `skal slette kun kladder når gruppedeltakerliste blir avbrutt`() = runTest {
            // Arrange
            val aktivGruppeDeltakerliste = lagGruppeDeltakerliste()
            val avbruttGruppeDeltakerliste = lagGruppeDeltakerliste(
                status = GjennomforingStatusType.AVBRUTT,
            ).copy(id = aktivGruppeDeltakerliste.id)

            val kladd = lagDeltaker(
                gjennomforing = aktivGruppeDeltakerliste,
                status = lagDeltakerStatus(DeltakerStatus.Type.KLADD),
            )
            val aktivDeltaker = lagDeltaker(
                gjennomforing = aktivGruppeDeltakerliste,
                status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
            )

            stubEksisterendeDeltakerliste(aktivGruppeDeltakerliste)
            every { deltakerRepository.getKladderForDeltakerliste(avbruttGruppeDeltakerliste.id) } returns listOf(kladd)
            every { deltakerRepository.getDeltakereForAvsluttetDeltakerliste(aktivGruppeDeltakerliste.id) } returns emptyList()

            // Act
            consumePayloadFor(avbruttGruppeDeltakerliste)

            // Assert - kun KLADD slettes
            verify(exactly = 1) { kladdService.slettKladd(kladd.id) }
            verify(exactly = 0) { kladdService.slettKladd(aktivDeltaker.id) }
            // Assert - listeoppdateringen fullfører fortsatt
            verify { gjennomforingRepository.upsert(any<Gjennomforing>()) }
        }
    }

    @Nested
    inner class UnchangedGjennomforingTest {
        @Test
        fun `skal ikke håndtere deltakere hvis deltakerlisten er uendret`() = runTest {
            // Arrange
            val deltakerliste = lagGruppeDeltakerliste()

            stubEksisterendeDeltakerliste(deltakerliste)

            // Act
            consumePayloadFor(deltakerliste)

            // Assert
            verify(exactly = 0) { deltakerStatusOppdateringService.avsluttDeltaker(any()) }
            verify(exactly = 0) { deltakerProducerService.produce(any<Deltaker>(), any()) }
        }

        @Test
        fun `skal publisere enkeltplassdeltaker selv om deltakerlisten er uendret`() = runTest {
            // Arrange
            val enkeltplassDeltakerliste = lagEnkeltplassDeltakerliste()
            val deltaker = lagDeltaker(
                gjennomforing = enkeltplassDeltakerliste,
                status = lagDeltakerStatus(statusType = DeltakerStatus.Type.SOKT_INN),
            )

            stubEksisterendeDeltakerliste(enkeltplassDeltakerliste)
            every { deltakerRepository.getEnkeltplassdeltakerOrThrow(enkeltplassDeltakerliste.id) } returns deltaker

            // Act
            consumePayloadFor(enkeltplassDeltakerliste)

            // Assert — publiserEnkeltplassDeltaker is called even though deltakerliste is unchanged
            verify { deltakerProducerService.produce(deltaker) }
            // Assert — handterDeltakere is NOT called
            verify(exactly = 0) { deltakerStatusOppdateringService.avsluttDeltaker(any()) }
        }
    }

    @Nested
    inner class AvgrensSluttdatoerTilTest {
        @Test
        fun `avgrensSluttdatoerTil - deltaker har senere sluttdato enn deltakerliste - forcedUpdate er true`() {
            // Arrange
            val originalSluttDato = LocalDate.now().plusDays(60)
            val nySluttDato = LocalDate.now().plusDays(30)

            val originalDeltakerliste = lagGruppeDeltakerliste().copy(
                sluttDato = originalSluttDato,
            )

            val deltaker = lagDeltaker(
                gjennomforing = originalDeltakerliste,
                status = lagDeltakerStatus(statusType = DeltakerStatus.Type.DELTAR),
                sluttdato = originalSluttDato.plusDays(30), // Deltaker har senere sluttdato
            )

            val oppdatertDeltakerliste = originalDeltakerliste.copy(
                sluttDato = nySluttDato,
            )

            // Mock the repository calls
            every { deltakerRepository.getDeltakerHvorSluttdatoSkalEndres(originalDeltakerliste.id) } returns listOf(deltaker)
            every { deltakerRepository.upsert(any<Deltaker>()) } just runs
            every { deltakerService.getOrThrow(deltaker.id) } returns
                deltaker.copy(sluttdato = nySluttDato)
            every { deltakerService.lagreDeltakerStatus(any(), any(), any()) } returns lagDeltakerStatus()

            // Act
            consumer.avgrensSluttdatoerTil(oppdatertDeltakerliste)

            // Assert
            verify {
                deltakerRepository.getDeltakerHvorSluttdatoSkalEndres(originalDeltakerliste.id)
            }
            verify {
                deltakerRepository.upsert(
                    match { it.id == deltaker.id && it.sluttdato == nySluttDato },
                )
            }
            verify {
                deltakerService.lagreDeltakerStatus(
                    deltakerId = deltaker.id,
                    nyDeltakerStatus = deltaker.status,
                    erDeltakerSluttdatoEndret = true,
                )
            }
            verify {
                deltakerProducerService.produce(
                    deltaker = any<Deltaker>(),
                    forcedUpdate = true,
                )
            }
        }

        @Test
        fun `avgrensSluttdatoerTil - deltaker har tidligere sluttdato enn deltakerliste - deltakers sluttdato endres ikke`() {
            // Arrange
            val originalSluttDato = LocalDate.now().plusDays(60)
            val nySluttDato = LocalDate.now().plusDays(30)

            val originalDeltakerliste = lagGruppeDeltakerliste().copy(
                sluttDato = originalSluttDato,
            )

            val oppdatertDeltakerliste = originalDeltakerliste.copy(
                sluttDato = nySluttDato,
            )

            // Mock the repository calls
            every { deltakerRepository.getDeltakerHvorSluttdatoSkalEndres(originalDeltakerliste.id) } returns emptyList()

            // Act
            consumer.avgrensSluttdatoerTil(oppdatertDeltakerliste)

            // Assert - verify no updates were made
            verify(exactly = 0) {
                deltakerRepository.upsert(any<Deltaker>())
            }
            verify(exactly = 0) {
                deltakerService.lagreDeltakerStatus(any(), any(), any())
            }
            verify(exactly = 0) {
                deltakerProducerService.produce(any<Deltaker>(), any<Boolean>())
            }
        }
    }

    @Nested
    inner class AmtGjennomforingProducerTest {
        @Test
        fun `produserer riktig payload for ny gruppegjennomføring`() = runTest {
            // Arrange
            val gjennomforing = lagGruppeDeltakerliste()
            every { gjennomforingRepository.get(gjennomforing.id) } returns null

            val payloadSlot = slot<AmtGjennomforingPayload>()
            every { amtGjennomforingProducer.produce(capture(payloadSlot)) } just runs

            // Act
            consumePayloadFor(gjennomforing)

            // Assert
            verify(exactly = 1) { amtGjennomforingProducer.produce(any()) }
            with(payloadSlot.captured) {
                id shouldBe gjennomforing.id
                type shouldBe GjennomforingType.Gruppe
                status shouldBe gjennomforing.status
                navn shouldBe gjennomforing.navn
                tiltak.tiltakskode shouldBe gjennomforing.tiltakstype.tiltakskode
                tiltak.id shouldBe gjennomforing.tiltakstype.id
                arrangor.organisasjonsnummer shouldBe gjennomforing.arrangor!!.organisasjonsnummer
            }
        }

        @Test
        fun `produserer når eksisterende gjennomføring endres`() = runTest {
            // Arrange
            val eksisterende = lagGruppeDeltakerliste()
            val endret = eksisterende.copy(navn = "Nytt navn på gjennomføring")
            stubEksisterendeDeltakerliste(eksisterende)
            every { deltakerRepository.getDeltakereForAvsluttetDeltakerliste(any()) } returns emptyList()

            // Act
            consumePayloadFor(endret)

            // Assert
            verify(exactly = 1) {
                amtGjennomforingProducer.produce(
                    match { it.id == endret.id && it.navn == "Nytt navn på gjennomføring" },
                )
            }
        }

        @Test
        fun `produserer ikke når gjennomføring er uendret`() = runTest {
            // Arrange
            val gjennomforing = lagGruppeDeltakerliste().copy(antallPlasser = 10)
            stubEksisterendeDeltakerliste(gjennomforing)

            // Act
            consumePayloadFor(gjennomforing)

            // Assert
            verify(exactly = 0) { amtGjennomforingProducer.produce(any()) }
        }

        @Test
        fun `produserer tombstone når gjennomføring slettes`() = runTest {
            // Arrange
            val id = UUID.randomUUID()
            every { deltakerRepository.getAntallDeltakereForDeltakerliste(id) } returns 0
            every { gjennomforingRepository.delete(id) } just runs

            // Act
            consumer.consume(key = id, value = null)

            // Assert
            verify(exactly = 1) { gjennomforingRepository.delete(id) }
            verify(exactly = 1) { amtGjennomforingProducer.produceTombstone(id) }
        }

        @Test
        fun `produserer ikke tombstone når gjennomføring fortsatt har deltakere`() = runTest {
            // Arrange
            val id = UUID.randomUUID()
            every { deltakerRepository.getAntallDeltakereForDeltakerliste(id) } returns 3

            // Act
            consumer.consume(key = id, value = null)

            // Assert
            verify(exactly = 0) { gjennomforingRepository.delete(any()) }
            verify(exactly = 0) { amtGjennomforingProducer.produceTombstone(any()) }
        }
    }

    companion object {
        private fun lagEnkeltplassDeltakerliste(status: GjennomforingStatusType = GjennomforingStatusType.KLADD) = lagDeltakerliste(
            status = status,
            tiltakstype = lagTiltakstype(tiltakskode = Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING),
            gjennomforingstype = GjennomforingType.Enkeltplass,
            pameldingType = GjennomforingPameldingType.TRENGER_GODKJENNING,
        )

        private fun lagGruppeDeltakerliste(status: GjennomforingStatusType = GjennomforingStatusType.GJENNOMFORES) = lagDeltakerliste(
            gjennomforingstype = GjennomforingType.Gruppe,
            pameldingType = GjennomforingPameldingType.DIREKTE_VEDTAK,
            status = status,
        )
    }
}
