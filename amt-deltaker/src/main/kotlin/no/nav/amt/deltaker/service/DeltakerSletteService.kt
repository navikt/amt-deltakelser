package no.nav.amt.deltaker.service

import no.nav.amt.deltaker.navtiltakskoordinator.EndringFraTiltakskoordinatorRepository
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.DeltakerStatusRepository
import no.nav.amt.deltaker.repository.ImportertFraArenaRepository
import no.nav.amt.deltaker.repository.VedtakRepository
import no.nav.amt.deltaker.tiltaksarrangor.endring.EndringFraArrangorRepository
import no.nav.amt.deltaker.tiltaksarrangor.forslag.ForslagRepository
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringRepository
import java.util.UUID

class DeltakerSletteService(
    private val deltakerRepository: DeltakerRepository,
    private val importertFraArenaRepository: ImportertFraArenaRepository,
    private val vedtakRepository: VedtakRepository,
    private val deltakerEndringRepository: DeltakerEndringRepository,
    private val forslagRepository: ForslagRepository,
    private val endringFraArrangorRepository: EndringFraArrangorRepository,
    private val endringFraTiltakskoordinatorRepository: EndringFraTiltakskoordinatorRepository,
) {
    /**
     * Sletter tilknyttede oppføringer før selve deltakeren, i fast rekkefølge.
     *
     * Starter ingen transaksjon. Kalleren må opprette en transaksjon dersom slettingen skal være atomisk.
     * Feil videreføres til kalleren, og de resterende sletteoperasjonene utføres ikke.
     */
    fun slettDeltaker(deltakerId: UUID) {
        importertFraArenaRepository.deleteForDeltaker(deltakerId)
        vedtakRepository.deleteForDeltaker(deltakerId)
        deltakerEndringRepository.deleteForDeltaker(deltakerId)
        forslagRepository.deleteForDeltaker(deltakerId)
        endringFraArrangorRepository.deleteForDeltaker(deltakerId)
        endringFraTiltakskoordinatorRepository.deleteForDeltaker(deltakerId)
        DeltakerStatusRepository.slettStatus(deltakerId)
        deltakerRepository.slettDeltaker(deltakerId)
    }
}
