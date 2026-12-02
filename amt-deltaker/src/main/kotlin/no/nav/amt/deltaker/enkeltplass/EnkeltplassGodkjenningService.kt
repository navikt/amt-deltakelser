package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.HendelseAgent
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.erGyldigForHendelse
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.toDto
import no.nav.amt.deltaker.extensions.statusEtterGodkjentEnkeltplassOkonomi
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter.PrisgodkjenningResultat
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.deltaker.utils.DeltakerUtils
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.utils.database.Database
import org.slf4j.LoggerFactory

/**
 * Følger opp manuelt godkjent prisinformasjon fra Mulighetsrommet.
 * Aktiv prisgodkjenning utløser vedtak og statusendring for SOKT_INN fra Komet, ellers en prisendringshendelse.
 * Historiske priser godkjennes uten deltakerendringer; Arena-systemimport håndteres separat.
 *
 * @param deltakerService Lagrer og publiserer deltakeren i samme transaksjon som første prisgodkjenning.
 * @param vedtakService Fatter vedtak når økonomien godkjennes for en innsøkt deltaker fra Komet.
 * @param distribuerEndringService Publiserer hendelser om første godkjenning eller prisendring.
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
     * Lagrer manuelt godkjent pris og følger opp aktiv prisendring med vedtak og deltakerstatus
     * for SOKT_INN fra Komet, ellers en prisendringshendelse. Arena-deltakere får aldri nytt hovedvedtak
     * eller endret deltakerstatus her. Historiske priser godkjennes uten denne oppfølgingen.
     * Allerede godkjente priser utløser ingen nye databaseendringer eller publiseringer her.
     * Førstegangsgodkjenning ignoreres hvis Komet-deltakeren er IKKE_AKTUELL før vedtaket er fattet.
     *
     * Ansattoppslag skjer før transaksjonen. DeltakerService eier transaksjonen for SOKT_INN fra Komet;
     * ellers opprettes transaksjonen her.
     * For aktiv pris på SOKT_INN fra Komet kreves startdato, sluttdato og et uavbrutt vedtak som ikke er fattet.
     *
     * @param deltaker Enkeltplassdeltakeren som prisen og eventuell statusendring gjelder.
     * @param payload Godkjenningsbeslutningen med prisinnhold og Nav-ansatte som behandler og beslutter.
     * @throws IllegalArgumentException hvis behandler eller beslutter ikke er Nav-ansatt, prisinnholdet
     * er ugyldig, vedtaket allerede er fattet, eller en prisendring uten vedtaksoppfølging mangler begrunnelse.
     * @throws IllegalStateException hvis nødvendige datoer eller vedtak mangler, eller vedtaket er avbrutt.
     */
    suspend fun godkjennPrisinformasjon(
        deltaker: Deltaker,
        payload: EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload,
    ) {
        // Et avbrutt førstegangsinnsøk er ikke en senere prisendring.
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

        val besluttetAv = payload.besluttetAv
        require(besluttetAv is HendelseAgent.NavAnsatt) { "Manuell godkjenning krever ansatt som beslutter" }

        val behandletAv = payload.behandletAv
        require(behandletAv is HendelseAgent.NavAnsatt) { "Manuell godkjenning krever ansatt som behandler" }

        val prisinformasjon = payload.prisinformasjon.toDto(begrunnelse = payload.behandletBegrunnelse)
        require(prisinformasjon.erGyldigForHendelse(erBekreftetArenaImport = false)) {
            "Ugyldig prisinformasjon for ${payload.totrinnskontrollId}"
        }

        // Nettverkskall må gjøres før transaksjonen starter.
        val (behandler, behandlerEnhet) = navAnsattService.hentNavAnsattOgEnhet(navIdent = behandletAv.navIdent)
        val (godkjenner, godkjennerEnhet) = navAnsattService.hentNavAnsattOgEnhet(navIdent = besluttetAv.navIdent)

        /**
         * Lagrer pris og godkjenning i transaksjonen som eies av kallstedet.
         *
         * @return Om prisen allerede var godkjent, ble godkjent historisk eller ble gjeldende.
         */
        fun lagreOgGodkjennPrisinformasjon(): PrisgodkjenningResultat = PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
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
                when (lagreOgGodkjennPrisinformasjon()) {
                    PrisgodkjenningResultat.ALLEREDE_GODKJENT,
                    PrisgodkjenningResultat.HISTORISK_PRIS_GODKJENT,
                    -> Unit

                    PrisgodkjenningResultat.GJELDENDE_PRIS_GODKJENT -> {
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
                }
            }
        }
    }
}
