package no.nav.amt.deltaker.api.response

import no.nav.amt.deltaker.model.Gjennomforing
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.lib.models.deltaker.DeltakerStatus

object PrisinformasjonResponseBuilder {
    /**
     * Henter gjeldende prisinfo for deltakelse.
     *
     * ENDRING uten GJELDENDE betyr at prisinfo ikke er godkjent ennå.
     *
     * For KLADD, UTKAST_TIL_PAMELDING og SOKT_INN er ENDRING den aktive prisinformasjonen forslaget
     * (siden disse vises flatt på deltakelsen og godkjennes i tiltaksadministrasjon sammen med deltakelsen i sin helhet).
     * For andre deltakelsesstatuser skal endringen være GJELDENDE.
     *
     * @param gjennomforing Deltakerliste-ID
     * @param deltakerStatus Deltakerens status
     */
    fun buildPrisinformasjonResponse(
        gjennomforing: Gjennomforing,
        deltakerStatus: DeltakerStatus.Type? = null,
        includePrisinfo: Boolean = true,
    ): PrisinformasjonResponse? {
        val skalHenteEnkeltplassPrisinfo = includePrisinfo && gjennomforing.erEnkeltplassOpplaring

        if (!skalHenteEnkeltplassPrisinfo) return null
        val prisinfoMap = PrisinfoRepoAdapter.hentPrisinfoMap(gjennomforing.id)

        if (prisinfoMap.isEmpty()) return null

        val gjeldendePrisinfo = prisinfoMap[PrisinfoDbo.Rolle.GJELDENDE]
        val prisinfoTilGodkjenning = prisinfoMap[PrisinfoDbo.Rolle.ENDRING]

        if (gjeldendePrisinfo != null) {
            return PrisinformasjonResponse(
                aktiv = gjeldendePrisinfo,
                tilGodkjenning = prisinfoTilGodkjenning,
            )
        }

        if (prisinfoTilGodkjenning == null) {
            return null
        }

        return if (deltakerStatus in setOf(
                DeltakerStatus.Type.KLADD,
                DeltakerStatus.Type.UTKAST_TIL_PAMELDING,
                DeltakerStatus.Type.SOKT_INN,
                DeltakerStatus.Type.IKKE_AKTUELL,
            )
        ) {
            // Hvis deltakelsen har en av disse statusene så ønsker vi å vise det som en
            // godkjent endring når man er inne på deltakelsen, selv om endringen egentlig ikke er godkjent
            PrisinformasjonResponse(
                aktiv = prisinfoTilGodkjenning,
                tilGodkjenning = null,
            )
        } else {
            // Arenadeltakere kan ha andre statuser enn kladd og utkast og i tillegg mangle prisinformasjon(uten at FORSLAG blir aktiv)
            PrisinformasjonResponse(
                aktiv = null, // gjeldendePrisinfo
                tilGodkjenning = prisinfoTilGodkjenning,
            )
        }
    }
}
