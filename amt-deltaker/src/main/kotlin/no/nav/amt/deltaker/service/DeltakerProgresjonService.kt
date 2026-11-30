package no.nav.amt.deltaker.service

import no.nav.amt.deltaker.extensions.tilVedtaksInformasjon
import no.nav.amt.deltaker.job.DeltakerProgresjonHandler
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.utils.DeltakerUtils.nyDeltakerStatus
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.utils.database.Database
import org.slf4j.LoggerFactory
import java.time.LocalDateTime

/**
 * Oppdaterer deltakere automatisk ved oppstart og avslutning.
 *
 * Bruker oppslags- og statuslagringstjenestene direkte for å unngå avhengighet til [DeltakerService].
 */
class DeltakerProgresjonService(
    private val deltakerRepository: DeltakerRepository,
    private val deltakerOppslagService: DeltakerOppslagService,
    private val deltakerStatusLagringService: DeltakerStatusLagringService,
    private val deltakerProducerService: DeltakerProducerService,
    private val vedtakService: VedtakService,
    private val distribuerEndringService: DistribuerEndringService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Avslutter deltakere i én felles transaksjon før deltakere som skal starte behandles.
     * Overgang til DELTAR skjer i én transaksjon per deltaker. Feil logges og neste deltaker behandles.
     * Feil under avslutning kastes videre og stopper oppdateringen.
     */
    fun oppdaterDeltakerStatuser() {
        val deltakereSomSkalHaAvsluttendeStatus = deltakerRepository
            .getDeltakereHvorSluttdatoHarPassert()
            .plus(deltakerRepository.getDeltakereSomDeltarPaAvsluttetDeltakerliste())
            .distinct()

        Database.transaction {
            // avsluttDeltakere burde ha mer finkornede transaksjoner
            avsluttDeltakere(deltakereSomSkalHaAvsluttendeStatus)
        }

        val deltakereMedStatusDeltar = deltakerRepository.skalHaStatusDeltar().distinct()

        var antallOppdatert = 0
        deltakereMedStatusDeltar.forEach { deltaker ->
            runCatching {
                Database.transaction {
                    val nyStatus = nyDeltakerStatus(DeltakerStatus.Type.DELTAR)

                    // kun status er endret, skipper upsert av deltaker
                    val gjeldendeStatus = deltakerStatusLagringService.lagreDeltakerStatus(
                        deltakerId = deltaker.id,
                        nyDeltakerStatus = nyStatus,
                        erDeltakerSluttdatoEndret = true,
                    )

                    deltakerProducerService.produce(deltaker.copy(status = gjeldendeStatus))
                }
            }.onSuccess {
                antallOppdatert++
            }.onFailure { e ->
                log.error("Feil ved oppdatering av deltaker ${deltaker.id} til DELTAR", e)
            }
        }

        log.info("Endret status til DELTAR for $antallOppdatert av ${deltakereMedStatusDeltar.size}")
    }

    /**
     * Beregner avsluttende statuser, oppdaterer eventuelle utkastvedtak og lagrer og publiserer deltakerne.
     * Starter ingen transaksjon. Kalleren eier transaksjonsgrensen, og feil kastes videre.
     *
     * @param deltakereSomSkalAvsluttes deltakerne som skal vurderes for avsluttende status
     */
    fun avsluttDeltakere(deltakereSomSkalAvsluttes: List<Deltaker>) {
        DeltakerProgresjonHandler
            .getAvsluttendeStatusUtfall(deltakereSomSkalAvsluttes)
            .map { oppdaterVedtakForAvbruttUtkast(it) }
            .forEach { deltaker ->
                val nyStatus = deltaker.status.copy(gyldigFra = LocalDateTime.now())
                deltakerRepository.upsert(deltaker.copy(sistEndret = LocalDateTime.now()))
                deltakerStatusLagringService.lagreDeltakerStatus(
                    deltakerId = deltaker.id,
                    nyDeltakerStatus = nyStatus,
                    erDeltakerSluttdatoEndret = true,
                )

                // henter oppdatert deltaker fra db før publisering på Kafka
                val deltakerFromDb = deltakerOppslagService.getOrThrow(deltaker.id)
                deltakerProducerService.produce(deltakerFromDb)
            }
    }

    /**
     * Avbryter vedtak og oppretter systemhendelse bare for avbrutte utkast.
     *
     * @param deltaker deltakeren med beregnet avsluttende status
     * @return deltakeren med oppdatert vedtaksinformasjon, eller uendret deltaker
     */
    private fun oppdaterVedtakForAvbruttUtkast(deltaker: Deltaker) = if (deltaker.status.type == DeltakerStatus.Type.AVBRUTT_UTKAST) {
        val vedtak = vedtakService.avbrytVedtakVedAvsluttetDeltakerliste(deltaker)

        distribuerEndringService.hendelseFraSystem(deltaker) { HendelseType.AvbrytUtkast(it) }
        deltaker.copy(vedtaksinformasjon = vedtak.tilVedtaksInformasjon())
    } else {
        deltaker
    }
}
