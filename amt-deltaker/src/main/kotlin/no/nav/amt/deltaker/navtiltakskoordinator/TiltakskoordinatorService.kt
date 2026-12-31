package no.nav.amt.deltaker.navtiltakskoordinator

import no.nav.amt.deltaker.api.tiltakskoordinator.DeltakerOppdateringResult
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.navenhet.NavEnhetService
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.veileder.DeltakerLaaseService
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakstype
import no.nav.amt.lib.models.tiltakskoordinator.EndringFraTiltakskoordinator
import org.slf4j.LoggerFactory
import java.util.UUID

/**
 * Koordinerer batchendringer fra tiltakskoordinator.
 *
 * Håndterer felles oppslag, batchvalidering og låsesjekk. Behandlingen av hver deltaker
 * delegeres til [TiltakskoordinatorEndringService].
 *
 * @param deltakerRepository henter deltakerne som skal endres
 * @param navAnsattService henter eller oppretter Nav-ansatt som utfører endringen
 * @param navEnhetService henter eller oppretter den ansattes Nav-enhet
 * @param deltakerLaaseService finner hvilke deltakere som er låst for endringer
 * @param tiltakskoordinatorEndringService behandler og lagrer endringen for én deltaker
 */
class TiltakskoordinatorService(
    private val deltakerRepository: DeltakerRepository,
    private val navAnsattService: NavAnsattService,
    private val navEnhetService: NavEnhetService,
    private val deltakerLaaseService: DeltakerLaaseService,
    private val tiltakskoordinatorEndringService: TiltakskoordinatorEndringService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Gir én deltaker avslag ved å bruke batchbehandlingen i [oppdaterDeltakere].
     *
     * Hvis behandlingen returnerer et feilresultat for deltakeren, kastes feilen fra resultatet.
     * Metoden returnerer derfor bare ved vellykket behandling.
     *
     * @param gjennomforingId ID-en til gjennomføringen deltakeren skal tilhøre
     * @param deltakerId ID-en til deltakeren som skal få avslag
     * @param avslag avslaget med årsak og eventuell begrunnelse
     * @param endretAv Nav-identen til den ansatte som utfører endringen
     * @return vellykket oppdateringsresultat for deltakeren
     */
    suspend fun giAvslag(
        gjennomforingId: UUID,
        deltakerId: UUID,
        avslag: EndringFraTiltakskoordinator.Avslag,
        endretAv: String,
    ): DeltakerOppdateringResult {
        val oppdateringResult = oppdaterDeltakere(
            gjennomforingId = gjennomforingId,
            deltakerIder = setOf(deltakerId),
            endringsType = avslag,
            endretAvIdent = endretAv,
        ).first()

        return if (oppdateringResult.isSuccess) {
            oppdateringResult
        } else {
            throw oppdateringResult.exception!!
        }
    }

    /**
     * Behandler samme endring for deltakerne på én gjennomføring.
     *
     * Hver deltakerendring lagres i en egen transaksjon. Låste deltakere og feil returnert fra
     * [TiltakskoordinatorEndringService] gir feilresultater uten å stoppe de øvrige deltakerne.
     * Batchen kan derfor gi delvis suksess.
     *
     * Exceptions som kastes direkte fra oppslag, batchvalidering eller deltakerbehandling,
     * fanges ikke her og avbryter kallet.
     *
     * @param gjennomforingId ID-en til gjennomføringen deltakerne skal tilhøre
     * @param deltakerIder ID-ene til deltakerne som ønskes endret
     * @param endringsType endringen som skal utføres for hver deltaker
     * @param endretAvIdent Nav-identen til den ansatte som utfører endringen
     * @return ett oppdateringsresultat per hentet deltaker, med eventuell feil
     */
    suspend fun oppdaterDeltakere(
        gjennomforingId: UUID,
        deltakerIder: Set<UUID>,
        endringsType: EndringFraTiltakskoordinator.Endring,
        endretAvIdent: String,
    ): List<DeltakerOppdateringResult> {
        val endretAv = navAnsattService.hentEllerOpprettNavAnsatt(endretAvIdent)
        val endretAvNavEnhetId: UUID? = endretAv.navEnhetId

        require(endretAvNavEnhetId != null) { "Tiltakskoordinator ${endretAv.id} mangler en tilknyttet nav-enhet" }

        val endretAvEnhet = navEnhetService.hentEllerOpprettNavEnhet(endretAvNavEnhetId)
        val deltakere = deltakerRepository.getMany(deltakerIder)

        require(deltakere.isNotEmpty()) { "Fant ingen deltakere å oppdatere" }

        val deltakerlister = deltakere
            .map { it.gjennomforing.id }
            .distinct()

        // Valider mot ID-en i forespørselen før vi bruker den felles gjennomføringen til regel- og låsesjekk.
        require(deltakerlister.singleOrNull() == gjennomforingId) {
            "kan ikke endre på deltakere på flere deltakerlister samtidig. $deltakerlister"
        }

        val gjennomforing = deltakere.first().gjennomforing
        val tiltakskode = gjennomforing.tiltakstype.tiltakskode

        require(tiltakskode in Tiltakstype.kursTiltak.plus(Tiltakstype.opplaeringsTiltak)) {
            "kan ikke endre på deltakere på tiltakskoden $tiltakskode"
        }
        if (endringsType is EndringFraTiltakskoordinator.DelMedArrangor && tiltakskode == Tiltakskode.JOBBKLUBB) {
            require(gjennomforing.deltakelserMaaGodkjennes) {
                "Kan ikke dele deltakere på jobbklubb som ikke trenger godkjenning"
            }
            // Deltakeroversikten hos arrangøren tar bare imot deltakere på gruppegjennomføringer.
            require(gjennomforing.gjennomforingstype == GjennomforingType.Gruppe) {
                "Kan ikke dele deltakere på jobbklubb som ikke er en gruppegjennomføring"
            }
        }

        val deltakerIdToErLaastForEndringerMap = deltakerLaaseService.erLaastForEndringerForDeltakere(
            deltakerIdToPersonIdentMap = deltakere.associate { it.id to it.navBruker.personident },
            gjennomforingId = gjennomforing.id,
        )

        return deltakere.map { deltaker ->
            val erLaast = deltakerIdToErLaastForEndringerMap[deltaker.id] == true
            if (erLaast) {
                log.error(
                    "Kan ikke utføre endring ${endringsType::class.simpleName} på deltaker ${deltaker.id} fordi den er låst for endringer",
                )
                return@map DeltakerOppdateringResult(
                    deltakerId = deltaker.id,
                    isSuccess = false,
                    exception = IllegalStateException("Deltaker ${deltaker.id} er låst for endringer"),
                )
            }
            val oppdateringResult = tiltakskoordinatorEndringService.oppdaterDeltaker(
                deltaker = deltaker,
                endringsType = endringsType,
                endretAv = endretAv,
                endretAvEnhet = endretAvEnhet,
            )

            if (!oppdateringResult.isSuccess) {
                log.error(
                    "Kunne ikke oppdatere deltaker fra batch: $deltakerIder med endring ${endringsType::class.simpleName}",
                    oppdateringResult.exception,
                )
            }

            oppdateringResult
        }
    }
}
