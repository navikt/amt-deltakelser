package no.nav.amt.deltaker.api.response

import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.internapi.deltaker.response.DeltakelsesmengdeResponse
import no.nav.amt.internapi.deltaker.response.DeltakelsesmengderResponse
import no.nav.amt.internapi.deltaker.response.nesteTilVisning
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengder

/**
 * Bygger respons for deltakelsesmengder uten databaseoppslag eller tjenesteavhengigheter.
 */
internal object DeltakelsesmengderResponseBuilder {
    /**
     * Avgrenser historikkens mengdeperioder og finner neste og siste mengde til visning.
     *
     * @param deltaker deltakeren med faktiske start- og sluttdatoer
     * @param historikk historikken som brukes til å beregne mengdeperiodene
     * @return neste og siste mengde, eller `null` hvis ingen gyldige mengdeperioder finnes
     */
    fun build(
        deltaker: Deltaker,
        historikk: List<DeltakerHistorikk>,
    ): DeltakelsesmengderResponse? {
        // Vedtak, Arena-import og mengdeendringer gir mengdene. Endret oppstartsdato
        // fra Nav eller arrangør flytter periodenes start i historikkberegningen.
        val deltakelsesmengder = historikk.toDeltakelsesmengder()

        // Avgrens også mot deltakerens faktiske datoer: første mengde skal ikke
        // starte før oppstart, og endringer etter sluttdato skal ikke vises.
        val avgrensedeMengder = if (deltaker.startdato != null) {
            deltakelsesmengder.periode(deltaker.startdato, deltaker.sluttdato)
        } else {
            deltakelsesmengder
        }

        // Uten gyldige mengdeperioder returneres null for hele deltakelsesmengder-feltet.
        // Finnes en periode, bevares den selv om prosent og dager er tømt.
        val sisteMengde = avgrensedeMengder.lastOrNull()
        return if (sisteMengde == null) {
            null
        } else {
            DeltakelsesmengderResponse(
                // Bare senere endringer vises som neste periode. Mengden fra selve
                // oppstarten vises allerede fra deltakerresponsens toppnivåfelter.
                nesteDeltakelsesmengde = avgrensedeMengder
                    .nesteTilVisning(deltaker.startdato)
                    ?.let(DeltakelsesmengdeResponse::fromDeltakelsesmengde),
                // Endringsskjemaet trenger siste planlagte mengde selv om den ikke vises som «neste».
                sisteDeltakelsesmengde = DeltakelsesmengdeResponse.fromDeltakelsesmengde(sisteMengde),
            )
        }
    }
}
