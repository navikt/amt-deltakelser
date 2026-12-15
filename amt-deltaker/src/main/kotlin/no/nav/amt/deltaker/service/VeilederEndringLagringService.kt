package no.nav.amt.deltaker.service

import no.nav.amt.deltaker.enkeltplass.EnkeltplassGjennomforingService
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
    private val enkeltplassGjennomforingService: EnkeltplassGjennomforingService,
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
        val prisinformasjonId = if (deltaker.erEnkeltplass) {
            enkeltplassGjennomforingService.utforEndring(
                endringRequest = endringRequest,
                deltaker = deltaker,
                kategoriseringForTiltak = kategoriseringForTiltak,
                navAnsatt = navAnsatt,
            )
        } else {
            require(
                endringRequest !is EndretPrisinfoRequest &&
                    endringRequest !is TilbakekaltPrisendringRequest &&
                    endringRequest !is EndretOpplaringKategoriseringRequest,
            ) {
                "${endringRequest::class.simpleName} er bare tillatt for enkeltplass, deltaker ${deltaker.id}"
            }
            null
        }

        deltakerEndringService.upsertEndring(
            endringRequest = endringRequest,
            endringResultat = endringResultat,
            endretAvNavAnsatt = navAnsatt,
            prisinformasjonId = prisinformasjonId,
        )
    }
}
