package no.nav.amt.deltaker.service

import no.nav.amt.deltaker.repository.DeltakerStatusRepository
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import org.slf4j.LoggerFactory
import java.time.LocalDate
import java.util.UUID

/**
 * Lagrer innkommende deltakerstatus og rydder tidligere statuser.
 *
 * Starter ingen transaksjon. Kalleren eier transaksjonsgrensen.
 */
class DeltakerStatusLagringService {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Gjenbruker gjeldende status når type og årsak er like, ellers lagres innkommende status.
     *
     * Datoen til den innkommende statusen avgjør om tidligere statuser deaktiveres eller
     * fremtidige statuser slettes, også når en eksisterende status gjenbrukes.
     * En status regnes som aktiv fra og med datoen i gyldigFra, uavhengig av klokkeslettet.
     *
     * @param deltakerId ID-en til deltakeren statusen tilhører
     * @param nyDeltakerStatus statusen som skal vurderes og eventuelt lagres
     * @param erDeltakerSluttdatoEndret videreføres ved deaktivering av tidligere statuser
     * @return eksisterende status med likt innhold, eller den innkommende statusen
     */
    fun lagreDeltakerStatus(
        deltakerId: UUID,
        nyDeltakerStatus: DeltakerStatus,
        erDeltakerSluttdatoEndret: Boolean,
    ): DeltakerStatus {
        val gjeldendeStatus = hentEllerLagreStatus(deltakerId, nyDeltakerStatus)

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

    /**
     * Gjenbruker gjeldende status ved lik type og årsak, ellers lagres den innkommende statusen.
     *
     * @param deltakerId ID-en til deltakeren statusen tilhører
     * @param nyDeltakerStatus statusen som skal sammenlignes med gjeldende status
     * @return eksisterende status med likt innhold, eller den innkommende statusen
     */
    private fun hentEllerLagreStatus(
        deltakerId: UUID,
        nyDeltakerStatus: DeltakerStatus,
    ): DeltakerStatus {
        val eksisterendeStatus = DeltakerStatusRepository.getGjeldendeDeltakerStatus(deltakerId)
        val statusErUendret = eksisterendeStatus?.harLiktInnholdSom(nyDeltakerStatus) == true

        return if (statusErUendret) {
            log.info("Ny deltakerstatus for deltaker $deltakerId er lik eksisterende status, hopper over insert")
            eksisterendeStatus
        } else {
            DeltakerStatusRepository.lagreStatus(deltakerId, nyDeltakerStatus)
            nyDeltakerStatus
        }
    }
}
