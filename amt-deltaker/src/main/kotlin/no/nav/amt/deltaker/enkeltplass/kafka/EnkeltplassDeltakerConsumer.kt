package no.nav.amt.deltaker.enkeltplass.kafka

import no.nav.amt.deltaker.Environment
import no.nav.amt.deltaker.enkeltplass.kafka.payload.deltaker.EnkeltplassDeltakerPayload
import no.nav.amt.deltaker.innbygger.NavBrukerService
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.repository.ImportertFraArenaRepository
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.utils.buildManagedKafkaConsumer
import no.nav.amt.lib.kafka.Consumer
import no.nav.amt.lib.models.deltaker.ImportertFraArena
import no.nav.amt.lib.utils.database.Database
import no.nav.amt.lib.utils.objectMapper
import no.nav.amt.lib.utils.unleash.CommonUnleashToggle
import org.slf4j.LoggerFactory
import tools.jackson.module.kotlin.readValue
import java.time.LocalDateTime
import java.util.UUID

class EnkeltplassDeltakerConsumer(
    private val deltakerRepository: DeltakerRepository,
    private val deltakerService: DeltakerService,
    private val gjennomforingRepository: GjennomforingRepository,
    private val navBrukerService: NavBrukerService,
    private val importertFraArenaRepository: ImportertFraArenaRepository,
    private val unleashToggle: CommonUnleashToggle,
    private val deltakerProducerService: DeltakerProducerService,
) : Consumer<UUID, String?> {
    private val log = LoggerFactory.getLogger(javaClass)

    private val consumer = buildManagedKafkaConsumer(
        topic = Environment.ENKELTPLASS_DELTAKER_TOPIC,
        consumeFunc = ::consume,
    )

    suspend fun consume(
        key: UUID,
        value: String?,
    ) {
        if (value == null) {
            log.info("Mottok tombstone for enkeltplassdeltaker med id $key")
            Database.transaction {
                deltakerService.deleteDeltaker(key)
                deltakerProducerService.tombstone(
                    deltakerId = key,
                    // Arena leser deltaker-v1 og skal ikke motta tombstone herfra.
                    publiserTilDeltakerV1 = false,
                )
            }
        } else {
            log.info("Konsumerer enkeltplass deltaker med key $key")
            consumeDeltaker(objectMapper.readValue(value))
            log.info("Ferdig med å konsumere enkeltplass deltaker med key $key")
        }
    }

    suspend fun consumeDeltaker(deltakerPayload: EnkeltplassDeltakerPayload) {
        val deltakerliste = gjennomforingRepository.get(deltakerPayload.gjennomforingId)
            ?: throw IllegalStateException("Deltakerliste ${deltakerPayload.gjennomforingId} ikke mottatt fra Mulighetsrommet ennå")

        if (!unleashToggle.skalLeseArenaDataForTiltakstype(deltakerliste.tiltakstype.tiltakskode)) return

        log.info("Ingester enkeltplass deltaker med id ${deltakerPayload.id}")
        val eksisterendeDeltaker = deltakerRepository.get(deltakerPayload.id)

        val navBruker = navBrukerService.get(deltakerPayload.personIdent)

        // Work-around for falsk identitet i dev sånn at consumeren ikke blir stuck på noen deltakere
        if (navBruker.isFailure && Environment.isDev()) {
            log.error(
                "Klarte ikke hente nav-bruker med ident ${deltakerPayload.personIdent} for deltaker ${deltakerPayload.id}. Feilen var: ${navBruker.exceptionOrNull()}",
            )
            return
        }

        val deltaker = deltakerPayload.toDeltaker(
            gjennomforing = deltakerliste,
            navBruker = navBruker.getOrThrow(),
            forrigeDeltakerStatus = eksisterendeDeltaker?.status,
        )

        val erDeltakerSluttdatoEndret = eksisterendeDeltaker != null &&
            eksisterendeDeltaker.sluttdato != deltaker.sluttdato

        val _ = deltakerService
            .transactionalDeltakerUpsert(
                deltaker = deltaker,
                erDeltakerSluttdatoEndret = erDeltakerSluttdatoEndret,
                afterDeltakerUpsert = { deltaker ->
                    importertFraArenaRepository.upsert(
                        deltaker.toImportertData(deltakerPayload.registrertDato),
                    )
                    deltakerProducerService.produce(deltaker)
                    deltaker
                },
            ).getOrThrow()
    }

    override fun start() = consumer.start()

    override suspend fun close() = consumer.close()

    private fun Deltaker.toImportertData(registrertDato: LocalDateTime) = ImportertFraArena(
        deltakerId = id,
        importertDato = LocalDateTime.now(), // Bruker current_timestamp i db
        deltakerVedImport = this.toDeltakerVedImport(registrertDato.toLocalDate()),
    )
}
