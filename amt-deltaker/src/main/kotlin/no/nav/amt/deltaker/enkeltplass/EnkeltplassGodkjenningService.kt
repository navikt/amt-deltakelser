package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelseV1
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
        payload: EnkeltplassHendelseV1,
    ) {
        require(
            payload is EnkeltplassHendelseV1.PrisinformasjonGodkjent ||
                payload is EnkeltplassHendelseV1.PrisinformasjonOpprettet,
        ) {
            "godkjennPrisinformasjon kan kun benyttes for PrisinformasjonGodkjent eller PrisinformasjonOpprettet. deltaker ${deltaker.id}"
        }

        val totrinnskontrollId = when (payload) {
            is EnkeltplassHendelseV1.PrisinformasjonGodkjent -> payload.payload.totrinnskontrollId
            is EnkeltplassHendelseV1.PrisinformasjonOpprettet -> payload.payload.totrinnskontrollId
        }

        val eksisterendePrisinfo = PrisinfoRepository.hentPrisinfo(prisinformasjonId = totrinnskontrollId)
        require(eksisterendePrisinfo == null || eksisterendePrisinfo.gjennomforingId == deltaker.gjennomforing.id) {
            "Prisinformasjon $totrinnskontrollId tilhører en annen gjennomføring"
        }

        // hvis eksisterende prisinfo allerede er godkjent, returner
        if (eksisterendePrisinfo?.status == TotrinnskontrollStatus.GODKJENT) {
            log.info("Prisinfo er allerede godkjent. Deltaker ${deltaker.id}, prisinfo $totrinnskontrollId")
            return
        }

        when (payload) {
            is EnkeltplassHendelseV1.PrisinformasjonGodkjent -> behandleGodkjentPrisinfo(
                deltaker = deltaker,
                prisinformasjonGodkjent = payload,
            )

            is EnkeltplassHendelseV1.PrisinformasjonOpprettet -> behandlePrisinfoOpprettet(
                deltaker = deltaker,
                prisinformasjonOpprettet = payload,
            )
        }
    }

    /**
     * Publiserer endringsvedtakshendelse for en gjeldende godkjent pris.
     */
    private fun publiserPrisendringshendelse(
        deltaker: Deltaker,
        prisinformasjonDto: PrisinformasjonDto,
        behandler: NavAnsatt,
        behandlerEnhet: NavEnhet,
    ) {
        distribuerEndringService.produceHendelse(
            deltaker = deltaker,
            navAnsatt = behandler,
            enhet = behandlerEnhet,
            endring = HendelseType.EnkeltplassGodkjennPrisendring(
                prisinfo = prisinformasjonDto,
                begrunnelse = prisinformasjonDto.begrunnelse,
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
        prisinformasjonDto: PrisinformasjonDto,
        godkjentAv: UUID,
        godkjentAvEnhet: UUID,
    ): PrisgodkjenningResultat = PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
        deltaker = deltaker,
        prisinformasjonId = prisinformasjonId,
        prisinformasjon = prisinformasjonDto,
        begrunnelse = prisinformasjonDto.begrunnelse,
        godkjentAv = godkjentAv,
        godkjentAvEnhet = godkjentAvEnhet,
    )

    /**
     * Håndterer manuell godkjenning fra Modia med vedtak/statusoppdatering eller prisendringshendelse.
     */
    private suspend fun behandleGodkjentPrisinfo(
        deltaker: Deltaker,
        prisinformasjonGodkjent: EnkeltplassHendelseV1.PrisinformasjonGodkjent,
    ) {
        val besluttetPayload = prisinformasjonGodkjent.payload

        val prisinformasjonDto = besluttetPayload.prisinformasjon.toDto(
            begrunnelse = besluttetPayload.behandletBegrunnelse,
        )
        // Nettverkskall må gjøres før transaksjonen starter.
        val (behandler, behandlerEnhet) = navAnsattService.hentNavAnsattOgEnhet(navIdent = besluttetPayload.behandletAv)
        val (godkjenner, godkjennerEnhet) = navAnsattService.hentNavAnsattOgEnhet(navIdent = besluttetPayload.besluttetAv)

        fun lagreOgGodkjennPrisinformasjon(): PrisgodkjenningResultat = lagreOgGodkjennPrisinformasjon(
            deltaker = deltaker,
            prisinformasjonId = besluttetPayload.totrinnskontrollId,
            prisinformasjonDto = prisinformasjonDto,
            godkjentAv = godkjenner.id,
            godkjentAvEnhet = godkjennerEnhet.id,
        )

        if (deltaker.status.type == DeltakerStatus.Type.SOKT_INN) {
            // denne løypa trigger hovedvedtak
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
            // denne løypa trigger endringsvedtak
            Database.transaction {
                if (lagreOgGodkjennPrisinformasjon() == PrisgodkjenningResultat.GJELDENDE_PRIS_GODKJENT) {
                    publiserPrisendringshendelse(
                        deltaker = deltaker,
                        prisinformasjonDto = prisinformasjonDto,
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
    private suspend fun behandlePrisinfoOpprettet(
        deltaker: Deltaker,
        prisinformasjonOpprettet: EnkeltplassHendelseV1.PrisinformasjonOpprettet,
    ) {
        val opprettetPayload = prisinformasjonOpprettet.payload

        val prisinformasjonDto = opprettetPayload.prisinformasjon.toDto(begrunnelse = opprettetPayload.opprettetBegrunnelse)

        val (behandler, behandlerEnhet) = navAnsattService.hentNavAnsattOgEnhet(navIdent = opprettetPayload.opprettetAv)

        Database.transaction {
            val resultat = lagreOgGodkjennPrisinformasjon(
                deltaker = deltaker,
                prisinformasjonId = opprettetPayload.totrinnskontrollId,
                prisinformasjonDto = prisinformasjonDto,
                godkjentAv = behandler.id, // fordi godkjenner ikke er en person, bruker vi behandler her
                godkjentAvEnhet = behandlerEnhet.id,
            )

            if (resultat == PrisgodkjenningResultat.GJELDENDE_PRIS_GODKJENT) {
                publiserPrisendringshendelse(
                    deltaker = deltaker,
                    prisinformasjonDto = prisinformasjonDto,
                    behandler = behandler,
                    behandlerEnhet = behandlerEnhet,
                )
            }
        }
    }
}
