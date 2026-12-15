package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.enkeltplass.kafka.GjennomforingRequestProducer
import no.nav.amt.deltaker.enkeltplass.kafka.payload.gjennomforingrequest.GjennomforingRequestPayload
import no.nav.amt.deltaker.enkeltplass.kafka.payload.gjennomforingrequest.GjennomforingRequestPayload.UpsertEnkeltplass
import no.nav.amt.deltaker.kafka.AmtGjennomforingProducer
import no.nav.amt.deltaker.kafka.toAmtGjennomforingPayload
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattRepository
import no.nav.amt.deltaker.navenhet.NavEnhetRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.repository.OpplaringKategoriseringRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepository
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringValg
import java.util.UUID

/**
 * Håndterer publisering av gjennomføringsforespørsler til Mulighetsrommet via Kafka.
 *
 * Bygger opp korrekt payload basert på deltakerens status og sender til [GjennomforingRequestProducer].
 */
class GjennomforingRequestProducerService(
    private val navEnhetRepository: NavEnhetRepository,
    private val navAnsattRepository: NavAnsattRepository,
    private val vedtakService: VedtakService,
    private val gjennomforingRequestProducer: GjennomforingRequestProducer,
    private val gjennomforingRepository: GjennomforingRepository,
    private val amtGjennomforingProducer: AmtGjennomforingProducer,
) {
    /**
     * Publiserer en request til Mulighetsrommet på gjennomforing-request, og speiler samtidig
     * gjennomføringen til det interne gjennomforing-intern-topicet.
     *
     * Hver publisering til gjennomforing-request betyr at gjennomføringen er opprettet eller endret
     * lokalt. Nedstrøms konsumenter (bl.a. amt-aktivitetskort-publisher og bff-ene) trenger disse
     * gjennomføringsdataene med en gang, uten å vente på retur-runden fra Mulighetsrommet, så vi
     * publiserer alltid gjennomføringen til gjennomforing-intern her.
     */
    private fun produserRequest(payload: GjennomforingRequestPayload) {
        gjennomforingRequestProducer.produce(payload)

        val gjennomforing = gjennomforingRepository.get(payload.gjennomforingId)
            ?: throw NoSuchElementException("Fant ikke deltakerliste med id ${payload.gjennomforingId}")
        amtGjennomforingProducer.produce(gjennomforing.toAmtGjennomforingPayload())
    }

    /**
     * Publiserer gjennomføring basert på ansvarlig Nav-ansatt fra det ufatttede vedtaket.
     *
     * Henter vedtak og tilhørende Nav-ansatt og enhet, og kaller [produserGjennomforingUpsert].
     * Benyttes av `innbyggerGodkjennUtkast`.
     *
     * @param deltaker Deltakeren som skal publiseres.
     */
    fun produserGjennomforing(deltaker: Deltaker) {
        val vedtak = vedtakService.hentIkkeFattetVedtakOrThrow(deltaker.id)
        val ansvarligEnhet = navEnhetRepository.getOrThrow(vedtak.opprettetAvEnhet)
        val ansvarligNavAnsatt = navAnsattRepository.getOrThrow(vedtak.opprettetAv)

        produserGjennomforingUpsert(
            deltaker = deltaker,
            endretAvNavIdent = ansvarligNavAnsatt.navIdent,
            endretAvEnhet = ansvarligEnhet.enhetsnummer,
        )
    }

    /**
     * Sender prisendringsforespørsel til totrinnskontroll, slik at ekstern behandler kan godkjenne eller returnere den.
     * Pristypen kan bare endres når deltakelsen har status `UTKAST_TIL_PAMELDING` eller `SOKT_INN`.
     *
     * @param totrinnskontrollId ID-en til totrinnskontrollen som skal sendes.
     * @param gjennomforingId Gjennomføring-ID-en som prisinformasjonen skal knyttes til.
     * @param begrunnelse Begrunnelsen for prisendringen.
     * @param endretAvNavIdent Nav-ident for saksbehandleren som utfører endringen.
     * @throws IllegalStateException hvis prisinfo mangler for gjennomføringen.
     */
    fun produserPrisinfoEndring(
        totrinnskontrollId: UUID,
        gjennomforingId: UUID,
        begrunnelse: String,
        endretAvNavIdent: String,
    ): UUID {
        val endrePrisinfoPayload = GjennomforingRequestPayload.EnkeltplassEndrePrisinformasjon(
            gjennomforingId = gjennomforingId,
            totrinnskontroll = GjennomforingRequestPayload.Totrinnskontroll(
                id = totrinnskontrollId,
                behandletAv = endretAvNavIdent,
                begrunnelse = begrunnelse,
            ),
            payload = GjennomforingRequestPayload.Prisinformasjon.fromAmtPrisinfo(
                PrisinfoRepoAdapter.hentPrisinfo(
                    gjennomforingId = gjennomforingId,
                    rolle = PrisinfoDbo.Rolle.ENDRING,
                ) ?: throw IllegalStateException("Prisinfo mangler for gjennomføring $gjennomforingId"),
            ),
        )

        produserRequest(endrePrisinfoPayload)

        return totrinnskontrollId
    }

    /**
     * Publiserer oppdatert kategorisering til Mulighetsrommet.
     *
     * @param gjennomforingId Gjennomføring-ID som kategorisering skal knyttes til.
     * @param endretAvNavIdent Nav-ident for veileder som registrerte endringen
     */
    fun publiserEndretInnhold(
        gjennomforingId: UUID,
        endretAvNavIdent: String,
    ) {
        val endreInnholdPayload = GjennomforingRequestPayload.EnkeltplassEndreInnhold(
            gjennomforingId = gjennomforingId,
            behandletAv = endretAvNavIdent,
            payload = OpplaringKategoriseringRepoAdapter
                .hentOpplaringKategoriseringValg(gjennomforingId)
                .toMulighetsrommetKategorisering(),
        )

        produserRequest(endreInnholdPayload)
    }

    /**
     * Publiserer forespørsel til Mulighetsrommet om å tilbakekalle en prisendring.
     *
     * @param gjennomforingId Gjennomføring-ID
     * @param totrinnskontrollId Totrinnskontroll-ID
     * @param endretAvNavIdent Nav-ident for saksbehandleren som utfører endringen.
     */
    fun produserTilbakekallPrisendring(
        gjennomforingId: UUID,
        totrinnskontrollId: UUID,
        endretAvNavIdent: String,
    ): UUID {
        val tilbakekallPrisinfoPayload = GjennomforingRequestPayload.EnkeltplassTilbakekallPrisinformasjon(
            gjennomforingId = gjennomforingId,
            totrinnskontroll = GjennomforingRequestPayload.Totrinnskontroll(
                id = totrinnskontrollId,
                behandletAv = endretAvNavIdent,
            ),
        )

        produserRequest(tilbakekallPrisinfoPayload)

        return totrinnskontrollId
    }

    /**
     * Bygger og sender en gjennomførings-upsert til Mulighetsrommet.
     *
     * Payload-typen bestemmes av deltakerens nåværende status:
     * - [DeltakerStatus.Type.UTKAST_TIL_PAMELDING] → [GjennomforingRequestPayload.EnkeltplassUtkast]
     * - [DeltakerStatus.Type.SOKT_INN] → [GjennomforingRequestPayload.EnkeltplassSoktInn] med totrinnskontroll.
     *   Prisinfo-status oppdateres til [PrisinfoDbo.TotrinnskontrollStatus.SENDT] etter vellykket publisering.
     *
     * @param deltaker Deltakeren som skal upsert-es.
     * @param endretAvNavIdent Nav-ident for saksbehandleren som utfører endringen.
     * @param endretAvEnhet Enhetsnummer for saksbehandlerens enhet.
     */
    fun produserGjennomforingUpsert(
        deltaker: Deltaker,
        endretAvNavIdent: String,
        endretAvEnhet: String,
    ) {
        val upsertPayload = buildUpsertEnkeltplassPayload(
            deltaker = deltaker,
            opprettetAvNavIdent = endretAvNavIdent,
            ansvarligEnhet = endretAvEnhet,
        )

        val gjennomforingRequestPayload = buildGjennomforingRequestPayload(
            deltaker = deltaker,
            upsertPayload = upsertPayload,
            behandletAv = endretAvNavIdent,
        )

        produserRequest(gjennomforingRequestPayload)

        if (gjennomforingRequestPayload is GjennomforingRequestPayload.EnkeltplassSoktInn) {
            PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(
                prisinformasjonId = gjennomforingRequestPayload.totrinnskontroll.id,
                status = PrisinfoDbo.TotrinnskontrollStatus.SENDT,
            )
        }
    }

    /**
     * Bygger [GjennomforingRequestPayload.UpsertEnkeltplass] med prisinfo, kategorisering og ansvarlig enhet.
     *
     * Henter gjeldende ENDRING-prisinfo og opplæringskategorisering for gjennomføringen.
     *
     * @param deltaker Deltakeren tilknyttet gjennomføringen.
     * @param opprettetAvNavIdent Nav-ident for saksbehandleren som oppretter upserten.
     * @param ansvarligEnhet Enhetsnummer for ansvarlig enhet.
     * @return Ferdig bygget upsert-payload.
     */
    internal fun buildUpsertEnkeltplassPayload(
        deltaker: Deltaker,
        opprettetAvNavIdent: String,
        ansvarligEnhet: String,
    ) = UpsertEnkeltplass(
        tiltakskode = deltaker.gjennomforing.tiltakstype.tiltakskode,
        organisasjonsnummer = deltaker.gjennomforing.arrangor?.organisasjonsnummer
            ?: error("Organisasjonsnummer kan ikke være null"),
        ansvarligEnhet = ansvarligEnhet,
        startDato = deltaker.startdato ?: error("Deltaker må ha startdato"),
        sluttDato = deltaker.sluttdato ?: error("Deltaker må ha sluttdato"),
        opprettetAv = opprettetAvNavIdent,
        prisinformasjon = GjennomforingRequestPayload.Prisinformasjon.fromAmtPrisinfo(
            PrisinfoRepoAdapter.hentPrisinfo(
                gjennomforingId = deltaker.gjennomforing.id,
                rolle = PrisinfoDbo.Rolle.ENDRING,
            ) ?: throw IllegalStateException("Prisinfo mangler for gjennomføring ${deltaker.gjennomforing.id}"),
        ),
        kategorisering = OpplaringKategoriseringRepoAdapter
            .hentOpplaringKategoriseringValg(deltaker.gjennomforing.id)
            .toMulighetsrommetKategorisering(),
    )

    /**
     * Bygger riktig [GjennomforingRequestPayload] basert på deltakerens status.
     *
     * - [DeltakerStatus.Type.UTKAST_TIL_PAMELDING] → [GjennomforingRequestPayload.EnkeltplassUtkast]
     * - [DeltakerStatus.Type.SOKT_INN] → [GjennomforingRequestPayload.EnkeltplassSoktInn] med totrinnskontroll
     *
     * @throws IllegalStateException hvis deltakerstatus ikke støttes, eller prisinfo mangler for SOKT_INN.
     */
    internal fun buildGjennomforingRequestPayload(
        deltaker: Deltaker,
        upsertPayload: UpsertEnkeltplass,
        behandletAv: String,
    ) = when (val statusType = deltaker.status.type) {
        DeltakerStatus.Type.UTKAST_TIL_PAMELDING -> GjennomforingRequestPayload.EnkeltplassUtkast(
            gjennomforingId = deltaker.gjennomforing.id,
            payload = upsertPayload,
        )

        DeltakerStatus.Type.SOKT_INN -> {
            val prisinfo = PrisinfoRepository.hentPrisinfo(
                gjennomforingId = deltaker.gjennomforing.id,
                rolle = PrisinfoDbo.Rolle.ENDRING,
            ) ?: error("Fant ikke prisinformasjon for deltakerliste ${deltaker.gjennomforing.id}")

            GjennomforingRequestPayload.EnkeltplassSoktInn(
                gjennomforingId = deltaker.gjennomforing.id,
                payload = upsertPayload,
                totrinnskontroll = GjennomforingRequestPayload.Totrinnskontroll(
                    id = prisinfo.id,
                    behandletAv = behandletAv,
                ),
            )
        }

        else -> throw IllegalStateException("Deltaker ${deltaker.id} har status $statusType")
    }

    companion object {
        internal fun OpplaringKategoriseringValg.toMulighetsrommetKategorisering() = UpsertEnkeltplass.OpplaringKategorisering(
            sertifiseringer = valgteSertifiseringer,
            verdier = valgteKategoriseringer.associate { it.representerer to it.valg.keys },
        )
    }
}
