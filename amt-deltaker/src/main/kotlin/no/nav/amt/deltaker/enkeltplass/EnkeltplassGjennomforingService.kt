package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.repository.OpplaringKategoriseringRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.internapi.deltaker.request.EndretOpplaringKategoriseringRequest
import no.nav.amt.internapi.deltaker.request.EndretPrisinfoRequest
import no.nav.amt.internapi.deltaker.request.EndringRequest
import no.nav.amt.internapi.deltaker.request.TilbakekaltPrisendringRequest
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.deltakerliste.SertifiseringValg
import no.nav.amt.lib.models.person.NavAnsatt
import java.util.UUID

class EnkeltplassGjennomforingService(
    private val gjennomforingRequestProducerService: GjennomforingRequestProducerService,
    private val deltakerService: DeltakerService,
) {
    /**
     * Utfører endringer på gjennomføring der requesten tilsier at det vil være nødvendig
     * Upserter endringen i database og publiserer endringen videre
     */
    fun utforEndring(
        endringRequest: EndringRequest,
        deltaker: Deltaker,
        kategoriseringForTiltak: OpplaringKategoriseringResponse?,
        navAnsatt: NavAnsatt,
    ): UUID? {
        // årsaken til when-uttrykket her er at prisendringer må påføres prisinformasjonId
        return when (endringRequest) {
            is EndretOpplaringKategoriseringRequest -> {
                // Endring iverksettes rett på deltaker
                lagreEndretInnhold(
                    gjennomforingId = deltaker.gjennomforing.id,
                    kodeverkValg = endringRequest.kodeverkValg(),
                    sertifiseringValg = endringRequest.sertifiseringValg,
                    kategoriseringForTiltak = kategoriseringForTiltak ?: error("Kodeverk mangler"),
                    endretAvNavIdent = navAnsatt.navIdent,
                )
                null
            }

            is EndretPrisinfoRequest -> {
                lagrePrisEndring(
                    gjennomforingId = deltaker.gjennomforing.id,
                    prisinfo = endringRequest.prisinfo,
                    begrunnelse = requireNotNull(endringRequest.begrunnelse) {
                        "${endringRequest::class.simpleName} krever begrunnelse for deltaker ${deltaker.id}"
                    },
                    endretAvNavIdent = endringRequest.endretAv,
                    deltakerStatus = deltaker.status.type,
                )
            }

            is TilbakekaltPrisendringRequest -> {
                // Prisinfo id er ikke med i frontend requesten, derfor må den hentes og returneres
                tilbakekallPrisendring(
                    deltakerId = deltaker.id,
                    endretAvNavIdent = endringRequest.endretAv,
                )
            }

            else -> null
        }
    }

    /**
     * Prisinfo lagres med status [no.nav.amt.deltaker.repository.dbo.PrisinfoDbo.TotrinnskontrollStatus.SENDT]
     * og kobles til gjennomføringen som ENDRING.
     * Endring av prisinfo må godkjennes i tiltaksadministrasjon og det mottas da en totrinnskontroll melding
     */
    fun lagrePrisEndring(
        gjennomforingId: UUID,
        prisinfo: PrisinformasjonDto,
        begrunnelse: String,
        endretAvNavIdent: String,
        deltakerStatus: DeltakerStatus.Type,
    ): UUID {
        PrisinfoRepoAdapter.validerPrisinfoTypeKanEndres(
            gjennomforingId = gjennomforingId,
            nyPrisinformasjon = prisinfo,
            deltakerStatus = deltakerStatus,
        )

        val totrinnskontrollId = PrisinfoRepoAdapter.lagreNyVentendePrisinfo(
            gjennomforingId = gjennomforingId,
            prisinformasjon = prisinfo,
            begrunnelse = begrunnelse,
        )
        gjennomforingRequestProducerService.produserPrisinfoEndring(
            totrinnskontrollId = totrinnskontrollId,
            gjennomforingId = gjennomforingId,
            endretAvNavIdent = endretAvNavIdent,
            begrunnelse = begrunnelse,
        )

        return totrinnskontrollId
    }

    /**
     * Lagrer endringer i innhold/kodeverk og publiserer.
     *
     * @param gjennomforingId Gjennomføring-ID som kategorisering skal knyttes til.
     * @param kodeverkValg Kodeverkverdier som skal lagres.
     * @param sertifiseringValg Sertifiseringer som skal lagres.
     * @param kategoriseringForTiltak Alle tilgjengelig kategoriseringsvalg for gjennomføringen.
     * @param endretAvNavIdent Nav-ident for veileder som registrerte endringen
     */
    fun lagreEndretInnhold(
        gjennomforingId: UUID,
        kodeverkValg: Set<UUID>?,
        sertifiseringValg: Set<SertifiseringValg>?,
        kategoriseringForTiltak: OpplaringKategoriseringResponse,
        endretAvNavIdent: String,
    ) {
        val opplaringKategoriseringValg = kategoriseringForTiltak.toOpplaringKategoriseringValg(
            kategoriseringValg = kodeverkValg ?: emptySet(),
            sertifiseringValg = sertifiseringValg ?: emptySet(),
        )

        OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
            gjennomforingId = gjennomforingId,
            valgteVerdier = kodeverkValg?.let { opplaringKategoriseringValg.valgteKategoriseringer },
            valgteSertifiseringer = sertifiseringValg?.let { opplaringKategoriseringValg.valgteSertifiseringer },
        )

        gjennomforingRequestProducerService.publiserEndretInnhold(
            gjennomforingId = gjennomforingId,
            endretAvNavIdent = endretAvNavIdent,
        )
    }

    /**
     * Fjerner kopling mellom gjennomføring og prisinfo, og produserer melding til Mulighetsrommet
     * om tilbakekalling av prisendring.
     *
     * @param deltakerId Deltaker-ID
     * @param endretAvNavIdent Nav ansatt som utførte endringen
     */
    fun tilbakekallPrisendring(
        deltakerId: UUID,
        endretAvNavIdent: String,
    ): UUID {
        val deltaker = deltakerService.getOrThrow(deltakerId)
        val gjennomforingId = deltaker.gjennomforing.id
        val prisinformasjonId = PrisinfoRepoAdapter.tilbakekallPrisinfoEndring(gjennomforingId = gjennomforingId)

        gjennomforingRequestProducerService.produserTilbakekallPrisendring(
            gjennomforingId = gjennomforingId,
            totrinnskontrollId = prisinformasjonId,
            endretAvNavIdent = endretAvNavIdent,
        )

        return prisinformasjonId
    }
}
