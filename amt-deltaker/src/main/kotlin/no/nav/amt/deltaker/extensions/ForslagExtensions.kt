package no.nav.amt.deltaker.extensions

import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor

fun ForslagFraTiltaksarrangor.skalInkluderesIHistorikk() = when (this.status) {
    is ForslagFraTiltaksarrangor.Status.Avvist,
    is ForslagFraTiltaksarrangor.Status.Erstattet,
    is ForslagFraTiltaksarrangor.Status.Tilbakekalt,
    -> true

    is ForslagFraTiltaksarrangor.Status.Godkjent,
    ForslagFraTiltaksarrangor.Status.VenterPaSvar,
    -> false
}
