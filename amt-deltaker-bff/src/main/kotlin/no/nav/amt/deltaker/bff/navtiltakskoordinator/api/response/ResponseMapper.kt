package no.nav.amt.deltaker.bff.navtiltakskoordinator.api.response

import no.nav.amt.deltaker.bff.commonresponse.TiltakskodeResponse
import no.nav.amt.deltaker.bff.model.DeltakerModel
import no.nav.amt.deltaker.bff.navtiltakskoordinator.model.Tiltakskoordinator
import no.nav.amt.deltaker.bff.navtiltakskoordinator.ulestdeltakerhendelse.model.UlestHendelse
import no.nav.amt.deltaker.bff.veileder.api.response.ForslagResponse
import no.nav.amt.internapi.deltaker.response.DeltakerStatusResponse.Aarsak
import no.nav.amt.internapi.deltaker.response.GjennomforingResponse
import no.nav.amt.internapi.deltaker.response.NavVeilederResponse
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltakerliste.GjennomforingPameldingType
import no.nav.amt.lib.models.deltakerliste.GjennomforingType

object ResponseMapper {
    fun buildDeltakerDetaljerResponse(
        deltaker: DeltakerModel,
        tilgangTilBruker: Boolean,
        ulesteHendelser: List<UlestHendelse>,
    ) = with(deltaker) {
        val (fornavn, mellomnavn, etternavn) = deltaker.navBruker.getVisningsnavn(tilgangTilBruker)
        // Forslag kan inneholde identifiserende fritekst i flere nestede felt.
        val aktiveForslag = endringsforslagFraArrangor
            .filter { forslag -> tilgangTilBruker && forslag.status == ForslagFraTiltaksarrangor.Status.VenterPaSvar }
            .map {
                ForslagResponse.fromForslag(
                    forslag = it,
                    arrangornavn = gjennomforing.arrangor?.navn
                        ?: throw IllegalStateException("Kan ikke ha forslag på en deltakelse uten arrangør"),
                    ansatte = emptyMap(), // trenger ikke ansatte eller enheter
                    enheter = emptyMap(),
                )
            }

        DeltakerDetaljerResponse(
            id = id,
            fornavn = fornavn,
            mellomnavn = mellomnavn,
            etternavn = etternavn,
            fodselsnummer = if (tilgangTilBruker) navBruker.personident else null,
            status = DeltakerStatusResponse(
                type = status.type,
                aarsak = status.aarsak?.let {
                    Aarsak(
                        type = it.type,
                        beskrivelse = it.beskrivelse.takeIf { tilgangTilBruker },
                    )
                },
            ),
            startdato = startdato,
            sluttdato = sluttdato,
            navEnhet = navBruker.navEnhet,
            navVeileder = navBruker.navVeileder ?: NavVeilederResponse(
                navn = null,
                telefonnummer = null,
                epost = null,
            ),
            vurdering = sisteVurdering?.let {
                if (tilgangTilBruker) it else it.copy(begrunnelse = null)
            },
            beskyttelsesmarkering = navBruker.beskyttelsesmarkeringer,
            innsatsgruppe = navBruker.innsatsgruppe,
            tiltakskode = TiltakskodeResponse(deltaker.gjennomforing.tiltak.tiltakskode),
            tilgangTilBruker = tilgangTilBruker,
            aktiveForslag = aktiveForslag,
            ulesteHendelser = ulesteHendelser.map {
                val response = UlestHendelseResponse(it)
                // Med persontilgang beholdes all fritekst. Bare responsen uten persontilgang renses.
                if (tilgangTilBruker) response else response.utenFritekst()
            },
            oppstartstype = gjennomforing.oppstart,
            // Hvorfor er denne optional?
            pameldingstype = gjennomforing.pameldingstype ?: GjennomforingPameldingType.TRENGER_GODKJENNING,
            deltakelsesinnhold = getDeltakelsesinnholdAnnet(
                harTilgangTilBruker = tilgangTilBruker,
                pameldingstype = gjennomforing.pameldingstype,
                deltakelsesinnhold = deltakelsesinnhold,
            ),
            erEnkeltplass = gjennomforing.erEnkeltplass,
        )
    }

    fun buildGjennomforing(
        gjennomforingResponse: GjennomforingResponse,
        koordinatortilganger: List<Tiltakskoordinator>,
    ) = with(gjennomforingResponse) {
        DeltakerlisteResponse(
            id = id,
            navn = navn,
            tiltakskode = TiltakskodeResponse(tiltakstype.tiltakskode),
            startdato = startDato,
            sluttdato = sluttDato,
            oppstartstype = oppstart,
            apentForPamelding = apentForPamelding,
            antallPlasser = antallPlasser,
            pameldingstype = pameldingstype ?: GjennomforingPameldingType.TRENGER_GODKJENNING,
            koordinatorer = koordinatortilganger.map(DeltakerlisteResponse::TiltakskoordinatorResponse),
            erEnkeltplass = type == GjennomforingType.Enkeltplass,
        )
    }

    internal fun getDeltakelsesinnholdAnnet(
        harTilgangTilBruker: Boolean,
        pameldingstype: GjennomforingPameldingType?,
        deltakelsesinnhold: Deltakelsesinnhold?,
    ): String? = if (!harTilgangTilBruker || pameldingstype == null || pameldingstype == GjennomforingPameldingType.DIREKTE_VEDTAK) {
        null
    } else {
        deltakelsesinnhold?.getAnnetFritekstBeskrivelse()
    }
}
