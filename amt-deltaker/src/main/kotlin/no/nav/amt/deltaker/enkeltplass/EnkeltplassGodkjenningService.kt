package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.HendelseAgent
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.erGyldigForHendelse
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.toDto
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter.PrisgodkjenningResultat
import no.nav.amt.deltaker.repository.PrisinfoRepository
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo.TotrinnskontrollStatus
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.deltaker.utils.DeltakerUtils
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.person.NavAnsatt
import no.nav.amt.lib.models.person.NavEnhet
import no.nav.amt.lib.utils.database.Database
import org.slf4j.LoggerFactory
import java.util.UUID

/**
 * Lagrer prisgodkjenninger og håndterer tilhørende vedtak, statusendringer og hendelser.
 *
 * @param deltakerService Lagrer og publiserer deltakerendringen i samme transaksjon som prisgodkjenningen.
 * @param vedtakService Fatter vedtak ved førstegangsgodkjenning av Komet-deltaker med status SOKT_INN.
 * @param distribuerEndringService Publiserer hendelse for vedtaksutkast eller prisendringshendelse.
 * @param navAnsattService Henter behandler, godkjenner og tilhørende enheter før transaksjonen.
 */
class EnkeltplassGodkjenningService(
    private val deltakerService: DeltakerService,
    private val vedtakService: VedtakService,
    private val distribuerEndringService: DistribuerEndringService,
    private val navAnsattService: NavAnsattService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Godkjenner prisinformasjon og utfører sideeffekter ut fra godkjenningsresultat og kilde.
     *
     * Flyt per resultat:
     * - `GJELDENDE_PRIS_GODKJENT`:
     *   - Manuell Komet-godkjenning for `SOKT_INN`: fatter vedtak, oppdaterer deltakerstatus
     *     og publiserer hendelse for vedtaksutkast.
     *   - Annen manuell godkjenning: publiserer prisendringshendelse.
     *   - Systemgodkjenning: tillates bare for bekreftet Arena-migrering og publiserer prisendringshendelse
     *     uten vedtak eller statusendring.
     * - `HISTORISK_PRIS_GODKJENT`: lagrer godkjenningen uten hovedvedtak, statusendring eller publisering.
     * - `ALLEREDE_GODKJENT`: idempotent no-op, ingen ny lagring eller publisering.
     *
     * Særregler:
     * - Førstegangsgodkjenning for Komet-deltaker i `IKKE_AKTUELL` ignoreres når vedtak ikke er fattet.
     * - For Komet `SOKT_INN` kreves startdato, sluttdato og eksisterende, ikke-avbrutt vedtak uten `fattet`.
     *
     * @param deltaker Enkeltplassdeltakeren som prisen gjelder for.
     * @param payload Godkjenningsbeslutning med prisinnhold, behandler og beslutter.
     * @throws IllegalArgumentException hvis aktørene ikke oppfyller kontrakten for manuell godkjenning
     * eller Arena-migrering, prisinnholdet er ugyldig, eller prisen tilhører annen gjennomføring.
     * @throws IllegalStateException hvis påkrevde datoer eller vedtak mangler, eller vedtaket er avbrutt.
     */
    suspend fun godkjennPrisinformasjon(
        deltaker: Deltaker,
        payload: EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload,
    ) {
        val eksisterendePrisinfo = PrisinfoRepository.hentPrisinfo(prisinformasjonId = payload.totrinnskontrollId)
        require(eksisterendePrisinfo == null || eksisterendePrisinfo.gjennomforingId == deltaker.gjennomforing.id) {
            "Prisinformasjon ${payload.totrinnskontrollId} tilhører en annen gjennomføring"
        }

        // hvis eksisterende prisinfo allerede er godkjent, returner
        if (eksisterendePrisinfo?.status == TotrinnskontrollStatus.GODKJENT) return

        if (
            deltaker.kilde == Kilde.KOMET &&
            deltaker.status.type == DeltakerStatus.Type.IKKE_AKTUELL &&
            deltaker.vedtaksinformasjon?.fattet == null
        ) {
            log.info(
                "Hopper over førstegangsgodkjenning {} for deltaker {} som er ikke aktuell før vedtak er fattet",
                payload.totrinnskontrollId,
                deltaker.id,
            )
            return
        }

        when (val besluttetAv = payload.besluttetAv) {
            is HendelseAgent.NavAnsatt -> behandleModiaPrisinformasjon(
                deltaker = deltaker,
                payload = payload,
                besluttetAv = besluttetAv,
            )

            is HendelseAgent.System -> behandleArenaPrisinformasjon(
                deltaker = deltaker,
                payload = payload,
            )
        }
    }

    /**
     * Publiserer endringsvedtakshendelse for en gjeldende godkjent pris.
     */
    private fun publiserPrisendringshendelse(
        deltaker: Deltaker,
        payload: EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload,
        prisinformasjon: PrisinformasjonDto,
        behandler: NavAnsatt,
        behandlerEnhet: NavEnhet,
    ) {
        val begrunnelse = requireNotNull(payload.behandletBegrunnelse) {
            "Fant ikke begrunnelse for prisinfo ${payload.totrinnskontrollId}"
        }
        distribuerEndringService.produceHendelse(
            deltaker = deltaker,
            navAnsatt = behandler,
            enhet = behandlerEnhet,
            endring = HendelseType.EnkeltplassGodkjennPrisendring(
                prisinfo = prisinformasjon,
                begrunnelse = begrunnelse,
            ),
        )
    }

    /**
     * Lagrer prisinnhold og godkjenner innenfor transaksjonen som eies av kalleren.
     * Resultatet styrer hvilke sideeffekter som skal kjøres videre.
     */
    private fun lagreOgGodkjennPrisinformasjon(
        deltaker: Deltaker,
        prisinformasjonId: UUID,
        prisinformasjon: PrisinformasjonDto,
        begrunnelse: String?,
        godkjentAv: UUID,
        godkjentAvEnhet: UUID,
    ): PrisgodkjenningResultat = PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
        deltaker = deltaker,
        prisinformasjonId = prisinformasjonId,
        prisinformasjon = prisinformasjon,
        begrunnelse = begrunnelse,
        godkjentAv = godkjentAv,
        godkjentAvEnhet = godkjentAvEnhet,
    )

    /**
     * Håndterer manuell godkjenning fra Modia med vedtak/statusoppdatering eller prisendringshendelse.
     */
    private suspend fun behandleModiaPrisinformasjon(
        deltaker: Deltaker,
        payload: EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload,
        besluttetAv: HendelseAgent.NavAnsatt,
    ) {
        val behandletAv = payload.behandletAv
        require(behandletAv is HendelseAgent.NavAnsatt) { "Manuell godkjenning krever ansatt som behandler" }

        val prisinformasjon = payload.prisinformasjon.toDto(begrunnelse = payload.behandletBegrunnelse)
        require(prisinformasjon.erGyldigForHendelse(erBekreftetArenaImport = false)) {
            "Ugyldig prisinformasjon for ${payload.totrinnskontrollId}"
        }

        // Nettverkskall må gjøres før transaksjonen starter.
        val (behandler, behandlerEnhet) = navAnsattService.hentNavAnsattOgEnhet(navIdent = behandletAv.navIdent)
        val (godkjenner, godkjennerEnhet) = navAnsattService.hentNavAnsattOgEnhet(navIdent = besluttetAv.navIdent)

        fun lagreOgGodkjennPrisinformasjon(): PrisgodkjenningResultat = lagreOgGodkjennPrisinformasjon(
            deltaker = deltaker,
            prisinformasjonId = payload.totrinnskontrollId,
            prisinformasjon = prisinformasjon,
            begrunnelse = payload.behandletBegrunnelse,
            godkjentAv = godkjenner.id,
            godkjentAvEnhet = godkjennerEnhet.id,
        )

        if (deltaker.status.type == DeltakerStatus.Type.SOKT_INN && deltaker.kilde != Kilde.ARENA) {
            // DeltakerService starter transaksjonen. Databaseendringene i beforeUpsert
            // lagres sammen med deltakeroppdateringen, eller rulles tilbake hvis noe feiler.
            deltakerService.upsertAndProduceDeltakerConditionally(
                deltaker = deltaker,
                beforeUpsert = { deltakerForGodkjenning ->
                    // null hopper over deltakeroppdateringen, men beholder prisgodkjenningen i transaksjonen.
                    when (lagreOgGodkjennPrisinformasjon()) {
                        PrisgodkjenningResultat.ALLEREDE_GODKJENT,
                        PrisgodkjenningResultat.HISTORISK_PRIS_GODKJENT,
                        -> null

                        PrisgodkjenningResultat.GJELDENDE_PRIS_GODKJENT -> {
                            vedtakService.godkjentOkonomiFattVedtak(
                                deltaker = deltakerForGodkjenning,
                                sistEndretAv = behandler,
                                sistEndretAvEnhet = behandlerEnhet,
                            )

                            deltakerForGodkjenning.copy(
                                status = DeltakerUtils.nyDeltakerStatus(
                                    type = deltakerForGodkjenning.statusEtterGodkjentEnkeltplassOkonomi(),
                                ),
                            )
                        }
                    }
                },
                afterUpsert = { oppdatertDeltaker ->
                    distribuerEndringService.produceHendelseForUtkast(
                        deltaker = oppdatertDeltaker,
                        navAnsatt = behandler,
                        enhet = behandlerEnhet,
                    ) { HendelseType.EnkeltplassOkonomiGodkjennUtkast(utkast = it) }
                },
            )
        } else {
            Database.transaction {
                if (lagreOgGodkjennPrisinformasjon() == PrisgodkjenningResultat.GJELDENDE_PRIS_GODKJENT) {
                    publiserPrisendringshendelse(
                        deltaker = deltaker,
                        payload = payload,
                        prisinformasjon = prisinformasjon,
                        behandler = behandler,
                        behandlerEnhet = behandlerEnhet,
                    )
                }
            }
        }
    }

    /**
     * Håndterer systemgodkjenning for bekreftet Arena-migrering uten vedtak eller statusendring.
     */
    private suspend fun behandleArenaPrisinformasjon(
        deltaker: Deltaker,
        payload: EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload,
    ) {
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

        val (behandler, behandlerEnhet) = navAnsattService.hentNavAnsattOgEnhet(navIdent = behandletAv.navIdent)

        Database.transaction {
            val resultat = lagreOgGodkjennPrisinformasjon(
                deltaker = deltaker,
                prisinformasjonId = payload.totrinnskontrollId,
                prisinformasjon = prisinformasjon,
                begrunnelse = payload.behandletBegrunnelse,
                godkjentAv = behandler.id, // fordi godkjenner ikke er en person, bruker vi behandler her
                godkjentAvEnhet = behandlerEnhet.id,
            )

            if (resultat == PrisgodkjenningResultat.GJELDENDE_PRIS_GODKJENT) {
                publiserPrisendringshendelse(
                    deltaker = deltaker,
                    payload = payload,
                    prisinformasjon = prisinformasjon,
                    behandler = behandler,
                    behandlerEnhet = behandlerEnhet,
                )
            }
        }
    }
}

internal fun EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload.harArenaMigreringssignatur(): Boolean {
    val system = when (val aktor = besluttetAv) {
        is HendelseAgent.System -> aktor.system
        is HendelseAgent.NavAnsatt -> return false
    }

    // Denne sjekken er litt skjør
    return system == TILTAKSADMINISTRASJON_SYSTEM &&
        behandletBegrunnelse == ARENA_MIGRERING_BEGRUNNELSE &&
        behandletAv is HendelseAgent.NavAnsatt
}

private const val TILTAKSADMINISTRASJON_SYSTEM = "Tiltaksadministrasjon"
private const val ARENA_MIGRERING_BEGRUNNELSE = "Overført fra Arena"
