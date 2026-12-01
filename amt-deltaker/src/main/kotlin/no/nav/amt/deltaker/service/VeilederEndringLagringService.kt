package no.nav.amt.deltaker.service

import no.nav.amt.deltaker.enkeltplass.GjennomforingProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringService
import no.nav.amt.deltaker.veileder.endring.VellykketEndring
import no.nav.amt.internapi.deltaker.request.EndretOpplaringKategoriseringRequest
import no.nav.amt.internapi.deltaker.request.EndretPrisinfoRequest
import no.nav.amt.internapi.deltaker.request.EndringRequest
import no.nav.amt.internapi.deltaker.request.TilbakekaltPrisendringRequest
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse
import no.nav.amt.lib.models.person.NavAnsatt

class VeilederEndringLagringService(
    private val gjennomforingProducerService: GjennomforingProducerService,
    private val deltakerEndringService: DeltakerEndringService,
) {
    /**
     * Lagrer eventuell gjennomføringsendring før deltakerendringen og tilhørende hendelse.
     * Prisendringer og tilbakekall påføres prisinformasjons-ID før deltakerendringen lagres.
     *
     * Kalles fra beforeUpsert i deltakerens eksisterende transaksjon. Starter ingen ny transaksjon
     * og henter ikke kodeverk eksternt. Feil videreføres til kalleren.
     *
     * @param deltaker deltakeren fra beforeUpsert, inkludert oppdatert sistEndret-tidspunkt
     * @param endringRequest veilederens opprinnelige endringsforespørsel
     * @param endringResultat det beregnede endringsresultatet som skal lagres
     * @param navAnsatt den oppslåtte Nav-ansatte som utfører endringen
     * @param kategoriseringForTiltak kodeverk hentet før transaksjonen, påkrevd ved endret kategorisering
     */
    fun lagreEndring(
        deltaker: Deltaker,
        endringRequest: EndringRequest,
        endringResultat: VellykketEndring,
        navAnsatt: NavAnsatt,
        kategoriseringForTiltak: OpplaringKategoriseringResponse?,
    ) {
        val endringsRequestForUpsert = lagreGjennomforingsendring(
            deltaker = deltaker,
            endringRequest = endringRequest,
            navAnsatt = navAnsatt,
            kategoriseringForTiltak = kategoriseringForTiltak,
        )

        deltakerEndringService.upsertEndring(
            endringRequest = endringsRequestForUpsert,
            endringResultat = endringResultat,
            endretAvNavAnsatt = navAnsatt,
        )
    }

    /**
     * Lagrer og produserer gjennomføringsendringen for kategorisering, prisendring eller tilbakekall.
     * Returnerer forespørselen med eventuell prisinformasjons-ID. Andre endringstyper returneres uendret.
     */
    private fun lagreGjennomforingsendring(
        deltaker: Deltaker,
        endringRequest: EndringRequest,
        navAnsatt: NavAnsatt,
        kategoriseringForTiltak: OpplaringKategoriseringResponse?,
    ): EndringRequest = when (endringRequest) {
        is EndretOpplaringKategoriseringRequest -> {
            gjennomforingProducerService.lagreOgProduserEnkeltplassEndreInnhold(
                gjennomforingId = deltaker.gjennomforing.id,
                kodeverkValg = endringRequest.kodeverkValg(),
                sertifiseringValg = endringRequest.sertifiseringValg,
                kategoriseringForTiltak = kategoriseringForTiltak ?: error("Kodeverk mangler"),
                endretAvNavIdent = navAnsatt.navIdent,
            )

            endringRequest
        }

        is EndretPrisinfoRequest -> {
            val prisinformasjonId = gjennomforingProducerService.lagreOgProduserPrisinfoEndring(
                gjennomforingId = deltaker.gjennomforing.id,
                prisinfo = endringRequest.prisinfo,
                begrunnelse = requireNotNull(endringRequest.begrunnelse) {
                    "${endringRequest::class.simpleName} krever begrunnelse for deltaker ${deltaker.id}"
                },
                endretAvNavIdent = endringRequest.endretAv,
                deltakerStatus = deltaker.status.type,
            )

            endringRequest.copy(prisinformasjonId = prisinformasjonId)
        }

        is TilbakekaltPrisendringRequest -> {
            val prisinformasjonId = gjennomforingProducerService.produserTilbakekallPrisendring(
                deltakerId = deltaker.id,
                endretAvNavIdent = endringRequest.endretAv,
            )

            endringRequest.copy(prisinformasjonId = prisinformasjonId)
        }

        else -> endringRequest
    }
}
