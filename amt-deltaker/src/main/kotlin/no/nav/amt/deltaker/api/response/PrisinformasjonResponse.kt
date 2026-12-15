package no.nav.amt.deltaker.api.response

import no.nav.amt.lib.models.deltaker.PrisinformasjonDto

/**
 * Prisinformasjon som skal vises flatt og til godkjenning på deltakelsen
 * aktiv er den prisen som skal vises flatt på deltakelsen
 * tilGodkjenning er den prisen som skal vises som et Forslag
 */
data class PrisinformasjonResponse(
    val aktiv: PrisinformasjonDto?,
    val tilGodkjenning: PrisinformasjonDto?,
)
