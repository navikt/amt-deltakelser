package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.repository.PrisinfoRepository
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo.TotrinnskontrollStatus
import no.nav.amt.lib.utils.database.Database
import no.nav.amt.lib.utils.unleash.CommonUnleashToggle
import org.slf4j.LoggerFactory
import java.util.UUID

/**
 * Behandler prisinformasjonshendelser fra Mulighetsrommet.
 * Oppdaterer status og ruter godkjenninger til godkjenningstjenesten.
 *
 * @param deltakerRepository Henter deltakeren som godkjent prisinformasjon tilhører.
 * @param godkjenningService Håndterer manuelle godkjenninger og Arena-import med tilhørende sideeffekter.
 * @param gjennomforingRepository Henter tiltakstypen før Arena-import vurderes.
 * @param unleashToggle Bruker samme tiltakstypefilter som innlesingen av Arena-deltakere.
 */
class EnkeltplassPrisinformasjonService(
    private val deltakerRepository: DeltakerRepository,
    private val godkjenningService: EnkeltplassGodkjenningService,
    private val gjennomforingRepository: GjennomforingRepository,
    private val unleashToggle: CommonUnleashToggle,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Oppdaterer status for ikke-godkjente hendelser.
     * Når hendelsen er godkjent, delegeres lagring av pris og godkjenner til godkjenningstjenesten.
     * Godkjenningshendelser krever at enkeltplassdeltakeren finnes for gjennomføringen.
     * Arena-import stoppes før deltakeroppslag hvis innlesing er slått av for tiltakstypen.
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

            is EnkeltplassHendelsePayload.PrisinformasjonGodkjent -> godkjenningService.godkjennPrisinformasjon(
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

            PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(
                prisinformasjonId = prisinformasjonId,
                status = status,
            )
        }
    }
}
