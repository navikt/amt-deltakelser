package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.HendelseAgent
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.erGyldigForHendelse
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.toDto
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepository
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo.TotrinnskontrollStatus
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.utils.database.Database
import no.nav.amt.lib.utils.unleash.CommonUnleashToggle
import org.slf4j.LoggerFactory
import java.util.UUID

/**
 * Behandler prisinformasjonshendelser fra Mulighetsrommet.
 * Oppdaterer bare status frem til godkjenning og skiller Arena-import fra manuell godkjenningsflyt.
 *
 * @param deltakerRepository Henter deltakeren som godkjent prisinformasjon tilhører.
 * @param godkjenningService Følger opp manuelle godkjenninger med eventuelle deltakerendringer og hendelser.
 * @param navAnsattService Henter migreringsbehandler og enhet som lagres som godkjenner ved Arena-import.
 * @param gjennomforingRepository Henter tiltakstypen før Arena-import vurderes.
 * @param unleashToggle Bruker samme tiltakstypefilter som innlesingen av Arena-deltakere.
 */
class EnkeltplassPrisinformasjonService(
    private val deltakerRepository: DeltakerRepository,
    private val godkjenningService: EnkeltplassGodkjenningService,
    private val navAnsattService: NavAnsattService,
    private val gjennomforingRepository: GjennomforingRepository,
    private val unleashToggle: CommonUnleashToggle,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Behandler status uten prisinnhold frem til godkjenning, da pris og godkjenner lagres.
     * Godkjenningshendelser krever en eksisterende enkeltplassdeltaker for gjennomføringen.
     * Bekreftet migreringssignatur hoppes over før deltakeroppslag når Arena-innlesingen er deaktivert for tiltakstypen.
     *
     * @param hendelse Status- eller godkjenningshendelsen som skal behandles.
     */
    suspend fun behandleHendelse(hendelse: EnkeltplassHendelsePayload) {
        if (hendelse is EnkeltplassHendelsePayload.PrisinformasjonGodkjent && hendelse.payload.harArenaMigreringssignatur()) {
            val gjennomforing = gjennomforingRepository.get(id = hendelse.gjennomforingId)
                ?: throw IllegalStateException("Gjennomføring ${hendelse.gjennomforingId} ikke mottatt fra Mulighetsrommet ennå")
            if (!unleashToggle.skalLeseArenaDataForTiltakstype(tiltakskode = gjennomforing.tiltakstype.tiltakskode)) {
                log.info("Hopper over Arena-prisimport {} fordi innlesing er deaktivert for tiltakstypen", hendelse.hendelseId)
                return
            }
        }

        when (hendelse) {
            is EnkeltplassHendelsePayload.PrisinformasjonTilBehandling -> oppdaterStatus(
                hendelse = hendelse,
                prisinformasjonId = hendelse.payload.totrinnskontrollId,
                status = TotrinnskontrollStatus.TIL_BEHANDLING,
            )

            is EnkeltplassHendelsePayload.PrisinformasjonSattPaVent -> oppdaterStatus(
                hendelse = hendelse,
                prisinformasjonId = hendelse.payload.totrinnskontrollId,
                status = TotrinnskontrollStatus.SATT_PA_VENT,
            )

            is EnkeltplassHendelsePayload.PrisinformasjonReturnert -> oppdaterStatus(
                hendelse = hendelse,
                prisinformasjonId = hendelse.payload.totrinnskontrollId,
                status = TotrinnskontrollStatus.RETURNERT,
            )

            is EnkeltplassHendelsePayload.PrisinformasjonGodkjent -> godkjennPrisinformasjon(
                deltaker = deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = hendelse.gjennomforingId),
                payload = hendelse.payload,
            )
        }

        log.info("Behandlet enkeltplasshendelse {} for gjennomføring {}", hendelse.hendelseId, hendelse.gjennomforingId)
    }

    /**
     * Oppdaterer bare status i egen transaksjon. Ukjente pris-ID-er og godkjente priser endres ikke.
     *
     * @param hendelse Hendelsen med gjennomføringen som prisen skal tilhøre.
     * @param prisinformasjonId Pris-ID-en fra totrinnskontrollen.
     * @param status Ny behandlingsstatus, ikke GODKJENT.
     * @throws IllegalArgumentException hvis en kjent pris tilhører en annen gjennomføring.
     */
    private fun oppdaterStatus(
        hendelse: EnkeltplassHendelsePayload,
        prisinformasjonId: UUID,
        status: TotrinnskontrollStatus,
    ) {
        Database.transaction {
            val eksisterende = PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinformasjonId)
            if (eksisterende == null) {
                // Første Arena-pris finnes bare i Mulighetsrommet frem til godkjenningen mottas.
                log.info(
                    "Hopper over statushendelse {} for ukjent prisinfo {} på gjennomføring {} med status {}; pris lagres først ved godkjenning",
                    hendelse.hendelseId,
                    prisinformasjonId,
                    hendelse.gjennomforingId,
                    status,
                )
                return@transaction
            }
            require(eksisterende.gjennomforingId == hendelse.gjennomforingId) {
                "Prisinformasjon $prisinformasjonId tilhører en annen gjennomføring"
            }
            PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(prisinformasjonId = prisinformasjonId, status = status)
        }
    }

    /**
     * Ruter manuell godkjenning til godkjenningstjenesten og lagrer systemimport i egen transaksjon.
     * Ved bekreftet Arena-migrering lagres migreringsbehandler og enhet som godkjenner.
     * Systemimport endrer ikke deltakerstatus, fatter ikke vedtak og publiserer ikke manuell godkjenningshendelse.
     * Den importerte prisen inngår i ordinær rekonstruert prishistorikk.
     * Allerede godkjente priser hoppes over før ansattoppslag ved ny levering.
     *
     * @param deltaker Enkeltplassdeltakeren som eier gjennomføringen.
     * @param payload Beslutningen med prisinnhold, aktører og behandlingsbegrunnelse.
     * @throws IllegalArgumentException hvis prisen tilhører en annen gjennomføring, systemgodkjenningen
     * ikke er en Arena-import fra Tiltaksadministrasjon
     * med Nav-ansatt som behandler og begrunnelsen «Overført fra Arena», eller prisinnholdet er ugyldig.
     */
    private suspend fun godkjennPrisinformasjon(
        deltaker: Deltaker,
        payload: EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload,
    ) {
        val eksisterende = PrisinfoRepository.hentPrisinfo(prisinformasjonId = payload.totrinnskontrollId)
        require(eksisterende == null || eksisterende.gjennomforingId == deltaker.gjennomforing.id) {
            "Prisinformasjon ${payload.totrinnskontrollId} tilhører en annen gjennomføring"
        }

        // En ferdig godkjenning skal ikke kreve nye ansattoppslag ved replay.
        // Adapteren sjekker fortsatt status i transaksjonen før prisinnholdet eventuelt endres.
        if (eksisterende?.status == TotrinnskontrollStatus.GODKJENT) return

        val besluttetAv = payload.besluttetAv
        if (besluttetAv is HendelseAgent.System) {
            val behandletAv = payload.behandletAv
            require(
                payload.harArenaMigreringssignatur() &&
                    behandletAv is HendelseAgent.NavAnsatt &&
                    deltaker.kilde == Kilde.ARENA,
            ) { "Systemgodkjenning er bare støttet for bekreftet Arena-migrering" }

            val prisinformasjon = payload.prisinformasjon.toDto(begrunnelse = payload.behandletBegrunnelse)
            require(prisinformasjon.erGyldigForHendelse(erBekreftetArenaImport = true)) {
                "Ugyldig prisinformasjon for ${payload.totrinnskontrollId}"
            }

            // Migreringsbehandleren representerer godkjenningen i eksisterende skjema.
            // Ansattoppslaget må skje før transaksjonen starter.
            val (behandler, behandlerEnhet) = navAnsattService.hentNavAnsattOgEnhet(navIdent = behandletAv.navIdent)

            Database.transaction {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = deltaker,
                    prisinformasjonId = payload.totrinnskontrollId,
                    prisinformasjon = prisinformasjon,
                    begrunnelse = payload.behandletBegrunnelse,
                    godkjentAv = behandler.id,
                    godkjentAvEnhet = behandlerEnhet.id,
                )
            }
            // Importen gjelder en eksisterende Arena-deltakelse og skal ikke utløse
            // den manuelle flyten med nytt vedtak, deltakerstatus og godkjenningshendelse.
            return
        }

        godkjenningService.godkjennPrisinformasjon(deltaker = deltaker, payload = payload)
    }

    /**
     * Gjenkjenner migreringskontrakten før deltakeroppslag; deltakerens Arena-kilde valideres før lagring.
     */
    private fun EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload.harArenaMigreringssignatur(): Boolean =
        (besluttetAv as? HendelseAgent.System)?.system == "Tiltaksadministrasjon" &&
            behandletAv is HendelseAgent.NavAnsatt &&
            behandletBegrunnelse == "Overført fra Arena"
}
