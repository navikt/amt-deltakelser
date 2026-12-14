package no.nav.amt.deltaker.service

import kotlinx.coroutines.CancellationException
import no.nav.amt.deltaker.extensions.tilVedtaksInformasjon
import no.nav.amt.deltaker.job.DeltakerProgresjonHandler
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navtiltakskoordinator.EndringFraTiltakskoordinatorRepository
import no.nav.amt.deltaker.repository.DELTAKER_STATUS_UPDATE_BATCH_SIZE
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.DeltakerStatusRepository
import no.nav.amt.deltaker.repository.ImportertFraArenaRepository
import no.nav.amt.deltaker.repository.VedtakRepository
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorService
import no.nav.amt.deltaker.tiltaksarrangor.endring.EndringFraArrangorRepository
import no.nav.amt.deltaker.tiltaksarrangor.forslag.ForslagRepository
import no.nav.amt.deltaker.utils.DeltakerUtils.nyDeltakerStatus
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringRepository
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.utils.database.Database
import org.slf4j.LoggerFactory
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.UUID

class DeltakerService(
    private val deltakerRepository: DeltakerRepository,
    private val deltakerEndringRepository: DeltakerEndringRepository,
    private val deltakerProducerService: DeltakerProducerService,
    private val vedtakRepository: VedtakRepository,
    private val vedtakService: VedtakService,
    private val distribuerEndringService: DistribuerEndringService,
    private val endringFraArrangorRepository: EndringFraArrangorRepository,
    private val forslagRepository: ForslagRepository,
    private val importertFraArenaRepository: ImportertFraArenaRepository,
    private val endringFraTiltakskoordinatorRepository: EndringFraTiltakskoordinatorRepository,
    private val arrangorService: ArrangorService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /*
        Henter deltaker med arrangør som er riktig for brev, varsel og
        visning av deltakere i alle flater.
        Brukes i tilfeller hvor det er en forventning at deltakeren skal finnes
     */
    fun getOrThrow(deltakerId: UUID): Deltaker {
        val deltaker = deltakerRepository.get(deltakerId)
            ?: throw NoSuchElementException("Fant ikke deltaker med id $deltakerId")

        val arrangor = arrangorService.getFunksjonellArrangorForGjennomforing(
            gjennomforing = deltaker.gjennomforing,
        )

        return deltaker.copy(
            gjennomforing = deltaker.gjennomforing.copy(
                arrangor = arrangor?.let { deltaker.gjennomforing.arrangor?.copy(navn = arrangor.navn) ?: arrangor },
            ),
        )
    }

    /*
           Henter deltakere med arrangør som er riktig for brev, varsel og
           visning av deltakere i alle flater.
     */
    fun getFlereForPerson(personIdent: String): List<Deltaker> {
        val deltakere = deltakerRepository.getFlereForPerson(personIdent)
        return deltakere.map { deltaker ->
            val arrangor = arrangorService.getFunksjonellArrangorForGjennomforing(
                gjennomforing = deltaker.gjennomforing,
            )
            deltaker.copy(
                gjennomforing = deltaker.gjennomforing.copy(
                    arrangor = arrangor?.let { deltaker.gjennomforing.arrangor?.copy(navn = arrangor.navn) ?: arrangor },
                ),
            )
        }
    }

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
    ): DeltakerStatus {
        val eksisterendeStatus = DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
        val statusErUendret = eksisterendeStatus?.harLiktInnholdSom(nyDeltakerStatus) == true

        val gjeldendeStatus = if (statusErUendret) {
            log.info("Ny deltakerstatus for deltaker $deltakerId er lik eksisterende status, hopper over insert")
            eksisterendeStatus
        } else {
            DeltakerStatusRepository.lagreStatus(deltakerId, nyDeltakerStatus)
            nyDeltakerStatus
        }

        val erInnkommendeStatusAktiv = nyDeltakerStatus.gyldigFra.toLocalDate() <= LocalDate.now()

        if (erInnkommendeStatusAktiv) {
            DeltakerStatusRepository.deaktiverTidligereStatuser(
                deltakerId = deltakerId,
                excludeStatusId = gjeldendeStatus.id,
                erDeltakerSluttdatoEndret = erDeltakerSluttdatoEndret,
            )
        } else {
            // Dette skal aldri skje for Arena-deltakelser
            DeltakerStatusRepository.slettTidligereFremtidigeStatuser(
                deltakerId = deltakerId,
                excludeStatusId = gjeldendeStatus.id,
            )
        }

        return gjeldendeStatus
    }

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

    fun oppdaterDeltakereHvorSluttdatoHarPassert(batchSize: Int = DELTAKER_STATUS_UPDATE_BATCH_SIZE): Set<UUID> {
        requireBatchSize(batchSize)
        val deltakereSomFeilet = mutableSetOf<UUID>()

        do {
            val deltakere = deltakerRepository.getDeltakereHvorSluttdatoHarPassert(
                ekskluderteDeltakerIder = deltakereSomFeilet,
                batchSize = batchSize,
            )
            oppdaterAvsluttendeStatus(deltakere, deltakereSomFeilet)
        } while (deltakere.size == batchSize)

        return deltakereSomFeilet
    }

    fun oppdaterDeltakereSomDeltarPaAvsluttetDeltakerliste(
        ekskluderteDeltakerIder: Set<UUID>,
        batchSize: Int = DELTAKER_STATUS_UPDATE_BATCH_SIZE,
    ): Set<UUID> {
        requireBatchSize(batchSize)
        val deltakereSomFeilet = ekskluderteDeltakerIder.toMutableSet()

        do {
            val deltakere = deltakerRepository.getDeltakereSomDeltarPaAvsluttetDeltakerliste(
                ekskluderteDeltakerIder = deltakereSomFeilet,
                batchSize = batchSize,
            )
            oppdaterAvsluttendeStatus(deltakere, deltakereSomFeilet)
        } while (deltakere.size == batchSize)

        return deltakereSomFeilet
    }

    internal fun oppdaterAvsluttendeStatus(
        deltakere: List<Deltaker>,
        deltakereSomFeilet: MutableSet<UUID>,
    ) {
        // Hver deltaker får sin egen transaksjon, slik at en feil ikke ruller tilbake de andre.
        deltakere.forEach { deltaker ->
            try {
                Database.transaction {
                    DeltakerProgresjonHandler
                        .getAvsluttendeStatusUtfall(listOf(deltaker))
                        .forEach(::avsluttDeltaker)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                deltakereSomFeilet.add(deltaker.id)
                log.error("Feil ved avslutning av deltaker ${deltaker.id}", e)
            }
        }
    }

    fun oppdaterDeltakereSomSkalHaStatusDeltar(
        ekskluderteDeltakerIder: Set<UUID>,
        batchSize: Int = DELTAKER_STATUS_UPDATE_BATCH_SIZE,
    ) {
        requireBatchSize(batchSize)
        val deltakereSomFeilet = ekskluderteDeltakerIder.toMutableSet()
        var antallTotalt = 0
        var antallOppdatert = 0

        do {
            val deltakereMedStatusDeltar = deltakerRepository.skalHaStatusDeltar(
                ekskluderteDeltakerIder = deltakereSomFeilet,
                batchSize = batchSize,
            )

            deltakereMedStatusDeltar.forEach { deltaker ->
                try {
                    Database.transaction {
                        val nyStatus = nyDeltakerStatus(DeltakerStatus.Type.DELTAR)

                        // kun status er endret, skipper upsert av deltaker
                        val gjeldendeStatus = lagreDeltakerStatus(
                            deltakerId = deltaker.id,
                            nyDeltakerStatus = nyStatus,
                            erDeltakerSluttdatoEndret = true,
                        )

                        deltakerProducerService.produce(deltaker.copy(status = gjeldendeStatus))
                    }
                    antallOppdatert++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    deltakereSomFeilet.add(deltaker.id)
                    log.error("Feil ved oppdatering av deltaker ${deltaker.id} til DELTAR", e)
                }

                antallTotalt++
            }
        } while (deltakereMedStatusDeltar.size == batchSize)

        log.info("Endret status til DELTAR for $antallOppdatert av $antallTotalt")
    }

    fun avsluttDeltaker(deltakerMedAvsluttendeStatus: Deltaker) {
        val deltaker = oppdaterVedtakForAvbruttUtkast(deltakerMedAvsluttendeStatus)
        val nyStatus = deltaker.status.copy(gyldigFra = LocalDateTime.now())
        deltakerRepository.upsert(deltaker.copy(sistEndret = LocalDateTime.now()))
        lagreDeltakerStatus(
            deltakerId = deltaker.id,
            nyDeltakerStatus = nyStatus,
            erDeltakerSluttdatoEndret = true,
        )

        // henter oppdatert deltaker fra db før publisering på Kafka
        val deltakerFromDb = getOrThrow(deltaker.id)
        deltakerProducerService.produce(deltakerFromDb)
    }

    private fun oppdaterVedtakForAvbruttUtkast(deltaker: Deltaker) = if (deltaker.status.type == DeltakerStatus.Type.AVBRUTT_UTKAST) {
        val vedtak = vedtakService.avbrytVedtakVedAvsluttetDeltakerliste(deltaker)

        distribuerEndringService.hendelseFraSystem(deltaker) { HendelseType.AvbrytUtkast(it) }
        deltaker.copy(vedtaksinformasjon = vedtak.tilVedtaksInformasjon())
    } else {
        deltaker
    }

    private fun requireBatchSize(batchSize: Int) {
        require(batchSize > 0) { "batchSize must be greater than zero" }
    }

    companion object {
        fun validerIkkeFeilregistrert(deltaker: Deltaker) = require(deltaker.status.type != DeltakerStatus.Type.FEILREGISTRERT) {
            "Kan ikke oppdatere feilregistrert deltaker, id ${deltaker.id}"
        }
    }
}
