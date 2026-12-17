package no.nav.amt.lib.models.deltaker.deltakelsesmengde

import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.Deltakelsesmengde.Companion.FALLBACK_DELTAKELSESPROSENT

/**
 * Konverterer historikk til deltakelsesmengder for `deltaker-v1` og `deltaker-ekstern-v1`.
 *
 * Bruker ingen prosentfallback. Poster uten både prosent og dager utelates.
 */
fun List<DeltakerHistorikk>.toDeltakelsesmengderForDeltakerV1OgEksternV1() =
    toDeltakelsesmengder { it.toDeltakelsesmengdeForDeltakerV1OgEksternV1() }

/**
 * Konverterer historikk til deltakelsesmengder for tiltaksarrangørflaten.
 *
 * Endringer uten prosent får 100 %. Vedtak og import uten prosent utelates.
 */
fun List<DeltakerHistorikk>.toDeltakelsesmengderForTiltaksarrangor() = toDeltakelsesmengder { it.toDeltakelsesmengdeForTiltaksarrangor() }

private fun DeltakerHistorikk.toDeltakelsesmengdeForDeltakerV1OgEksternV1() = when (this) {
    is DeltakerHistorikk.Endring ->
        endring
            .toDeltakelsesmengde()
            ?.takeUnless { it.deltakelsesprosent == null && it.dagerPerUke == null }

    is DeltakerHistorikk.Vedtak -> vedtak.toDeltakelsesmengde()
    is DeltakerHistorikk.ImportertFraArena -> importertFraArena.toDeltakelsesmengde()
    else -> null
}

private fun DeltakerHistorikk.toDeltakelsesmengdeForTiltaksarrangor() = when (this) {
    is DeltakerHistorikk.Endring ->
        endring
            .toDeltakelsesmengde()
            ?.let { it.copy(deltakelsesprosent = it.deltakelsesprosent ?: FALLBACK_DELTAKELSESPROSENT) }

    is DeltakerHistorikk.Vedtak ->
        vedtak
            .toDeltakelsesmengde()
            ?.takeIf { it.deltakelsesprosent != null }

    is DeltakerHistorikk.ImportertFraArena ->
        importertFraArena
            .toDeltakelsesmengde()
            ?.takeIf { it.deltakelsesprosent != null }

    else -> null
}
