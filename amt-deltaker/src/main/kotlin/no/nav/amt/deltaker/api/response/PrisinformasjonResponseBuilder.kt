package no.nav.amt.deltaker.api.response

import no.nav.amt.deltaker.model.Gjennomforing
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto

object PrisinformasjonResponseBuilder {
    /**
     * Henter prisinfo og velger aktiv pris og pris til godkjenning for deltakelsen.
     *
     * ENDRING uten GJELDENDE betyr at prisinfo ikke er godkjent ennå.
     *
     * For KLADD, UTKAST_TIL_PAMELDING, SOKT_INN og IKKE_AKTUELL er ENDRING den aktive
     * prisinformasjonen (siden disse vises flatt på deltakelsen og godkjennes i
     * tiltaksadministrasjon sammen med deltakelsen i sin helhet).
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

        return velgPrisinfo(prisinfoMap, deltakerStatus)
    }

    /**
     * Velger aktiv pris og pris til godkjenning uten databaseoppslag.
     *
     * Uten GJELDENDE brukes ENDRING som aktiv pris for KLADD, UTKAST_TIL_PAMELDING,
     * SOKT_INN og IKKE_AKTUELL. For andre statuser vises ENDRING som pris til godkjenning.
     *
     * @param prisinfoMap prisinfo fordelt på rolle
     * @param deltakerStatus deltakerens status
     * @return valgt prisinformasjon, eller `null` hvis ingen relevant prisinfo finnes
     */
    internal fun velgPrisinfo(
        prisinfoMap: Map<PrisinfoDbo.Rolle, PrisinformasjonDto>,
        deltakerStatus: DeltakerStatus.Type? = null,
    ): PrisinformasjonResponse? {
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
