package no.nav.amt.distribusjon.journalforing.job

import no.nav.amt.distribusjon.hendelse.HendelseRepository
import no.nav.amt.distribusjon.journalforing.JournalforingService
import no.nav.amt.distribusjon.journalforing.model.HendelseMedJournalforingstatus
import no.nav.amt.lib.utils.job.JobManager
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.LocalDateTime
import java.util.UUID

class EndringsvedtakJob(
    private val jobManager: JobManager,
    private val hendelseRepository: HendelseRepository,
    private val journalforingService: JournalforingService,
    private val initialDelay: Duration,
    private val jobPeriod: Duration,
    private val gracePeriod: Duration,
) {
    private val log: Logger = LoggerFactory.getLogger(javaClass)

    init {
        require(initialDelay.isPositive) {
            "Initial delay for endringsvedtak-jobb må være større enn 0"
        }
        require(jobPeriod.isPositive) {
            "Jobbperiode for endringsvedtak-jobb må være større enn 0"
        }
        require(gracePeriod.isPositive) {
            "Grace-periode for endringsvedtak-jobb må være større enn 0"
        }
    }

    fun startJob() = jobManager.startJob(
        name = this.javaClass.simpleName,
        initialDelay = initialDelay,
        period = jobPeriod,
    ) {
        journalforEndringsvedtak()
    }

    suspend fun journalforEndringsvedtak() {
        val hendelser = getIkkeJournalforteHendelser()
            .filter { it.hendelse.deltaker.id !in deltakereSomSkalIgnoreres }
            .filter { it.hendelse.erEndringSomSkalJournalfores() }

        val endringsvedtakPerDeltaker = hendelser.groupBy { it.hendelse.deltaker.id }

        endringsvedtakPerDeltaker.forEach { (deltakerId, hendelser) ->
            /*
             * Journalfører kun endringsvedtak for en deltaker hvis den nyeste endringen er eldre enn graceperioden.
             * Dette gjøres for å samle alle endringer gjort innenfor en kort periode slik at de havner i samme brev.
             */
            val nyesteHendelseOpprettet = hendelser.maxBy { it.hendelse.opprettet }
            if (nyesteHendelseOpprettet.hendelse.opprettet.isBefore(LocalDateTime.now() - gracePeriod)) {
                log.info("Behandler hendelser: ${hendelser.map { it.hendelse.id }} endringsvedtak for deltaker med id $deltakerId")
                try {
                    journalforingService.journalforOgDistribuerEndringsvedtak(hendelser)
                } catch (e: Exception) {
                    log.error("Behandling av endringsvedtak for deltaker med id $deltakerId feilet", e)
                }
            } else {
                log.info(
                    "Venter med å behandle endringsvedtak for deltaker $deltakerId (nyeste hendelse: id:${nyesteHendelseOpprettet.hendelse.id})",
                )
            }
        }
        log.info("Ferdig med å behandle ${hendelser.size} endringsvedtak")
    }

    internal fun getIkkeJournalforteHendelser(): List<HendelseMedJournalforingstatus> {
        val ikkeJournalforte = hendelseRepository.hentIkkeJournalforteHendelser()
        val ikkeDistribuerte = hendelseRepository.hentHendelserSomSkalDistribueresSomBrev()

        return ikkeJournalforte + ikkeDistribuerte
    }

    private companion object {
        // Deltakeren mangler aktiv oppfølgingsperiode og skal ikke behandles av endringsvedtak-jobben.
        val deltakereSomSkalIgnoreres = setOf(UUID.fromString("301e8b36-a97a-4794-889c-0d5e927c30fd"))
    }
}
