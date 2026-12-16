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
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringRepository
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.person.NavAnsatt
import no.nav.amt.lib.models.person.NavEnhet
import no.nav.amt.lib.utils.database.Database
import org.slf4j.LoggerFactory
import java.time.ZoneId

/**
 * Lagrer prisgodkjenninger og håndterer tilhørende vedtak, statusendringer og hendelser.
 *
 * @param deltakerService Lagrer og publiserer deltakerendringen i samme transaksjon som prisgodkjenningen.
 * @param vedtakService Fatter vedtak ved førstegangsgodkjenning av Komet-deltaker med status SOKT_INN.
 * @param distribuerEndringService Publiserer hendelse for vedtaksutkast eller prisendringshendelse.
 * @param navAnsattService Henter behandler, godkjenner og tilhørende enheter før transaksjonen.
 * @param deltakerEndringRepository Lagrer godkjente prisopplysninger i deltakerhistorikken.
 */
class EnkeltplassGodkjenningService(
    private val deltakerService: DeltakerService,
    private val vedtakService: VedtakService,
    private val distribuerEndringService: DistribuerEndringService,
    private val navAnsattService: NavAnsattService,
    private val deltakerEndringRepository: DeltakerEndringRepository,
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
     *   - Systemgodkjenning: tillates bare for bekreftet Arena-migrering og publiserer prisendringshendelse.
     * - `HISTORISK_PRIS_GODKJENT`: lagrer prisgodkjenningen i pristabellene, men oppretter ingen
     *   `DeltakerEndring`, deltakerstatusendring eller publisering.
     * - `ALLEREDE_GODKJENT`: idempotent no-op, ingen ny lagring eller publisering.
     *
     * @param deltaker Enkeltplassdeltakeren som prisen gjelder for.
     * @param payload Godkjenningsbeslutning med prisinnhold, behandler og beslutter.
     * @throws IllegalArgumentException hvis payloaden ikke er `PrisinformasjonGodkjent` eller
     * `PrisinformasjonOpprettet`, prisen tilhører en annen gjennomføring, vedtaket allerede er fattet, eller en
     * ukjent pris-ID ikke er første pris på en Arena-enkeltplass.
     * @throws IllegalStateException hvis godkjenning av en deltaker med status `SOKT_INN` mangler start- eller
     * sluttdato, vedtaket mangler eller er avbrutt.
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

        // samler felles lagring og godkjenning for begge statusløpene
        fun lagreOgGodkjennPrisinformasjon() = PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
            deltaker = deltaker,
            prisinformasjonId = besluttetPayload.totrinnskontrollId,
            prisinformasjon = prisinformasjonDto,
            begrunnelse = prisinformasjonDto.begrunnelse,
            godkjentAv = godkjenner.id,
            godkjentAvEnhet = godkjennerEnhet.id,
        )

        fun lagreGodkjentPrisinfoEndring(endring: DeltakerEndring.Endring) {
            deltakerEndringRepository.upsert(
                DeltakerEndring(
                    // Pris-ID brukes som stabil historikk-ID slik at replay upserter samme rad.
                    id = besluttetPayload.totrinnskontrollId,
                    deltakerId = deltaker.id,
                    endring = endring,
                    endretAv = behandler.id,
                    endretAvEnhet = behandlerEnhet.id,
                    endret = prisinformasjonGodkjent.tidspunkt.atZone(ZoneId.systemDefault()).toLocalDateTime(),
                    forslag = null,
                ),
            )
        }

        if (deltaker.status.type == DeltakerStatus.Type.SOKT_INN) {
            // denne løypa trigger hovedvedtak
            deltakerService.upsertAndProduceDeltakerConditionally(
                deltaker = deltaker,
                beforeUpsert = { deltakerForGodkjenning ->
                    // selv om det tidligere i flyten er sjekket om prisinfo er godkjent, kan status være endret
                    when (lagreOgGodkjennPrisinformasjon()) {
                        PrisgodkjenningResultat.ALLEREDE_GODKJENT,
                        PrisgodkjenningResultat.HISTORISK_PRIS_GODKJENT,
                        -> null // hopper over deltakeroppdateringen og afterUpsert

                        PrisgodkjenningResultat.GJELDENDE_PRIS_GODKJENT -> {
                            val vedtak = vedtakService.godkjentOkonomiFattVedtak(
                                deltaker = deltakerForGodkjenning,
                                sistEndretAv = behandler,
                                sistEndretAvEnhet = behandlerEnhet,
                            )

                            lagreGodkjentPrisinfoEndring(
                                endring = DeltakerEndring.Endring.GodkjennPrisinfoHovedvedtak(
                                    prisinformasjonId = besluttetPayload.totrinnskontrollId,
                                    prisinformasjon = prisinformasjonDto,
                                    vedtak = vedtak,
                                ),
                            )

                            // endre status fra SOKT_INN til en av VENTER_PA_OPPSTART, DELTAR eller FULLFORT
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
                    lagreGodkjentPrisinfoEndring(
                        endring = DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak(
                            prisinformasjonId = besluttetPayload.totrinnskontrollId,
                            prisinformasjon = prisinformasjonDto,
                        ),
                    )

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
     * Håndterer systemgodkjenning for bekreftet Arena-migrering uten hovedvedtak eller deltakerstatusendring.
     */
    private suspend fun behandlePrisinfoOpprettet(
        deltaker: Deltaker,
        prisinformasjonOpprettet: EnkeltplassHendelseV1.PrisinformasjonOpprettet,
    ) {
        val opprettetPayload = prisinformasjonOpprettet.payload
        val prisinformasjonDto = opprettetPayload.prisinformasjon.toDto(begrunnelse = opprettetPayload.opprettetBegrunnelse)
        val (opprettetAv, opprettetAvEnhet) = navAnsattService.hentNavAnsattOgEnhet(navIdent = opprettetPayload.opprettetAv)

        Database.transaction {
            val resultat = PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                deltaker = deltaker,
                prisinformasjonId = opprettetPayload.totrinnskontrollId,
                prisinformasjon = prisinformasjonDto,
                begrunnelse = prisinformasjonDto.begrunnelse,
                // fordi godkjenner ikke er en person i denne flyten, bruker vi ansatt som opprettet prisinfo i tiltaksadmin
                godkjentAv = opprettetAv.id,
                godkjentAvEnhet = opprettetAvEnhet.id,
            )

            if (resultat == PrisgodkjenningResultat.GJELDENDE_PRIS_GODKJENT) {
                deltakerEndringRepository.upsert(
                    DeltakerEndring(
                        // Pris-ID brukes som stabil historikk-ID slik at replay upserter samme rad.
                        id = opprettetPayload.totrinnskontrollId,
                        deltakerId = deltaker.id,
                        endring = DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak(
                            prisinformasjonId = opprettetPayload.totrinnskontrollId,
                            prisinformasjon = prisinformasjonDto,
                        ),
                        endretAv = opprettetAv.id,
                        endretAvEnhet = opprettetAvEnhet.id,
                        endret = prisinformasjonOpprettet.tidspunkt.atZone(ZoneId.systemDefault()).toLocalDateTime(),
                        forslag = null,
                    ),
                )

                publiserPrisendringshendelse(
                    deltaker = deltaker,
                    prisinformasjonDto = prisinformasjonDto,
                    behandler = opprettetAv,
                    behandlerEnhet = opprettetAvEnhet,
                )
            }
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
}
