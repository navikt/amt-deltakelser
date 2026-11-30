package no.nav.amt.deltaker.service

import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navtiltakskoordinator.EndringFraTiltakskoordinatorRepository
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.DeltakerStatusRepository
import no.nav.amt.deltaker.repository.ImportertFraArenaRepository
import no.nav.amt.deltaker.repository.VedtakRepository
import no.nav.amt.deltaker.tiltaksarrangor.endring.EndringFraArrangorRepository
import no.nav.amt.deltaker.tiltaksarrangor.forslag.ForslagRepository
import no.nav.amt.deltaker.utils.DeltakerUtils.nyDeltakerStatus
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringRepository
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.utils.database.Database
import org.slf4j.LoggerFactory
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.UUID

class DeltakerService(
    private val deltakerRepository: DeltakerRepository,
    private val deltakerEndringRepository: DeltakerEndringRepository,
    private val deltakerProducerService: DeltakerProducerService,
    private val vedtakRepository: VedtakRepository,
    private val distribuerEndringService: DistribuerEndringService,
    private val endringFraArrangorRepository: EndringFraArrangorRepository,
    private val forslagRepository: ForslagRepository,
    private val importertFraArenaRepository: ImportertFraArenaRepository,
    private val endringFraTiltakskoordinatorRepository: EndringFraTiltakskoordinatorRepository,
    private val deltakerOppslagService: DeltakerOppslagService,
    private val deltakerStatusLagringService: DeltakerStatusLagringService,
    private val deltakerProgresjonService: DeltakerProgresjonService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /*
        Henter deltaker med arrangør som er riktig for brev, varsel og
        visning av deltakere i alle flater.
        Brukes i tilfeller hvor det er en forventning at deltakeren skal finnes
     */
    fun getOrThrow(deltakerId: UUID): Deltaker = deltakerOppslagService.getOrThrow(deltakerId)

    /*
           Henter deltakere med arrangør som er riktig for brev, varsel og
           visning av deltakere i alle flater.
     */
    fun getFlereForPerson(personIdent: String): List<Deltaker> = deltakerOppslagService.getFlereForPerson(personIdent)

    fun transactionalDeltakerUpsert(
        deltaker: Deltaker,
        erDeltakerSluttdatoEndret: Boolean,
        nesteStatus: DeltakerStatus? = null,
        beforeDeltakerUpsert: (Deltaker) -> Deltaker = { it },
        afterDeltakerUpsert: (Deltaker) -> Deltaker = { it },
    ): Result<Deltaker> = runCatching {
        Database.transaction {
            val deltakerToUpsert = beforeDeltakerUpsert(deltaker)

            deltakerRepository.upsert(deltakerToUpsert)
            lagreDeltakerStatus(
                deltakerId = deltakerToUpsert.id,
                nyDeltakerStatus = deltakerToUpsert.status,
                erDeltakerSluttdatoEndret = erDeltakerSluttdatoEndret,
            )

            nesteStatus?.let {
                DeltakerStatusRepository.lagreStatus(deltakerToUpsert.id, it)
            }

            afterDeltakerUpsert(getOrThrow(deltaker.id))
        }
    }

    fun upsertAndProduceDeltaker(
        deltaker: Deltaker,
        erDeltakerSluttdatoEndret: Boolean,
        forceProduce: Boolean? = false,
        nesteStatus: DeltakerStatus? = null,
        beforeUpsert: (Deltaker) -> Deltaker = { it },
        afterUpsert: (Deltaker) -> Unit = { },
    ): Deltaker = transactionalDeltakerUpsert(
        deltaker = deltaker.copy(sistEndret = LocalDateTime.now()),
        erDeltakerSluttdatoEndret = erDeltakerSluttdatoEndret,
        nesteStatus = nesteStatus,
        beforeDeltakerUpsert = beforeUpsert,
        afterDeltakerUpsert = { deltakerFromDb ->
            deltakerProducerService.produce(deltakerFromDb, forcedUpdate = forceProduce)
            log.info("Oppdatert deltaker ${deltakerFromDb.id}")

            afterUpsert(deltakerFromDb)
            deltakerFromDb
        },
    ).getOrThrow()

    /**
     * Utfører upsert av deltakeren i samme transaksjon som [beforeUpsert].
     * Hvis [beforeUpsert] returnerer `null`, lagres endringene den har gjort uten at deltakeren
     * oppdateres eller publiseres.
     */
    internal fun upsertAndProduceDeltakerConditionally(
        deltaker: Deltaker,
        beforeUpsert: (Deltaker) -> Deltaker?,
        afterUpsert: (Deltaker) -> Unit = {},
    ): Deltaker? = Database.transaction {
        beforeUpsert(deltaker.copy(sistEndret = LocalDateTime.now()))?.let { deltakerForUpsert ->
            deltakerRepository.upsert(deltakerForUpsert)

            lagreDeltakerStatus(
                deltakerId = deltakerForUpsert.id,
                nyDeltakerStatus = deltakerForUpsert.status,
                erDeltakerSluttdatoEndret = false,
            )

            val oppdatertDeltaker = getOrThrow(deltakerForUpsert.id)

            deltakerProducerService.produce(oppdatertDeltaker)

            log.info("Oppdatert deltaker ${deltakerForUpsert.id}")

            afterUpsert(oppdatertDeltaker)
            oppdatertDeltaker
        }
    }

    fun deleteDeltaker(deltakerId: UUID) {
        importertFraArenaRepository.deleteForDeltaker(deltakerId)
        vedtakRepository.deleteForDeltaker(deltakerId)
        deltakerEndringRepository.deleteForDeltaker(deltakerId)
        forslagRepository.deleteForDeltaker(deltakerId)
        endringFraArrangorRepository.deleteForDeltaker(deltakerId)
        endringFraTiltakskoordinatorRepository.deleteForDeltaker(deltakerId)
        DeltakerStatusRepository.slettStatus(deltakerId)
        deltakerRepository.slettDeltaker(deltakerId)
    }

    fun feilregistrerDeltaker(deltakerId: UUID) {
        val deltaker = getOrThrow(deltakerId)
        if (deltaker.status.type == DeltakerStatus.Type.KLADD) {
            log.warn("Kan ikke feilregistrere deltaker-kladd, id $deltakerId")
            throw IllegalArgumentException("Kan ikke feilregistrere deltaker-kladd")
        }
        upsertAndProduceDeltaker(
            deltaker = deltaker.copy(status = nyDeltakerStatus(type = DeltakerStatus.Type.FEILREGISTRERT)),
            erDeltakerSluttdatoEndret = false,
        )
        log.info("Feilregistrert deltaker med id $deltakerId")
    }

    fun lagreDeltakerStatus(
        deltakerId: UUID,
        nyDeltakerStatus: DeltakerStatus,
        erDeltakerSluttdatoEndret: Boolean,
    ): DeltakerStatus = deltakerStatusLagringService.lagreDeltakerStatus(
        deltakerId = deltakerId,
        nyDeltakerStatus = nyDeltakerStatus,
        erDeltakerSluttdatoEndret = erDeltakerSluttdatoEndret,
    )

    fun produserDeltakereForPerson(
        personident: String,
        publiserTilDeltakerV1: Boolean = true,
        publiserTilDeltakerEksternV1: Boolean = true,
    ): Unit = getFlereForPerson(personident).forEach { deltaker ->
        deltakerProducerService.produce(
            deltaker = deltaker,
            publiserTilDeltakerV1 = publiserTilDeltakerV1,
            publiserTilDeltakerEksternV1 = publiserTilDeltakerEksternV1,
        )
    }

    fun oppdaterSistBesokt(
        deltakerId: UUID,
        sistBesokt: ZonedDateTime,
    ) {
        val deltaker = getOrThrow(deltakerId)
        distribuerEndringService.hendelseForSistBesokt(deltaker, sistBesokt)
    }

    fun oppdaterDeltakerStatuser(): Unit = deltakerProgresjonService.oppdaterDeltakerStatuser()

    fun avsluttDeltakere(deltakereSomSkalAvsluttes: List<Deltaker>): Unit =
        deltakerProgresjonService.avsluttDeltakere(deltakereSomSkalAvsluttes)

    companion object {
        fun validerIkkeFeilregistrert(deltaker: Deltaker) = require(deltaker.status.type != DeltakerStatus.Type.FEILREGISTRERT) {
            "Kan ikke oppdatere feilregistrert deltaker, id ${deltaker.id}"
        }
    }
}
