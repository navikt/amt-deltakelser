package no.nav.amt.aktivitetskort.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.clearAllMocks
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import no.nav.amt.aktivitetskort.client.AmtArrangorClient
import no.nav.amt.aktivitetskort.client.AmtDeltakerClient
import no.nav.amt.aktivitetskort.client.response.ArrangorMedOverordnetArrangorResponse
import no.nav.amt.aktivitetskort.database.TestData
import no.nav.amt.aktivitetskort.database.TestData.lagAmtGjennomforingPayload
import no.nav.amt.aktivitetskort.database.TestData.lagArrangor
import no.nav.amt.aktivitetskort.database.TestData.lagDeltakerliste
import no.nav.amt.aktivitetskort.database.TestData.toDto
import no.nav.amt.aktivitetskort.domain.AktivitetStatus
import no.nav.amt.aktivitetskort.domain.Deltaker
import no.nav.amt.aktivitetskort.domain.DeltakerStatusModel
import no.nav.amt.aktivitetskort.domain.Tiltak
import no.nav.amt.aktivitetskort.kafka.consumer.DELTAKER_TOPIC
import no.nav.amt.aktivitetskort.kafka.consumer.KafkaConsumer
import no.nav.amt.aktivitetskort.repositories.ArrangorRepository
import no.nav.amt.aktivitetskort.repositories.DeltakerRepository
import no.nav.amt.aktivitetskort.repositories.DeltakerlisteRepository
import no.nav.amt.aktivitetskort.utils.RepositoryResult
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.spring.boot.client.exception.RetryableUpstreamServiceException
import no.nav.amt.lib.spring.boot.client.exception.UpstreamServiceException
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.json.JsonTest
import org.springframework.dao.ConcurrencyFailureException
import org.springframework.kafka.support.Acknowledgment
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.client.RestClientException
import tools.jackson.databind.ObjectMapper
import java.time.LocalDateTime
import java.util.UUID
import java.util.function.Consumer

@JsonTest
class KafkaConsumerServiceTest(
    @Autowired private val objectMapper: ObjectMapper,
) {
    private val arrangorRepository = mockk<ArrangorRepository>()
    private val deltakerlisteRepository = mockk<DeltakerlisteRepository>(relaxed = true)
    private val deltakerRepository = mockk<DeltakerRepository>()
    private val aktivitetskortService = mockk<AktivitetskortService>()
    private val amtArrangorClient = mockk<AmtArrangorClient>()
    private val amtDeltakerClient = mockk<AmtDeltakerClient>()
    private val transactionTemplate = mockk<TransactionTemplate>()

    private val ctx: TestData.MockContext = TestData.MockContext()
    private val forberedtMelding = AktivitetskortService.ForberedtMelding.Klar(ctx.melding, TestData.oppfolgingsperiode())

    private val offset: Long = 0

    private val kafkaConsumerService = KafkaConsumerService(
        arrangorRepository = arrangorRepository,
        deltakerlisteRepository = deltakerlisteRepository,
        deltakerRepository = deltakerRepository,
        aktivitetskortService = aktivitetskortService,
        amtArrangorClient = amtArrangorClient,
        transactionTemplate = transactionTemplate,
        objectMapper = objectMapper,
        amtDeltakerClient = amtDeltakerClient,
    )

    @BeforeEach
    fun setup() {
        clearAllMocks()

        every { transactionTemplate.executeWithoutResult(any<Consumer<TransactionStatus>>()) } answers {
            (firstArg() as Consumer<TransactionStatus>).accept(SimpleTransactionStatus())
        }
        every { deltakerRepository.getAntallDeltakereForDeltakerliste(any()) } returns 0
        every { deltakerRepository.skalOppdatere(any(), any(), any()) } returns true
        every { aktivitetskortService.forberedMelding(any()) } returns forberedtMelding
        every { aktivitetskortService.getSisteMeldingForDeltaker(any()) } returns null
        every { aktivitetskortService.erAktivitetskortUtdatert(any(), any()) } returns false
    }

    private fun TestData.MockContext.stubDeltakerFraAmtDeltaker(
        deltaker: no.nav.amt.aktivitetskort.domain.DeltakerDbo = this.deltaker,
    ): Deltaker = Deltaker
        .fromDeltakerResponse(
            TestData.lagDeltakerResponse(
                deltaker = deltaker,
                deltakerliste = this.deltakerliste,
                arrangor = this.arrangor,
            ),
        ).also {
            every { amtDeltakerClient.getDeltaker(deltaker.id) } returns TestData.lagDeltakerResponse(
                deltaker = deltaker,
                deltakerliste = this.deltakerliste,
                arrangor = this.arrangor,
            )
        }

    @Nested
    inner class DeltakerHendelse {
        @Test
        fun `oppdateringen ignoreres når amt-deltaker returnerer KLADD selv om Kafka-meldingen har DELTAR`() {
            // Arrange
            ctx.stubDeltakerFraAmtDeltaker(
                ctx.deltaker.copy(status = ctx.deltaker.status.copy(type = DeltakerStatus.Type.KLADD)),
            )

            // Act
            kafkaConsumerService.handleDeltaker(ctx.deltaker.id, ctx.deltaker.toDto(), offset)

            // Assert
            verify(exactly = 0) { deltakerRepository.skalOppdatere(any(), any(), any()) }
            verify(exactly = 0) { deltakerRepository.upsert(any(), any(), any()) }
            verify(exactly = 0) { aktivitetskortService.forberedMelding(any()) }
        }

        @Test
        fun `404 fra amt-deltaker ignorerer oppdateringen uten å endre lokale data`() {
            // Arrange
            every { amtDeltakerClient.getDeltaker(ctx.deltaker.id) } throws UpstreamServiceException(
                serviceName = "amt-deltaker",
                operation = "hente deltaker",
                statusCode = 404,
                cause = RestClientException("Not Found"),
            )

            // Act
            kafkaConsumerService.handleDeltaker(ctx.deltaker.id, ctx.deltaker.toDto(), offset)

            // Assert
            verify(exactly = 1) { amtDeltakerClient.getDeltaker(ctx.deltaker.id) }
            verify(exactly = 0) { deltakerRepository.skalOppdatere(any(), any(), any()) }
            verify(exactly = 0) { deltakerRepository.upsert(any(), any(), any()) }
            verify(exactly = 0) { deltakerRepository.delete(any()) }
            verify(exactly = 0) { aktivitetskortService.forberedMelding(any()) }
            verify(exactly = 0) { aktivitetskortService.lagreAktivitetskort(any()) }
            verify(exactly = 0) { transactionTemplate.executeWithoutResult(any()) }
        }

        @ParameterizedTest
        @ValueSource(ints = [204, 400, 401, 403, 429, 500, 503])
        fun `andre API-feil kastes videre uten å endre lokale data`(statusCode: Int) {
            // Arrange
            val feil = if (statusCode == 429 || statusCode >= 500) {
                RetryableUpstreamServiceException("amt-deltaker", "hente deltaker", statusCode, RestClientException("API-feil"))
            } else {
                UpstreamServiceException("amt-deltaker", "hente deltaker", statusCode, RestClientException("API-feil"))
            }
            every { amtDeltakerClient.getDeltaker(ctx.deltaker.id) } throws feil

            // Act
            val kastetFeil = shouldThrow<UpstreamServiceException> {
                kafkaConsumerService.handleDeltaker(ctx.deltaker.id, ctx.deltaker.toDto(), offset)
            }

            // Assert
            kastetFeil shouldBe feil
            verify(exactly = 0) { deltakerRepository.upsert(any(), any(), any()) }
            verify(exactly = 0) { aktivitetskortService.forberedMelding(any()) }
            verify(exactly = 0) { transactionTemplate.executeWithoutResult(any()) }
        }

        @Test
        fun `nettverksfeil uten statuskode kastes videre`() {
            // Arrange
            val feil = RetryableUpstreamServiceException(
                serviceName = "amt-deltaker",
                operation = "hente deltaker",
                statusCode = null,
                cause = RestClientException("Nettverksfeil"),
            )
            every { amtDeltakerClient.getDeltaker(ctx.deltaker.id) } throws feil

            // Act
            val kastetFeil = shouldThrow<RetryableUpstreamServiceException> {
                kafkaConsumerService.handleDeltaker(ctx.deltaker.id, ctx.deltaker.toDto(), offset)
            }

            // Assert
            kastetFeil shouldBe feil
            verify(exactly = 0) { deltakerRepository.upsert(any(), any(), any()) }
            verify(exactly = 0) { transactionTemplate.executeWithoutResult(any()) }
        }

        @Test
        fun `deltaker modifisert - publiser melding`() {
            // Arrange
            every { deltakerRepository.upsert(ctx.deltaker, offset) } returns RepositoryResult.Modified(ctx.deltaker)
            ctx.stubDeltakerFraAmtDeltaker()
            every { aktivitetskortService.lagreAktivitetskort(forberedtMelding) } returns ctx.aktivitetskort

            // Act
            kafkaConsumerService.handleDeltaker(
                id = ctx.deltaker.id,
                deltakerPayload = ctx.deltaker.toDto(),
                offset = offset,
            )

            // Assert
            verify(exactly = 1) { deltakerRepository.upsert(ctx.deltaker, offset) }
            verify(exactly = 1) { aktivitetskortService.lagreAktivitetskort(forberedtMelding) }
            verifyOrder {
                aktivitetskortService.getSisteMeldingForDeltaker(ctx.deltaker.id)
                aktivitetskortService.forberedMelding(any())
                transactionTemplate.executeWithoutResult(any())
                deltakerRepository.upsert(ctx.deltaker, offset)
                aktivitetskortService.getSisteMeldingForDeltaker(ctx.deltaker.id)
                aktivitetskortService.lagreAktivitetskort(forberedtMelding)
            }
        }

        @Test
        fun `deltaker lagd - publiser melding`() {
            // Arrange
            every { deltakerRepository.upsert(ctx.deltaker, offset) } returns RepositoryResult.Created(ctx.deltaker)
            ctx.stubDeltakerFraAmtDeltaker()
            every { aktivitetskortService.lagreAktivitetskort(forberedtMelding) } returns ctx.aktivitetskort

            // Act
            kafkaConsumerService.handleDeltaker(
                id = ctx.deltaker.id,
                deltakerPayload = ctx.deltaker.toDto(),
                offset = offset,
            )

            // Assert
            verify(exactly = 1) { deltakerRepository.upsert(ctx.deltaker, offset) }
            verify(exactly = 1) { aktivitetskortService.lagreAktivitetskort(forberedtMelding) }
        }

        @Test
        fun `deltaker har ingen forandring - ikke publiser melding`() {
            // Arrange
            ctx.stubDeltakerFraAmtDeltaker()
            every { deltakerRepository.skalOppdatere(ctx.deltaker, offset) } returns false

            // Act
            kafkaConsumerService.handleDeltaker(
                id = ctx.deltaker.id,
                deltakerPayload = ctx.deltaker.toDto(),
                offset = offset,
            )

            // Assert
            verify(exactly = 0) { deltakerRepository.upsert(any(), any(), any()) }
            verify(exactly = 0) { aktivitetskortService.forberedMelding(any()) }
            verify(exactly = 0) { aktivitetskortService.lagreAktivitetskort(any()) }
        }

        @Test
        fun `deltaker finnes ikke, status feilregistrert - publiserer ikke melding`() {
            // Arrange
            val mockDeltaker = ctx.deltaker.copy(
                status = DeltakerStatusModel(DeltakerStatus.Type.FEILREGISTRERT, null, gyldigFra = LocalDateTime.now()),
            )
            ctx.stubDeltakerFraAmtDeltaker(mockDeltaker)

            every { deltakerRepository.skalOppdatere(mockDeltaker, offset) } returns false

            // Act
            kafkaConsumerService.handleDeltaker(
                id = mockDeltaker.id,
                deltakerPayload = mockDeltaker.toDto(),
                offset = offset,
            )

            // Assert
            verify(exactly = 0) { deltakerRepository.upsert(any(), any(), any()) }
            verify(exactly = 0) { aktivitetskortService.forberedMelding(any()) }
            verify(exactly = 0) { aktivitetskortService.lagreAktivitetskort(any()) }
        }

        @Test
        fun `deltaker finnes, status feilregistrert - publiserer melding`() {
            // Arrange
            val mockDeltaker =
                ctx.deltaker.copy(status = DeltakerStatusModel(DeltakerStatus.Type.FEILREGISTRERT, null, LocalDateTime.now()))
            val mockAktivitetskort = ctx.aktivitetskort.copy(aktivitetStatus = AktivitetStatus.AVBRUTT)
            ctx.stubDeltakerFraAmtDeltaker(mockDeltaker)

            every { deltakerRepository.upsert(mockDeltaker, offset) } returns RepositoryResult.Modified(mockDeltaker)
            every { aktivitetskortService.lagreAktivitetskort(forberedtMelding) } returns mockAktivitetskort

            // Act
            kafkaConsumerService.handleDeltaker(
                id = mockDeltaker.id,
                deltakerPayload = mockDeltaker.toDto(),
                offset = offset,
            )

            // Assert
            verify(exactly = 1) { deltakerRepository.upsert(mockDeltaker, offset) }
            verify(exactly = 1) { aktivitetskortService.lagreAktivitetskort(forberedtMelding) }
        }

        @Test
        fun `NoChange ved siste sjekk forkaster forberedt melding`() {
            ctx.stubDeltakerFraAmtDeltaker()
            every { deltakerRepository.upsert(ctx.deltaker, offset) } returns RepositoryResult.NoChange()

            kafkaConsumerService.handleDeltaker(ctx.deltaker.id, ctx.deltaker.toDto(), offset)

            verify(exactly = 1) { aktivitetskortService.forberedMelding(any()) }
            verify(exactly = 1) { aktivitetskortService.getSisteMeldingForDeltaker(ctx.deltaker.id) }
            verify(exactly = 0) { aktivitetskortService.lagreAktivitetskort(any()) }
        }

        @ParameterizedTest
        @ValueSource(booleans = [false, true])
        fun `endret meldingshistorikk etter upsert forkaster forberedelsen`(endretPeriode: Boolean) {
            ctx.stubDeltakerFraAmtDeltaker()
            every { deltakerRepository.upsert(ctx.deltaker, offset) } returns RepositoryResult.Modified(ctx.deltaker)
            val nyMelding = if (endretPeriode) {
                ctx.melding.copy(oppfolgingperiode = UUID.randomUUID())
            } else {
                val nyId = UUID.randomUUID()
                ctx.melding.copy(id = nyId, aktivitetskort = ctx.aktivitetskort.copy(id = nyId))
            }
            every { aktivitetskortService.getSisteMeldingForDeltaker(ctx.deltaker.id) } returnsMany listOf(
                ctx.melding,
                nyMelding,
            )

            val feil = shouldThrow<ConcurrencyFailureException> {
                kafkaConsumerService.handleDeltaker(ctx.deltaker.id, ctx.deltaker.toDto(), offset)
            }

            feil.message shouldBe
                "Meldingshistorikken for deltaker ${ctx.deltaker.id} er endret. Aktivitetskortet må forberedes på nytt."
            verify(exactly = 0) { aktivitetskortService.lagreAktivitetskort(any()) }
        }

        @Test
        fun `endret modifiedAt pa samme kort og periode forkaster forberedelsen`() {
            ctx.stubDeltakerFraAmtDeltaker()
            every { deltakerRepository.upsert(ctx.deltaker, offset) } returns RepositoryResult.Modified(ctx.deltaker)
            every { aktivitetskortService.getSisteMeldingForDeltaker(ctx.deltaker.id) } returnsMany listOf(
                ctx.melding,
                ctx.melding.copy(modifiedAt = ctx.melding.modifiedAt.plusSeconds(1)),
            )

            shouldThrow<ConcurrencyFailureException> {
                kafkaConsumerService.handleDeltaker(ctx.deltaker.id, ctx.deltaker.toDto(), offset)
            }

            verify(exactly = 0) { aktivitetskortService.lagreAktivitetskort(any()) }
        }

        @Test
        fun `teknisk feil ved forberedelse starter ikke transaksjon`() {
            ctx.stubDeltakerFraAmtDeltaker()
            every { aktivitetskortService.forberedMelding(any()) } throws IllegalStateException("API-feil")

            shouldThrow<IllegalStateException> {
                kafkaConsumerService.handleDeltaker(ctx.deltaker.id, ctx.deltaker.toDto(), offset)
            }

            verify(exactly = 0) { transactionTemplate.executeWithoutResult(any()) }
            verify(exactly = 0) { deltakerRepository.upsert(any(), any(), any()) }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `listen - oppdatering med 404 kvitteres før etterfølgende tombstone behandles`(harLokalDeltaker: Boolean) {
        // Arrange
        val consumer = KafkaConsumer(kafkaConsumerService, mockk(), objectMapper)
        val ack = mockk<Acknowledgment>(relaxUnitFun = true)
        val deltakerId = ctx.deltaker.id
        every { amtDeltakerClient.getDeltaker(deltakerId) } throws UpstreamServiceException(
            serviceName = "amt-deltaker",
            operation = "hente deltaker",
            statusCode = 404,
            cause = RestClientException("Not Found"),
        )
        every { deltakerRepository.get(deltakerId) } returns if (harLokalDeltaker) ctx.deltaker else null
        every { aktivitetskortService.getSisteMeldingForDeltaker(deltakerId) } returns ctx.melding
        justRun { aktivitetskortService.oppdaterAktivitetskortForSlettetDeltaker(ctx.deltaker, ctx.melding) }
        val oppdatering = ConsumerRecord(
            DELTAKER_TOPIC,
            0,
            offset,
            deltakerId.toString(),
            objectMapper.writeValueAsString(ctx.deltaker.toDto()),
        )
        val tombstone = ConsumerRecord<String, String>(DELTAKER_TOPIC, 0, offset + 1, deltakerId.toString(), null)

        // Act
        consumer.listen(oppdatering, ack)
        consumer.listen(tombstone, ack)

        // Assert
        verify(exactly = 2) { ack.acknowledge() }
        verify(exactly = 1) { amtDeltakerClient.getDeltaker(deltakerId) }
        verify(exactly = 0) { deltakerRepository.upsert(any(), any(), any()) }
        verify(exactly = 0) { aktivitetskortService.forberedMelding(any()) }
        verify(exactly = if (harLokalDeltaker) 1 else 0) {
            aktivitetskortService.oppdaterAktivitetskortForSlettetDeltaker(ctx.deltaker, ctx.melding)
        }
        verifyOrder {
            amtDeltakerClient.getDeltaker(deltakerId)
            ack.acknowledge()
            deltakerRepository.get(deltakerId)
            ack.acknowledge()
        }
    }

    @Test
    fun `listen - deltaker på blokkeringslisten ignoreres og kvitteres`() {
        // Arrange
        val deltakerId = UUID.fromString("3b8fba51-7a40-4ffa-afc0-8efb70979cdc")
        val deltaker = ctx.deltaker.copy(id = deltakerId)
        val consumer = KafkaConsumer(kafkaConsumerService, mockk(), objectMapper)
        val ack = mockk<Acknowledgment>(relaxUnitFun = true)
        val record = ConsumerRecord(
            DELTAKER_TOPIC,
            0,
            offset,
            deltakerId.toString(),
            objectMapper.writeValueAsString(deltaker.toDto()),
        )

        // Act
        consumer.listen(record, ack)

        // Assert
        verify(exactly = 1) { ack.acknowledge() }
        verify(exactly = 0) { amtDeltakerClient.getDeltaker(any()) }
        verify(exactly = 0) { deltakerRepository.upsert(any(), any(), any()) }
        verify(exactly = 0) { aktivitetskortService.forberedMelding(any()) }
        verify(exactly = 0) { transactionTemplate.executeWithoutResult(any()) }
    }

    @Nested
    inner class GjennomforingHendelse {
        @Test
        fun `mottar tombstone for deltakerliste - sletter deltakerliste`() {
            // Act
            kafkaConsumerService.handleGjennomforing(
                id = ctx.amtGjennomforingPayload.id,
                value = null,
            )

            // Assert
            verify(exactly = 1) { deltakerlisteRepository.delete(ctx.deltakerliste.id) }
        }

        @Test
        fun `mottar tombstone for deltakerliste med deltakere - sletter ikke deltakerliste`() {
            // Arrange
            every { deltakerRepository.getAntallDeltakereForDeltakerliste(ctx.deltakerliste.id) } returns 2

            // Act
            kafkaConsumerService.handleGjennomforing(
                id = ctx.amtGjennomforingPayload.id,
                value = null,
            )

            // Assert
            verify(exactly = 0) { deltakerlisteRepository.delete(any()) }
        }

        @Test
        fun `deltakerliste modifisert - publiser melding`() {
            // Arrange
            every { arrangorRepository.get(ctx.arrangor.organisasjonsnummer) } returns ctx.arrangor
            every { deltakerlisteRepository.upsert(ctx.deltakerliste) } returns RepositoryResult.Modified(ctx.deltakerliste)
            justRun { aktivitetskortService.oppdaterAktivitetskort(ctx.deltakerliste.id) }

            // Act
            kafkaConsumerService.handleGjennomforing(
                id = ctx.amtGjennomforingPayload.id,
                value = objectMapper.writeValueAsString(ctx.amtGjennomforingPayload),
            )

            // Assert
            verify(exactly = 1) { deltakerlisteRepository.upsert(ctx.deltakerliste) }
            verify(exactly = 1) { aktivitetskortService.oppdaterAktivitetskort(ctx.deltakerliste.id) }
        }

        @Test
        fun `deltakerliste lagd - ikke publiser melding`() {
            // Arrange
            every { arrangorRepository.get(ctx.arrangor.organisasjonsnummer) } returns ctx.arrangor
            every { deltakerlisteRepository.upsert(ctx.deltakerliste) } returns RepositoryResult.Created(ctx.deltakerliste)

            // Act
            kafkaConsumerService.handleGjennomforing(
                id = ctx.amtGjennomforingPayload.id,
                value = objectMapper.writeValueAsString(ctx.amtGjennomforingPayload),
            )

            // Assert
            verify(exactly = 1) { deltakerlisteRepository.upsert(ctx.deltakerliste) }
            verify(exactly = 0) { aktivitetskortService.oppdaterAktivitetskort(ctx.deltakerliste.id) }
        }

        @Test
        fun `deltakerliste har ingen forandring - ikke publiser melding`() {
            // Arrange
            every { arrangorRepository.get(ctx.arrangor.organisasjonsnummer) } returns ctx.arrangor
            every { deltakerlisteRepository.upsert(ctx.deltakerliste) } returns RepositoryResult.NoChange()

            // Act
            kafkaConsumerService.handleGjennomforing(
                id = ctx.amtGjennomforingPayload.id,
                value = objectMapper.writeValueAsString(ctx.amtGjennomforingPayload),
            )

            // Assert
            verify(exactly = 1) { deltakerlisteRepository.upsert(ctx.deltakerliste) }
            verify(exactly = 0) { aktivitetskortService.oppdaterAktivitetskort(ctx.deltakerliste.id) }
        }

        @Test
        fun `arrangør er ikke lagret - skal hente arrangør fra amt-arrangor`() {
            // Arrange
            val arrangorInTest = lagArrangor()
            val deltakerlisteInTest =
                lagDeltakerliste(
                    tiltak = Tiltak("Oppfølging", Tiltakskode.OPPFOLGING),
                    arrangorId = arrangorInTest.id,
                )

            every { arrangorRepository.get(arrangorInTest.organisasjonsnummer) } returns null andThen arrangorInTest
            every { arrangorRepository.upsert(any()) } returns RepositoryResult.Created(arrangorInTest)
            every { amtArrangorClient.hentArrangor(arrangorInTest.organisasjonsnummer) } returns
                ArrangorMedOverordnetArrangorResponse(
                    arrangorInTest.id,
                    arrangorInTest.navn,
                    arrangorInTest.organisasjonsnummer,
                    null,
                )
            every { deltakerlisteRepository.upsert(deltakerlisteInTest) } returns RepositoryResult.Created(deltakerlisteInTest)

            val deltakerlistePayload = lagAmtGjennomforingPayload(
                arrangor = arrangorInTest,
                deltakerliste = deltakerlisteInTest,
            )

            // Act
            kafkaConsumerService.handleGjennomforing(
                id = deltakerlistePayload.id,
                value = objectMapper.writeValueAsString(deltakerlistePayload),
            )

            // Assert
            verify(exactly = 2) { arrangorRepository.get(arrangorInTest.organisasjonsnummer) }
            verify(exactly = 1) { amtArrangorClient.hentArrangor(arrangorInTest.organisasjonsnummer) }
            verify(exactly = 1) { deltakerlisteRepository.upsert(deltakerlisteInTest) }
        }
    }

    @Nested
    inner class ArrangorHendelse {
        @Test
        fun `arrangør modifisert - publiser melding`() {
            // Arrange
            every { arrangorRepository.upsert(ctx.arrangor) } returns RepositoryResult.Modified(ctx.arrangor)
            justRun { aktivitetskortService.oppdaterAktivitetskort(ctx.arrangor) }

            // Act
            kafkaConsumerService.handleArrangor(
                id = ctx.arrangor.id,
                arrangor = ctx.arrangor.toDto(),
            )

            // Assert
            verify(exactly = 1) { arrangorRepository.upsert(ctx.arrangor) }
            verify(exactly = 1) { aktivitetskortService.oppdaterAktivitetskort(ctx.arrangor) }
        }

        @Test
        fun `arrangør lagd - ikke publiser melding`() {
            // Arrange
            every { arrangorRepository.upsert(ctx.arrangor) } returns RepositoryResult.Created(ctx.arrangor)

            // Act
            kafkaConsumerService.handleArrangor(
                id = ctx.arrangor.id,
                arrangor = ctx.arrangor.toDto(),
            )

            // Assert
            verify(exactly = 1) { arrangorRepository.upsert(ctx.arrangor) }
            verify(exactly = 0) { aktivitetskortService.oppdaterAktivitetskort(ctx.arrangor) }
        }

        @Test
        fun `arrangør har ingen forandring - ikke publiser melding`() {
            // Arrange
            every { arrangorRepository.upsert(ctx.arrangor) } returns RepositoryResult.NoChange()

            // Act
            kafkaConsumerService.handleArrangor(
                id = ctx.arrangor.id,
                arrangor = ctx.arrangor.toDto(),
            )

            // Assert
            verify(exactly = 1) { arrangorRepository.upsert(ctx.arrangor) }
            verify(exactly = 0) { aktivitetskortService.oppdaterAktivitetskort(ctx.arrangor) }
        }
    }
}
