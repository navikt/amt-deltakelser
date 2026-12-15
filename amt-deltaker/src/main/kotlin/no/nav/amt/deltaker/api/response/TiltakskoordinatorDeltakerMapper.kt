package no.nav.amt.deltaker.api.response

import no.nav.amt.deltaker.repository.TiltakskoordinatorDeltakerRow
import no.nav.amt.internapi.tiltakskoordinator.response.TiltakskoordinatorDeltakerIListeResponse
import no.nav.amt.internapi.tiltakskoordinator.response.TiltakskoordinatorNavBrukerResponse
import java.util.UUID

internal object TiltakskoordinatorDeltakerMapper {
    fun build(
        deltaker: TiltakskoordinatorDeltakerRow,
        deltakerIdToErLaastForEndringerMap: Map<UUID, Boolean>,
        erDigitalFallbackMap: Map<String, Boolean>?,
    ): TiltakskoordinatorDeltakerIListeResponse {
        val erDigital = deltaker.erDigitalCached
            ?: erDigitalFallbackMap?.get(deltaker.personident)
            ?: true

        val ikkeDigitalOgManglerAdresse = !(erDigital || deltaker.harAdresse)

        val erLaastForEndringer = deltakerIdToErLaastForEndringerMap[deltaker.id]
            ?: throw NoSuchElementException("Fant ikke deltaker-id ${deltaker.id} i map")

        return TiltakskoordinatorDeltakerIListeResponse(
            id = deltaker.id,
            status = deltaker.status,
            navBruker = TiltakskoordinatorNavBrukerResponse(
                personident = deltaker.personident,
                fornavn = deltaker.fornavn,
                mellomnavn = deltaker.mellomnavn,
                etternavn = deltaker.etternavn,
                erSkjermet = deltaker.erSkjermet,
                adressebeskyttelse = deltaker.adressebeskyttelse,
                navEnhet = deltaker.navEnhetNavn,
                ikkeDigitalOgManglerAdresse = ikkeDigitalOgManglerAdresse,
            ),
            startdato = deltaker.startdato,
            sluttdato = deltaker.sluttdato,
            soktInnDato = deltaker.soktInnDato,
            erManueltDeltMedArrangor = deltaker.erManueltDeltMedArrangor,
            harAktivtForslag = deltaker.harAktivtForslag,
            sisteVurderingstype = deltaker.sisteVurderingstype,
            kanEndres = !erLaastForEndringer,
        )
    }
}
