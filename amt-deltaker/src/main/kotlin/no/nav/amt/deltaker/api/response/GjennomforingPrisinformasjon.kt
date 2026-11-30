package no.nav.amt.deltaker.api.response

import no.nav.amt.deltaker.model.Gjennomforing
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import java.util.UUID

object GjennomforingPrisinformasjon {
    data class PrisinformasjonData(
        val aktiv: PrisinformasjonDto?,
        val tilGodkjenning: PrisinformasjonDto?,
    )

    fun hent(
        gjennomforing: Gjennomforing,
        includePrisinfo: Boolean,
        deltakerStatus: DeltakerStatus.Type? = null,
    ): PrisinformasjonData? {
        val skalHenteEnkeltplassPrisinfo = includePrisinfo && gjennomforing.erEnkeltplassOpplaring

        if (!skalHenteEnkeltplassPrisinfo) return null

        return finnPrisInfo(gjennomforing.id, deltakerStatus)
    }

    /**
     * Henter prisinfo og velger aktiv pris og pris til godkjenning for deltakelsen.
     *
     * @param gjennomforingId Deltakerliste-ID
     * @param deltakerStatus Deltakerens status
     */
    fun finnPrisInfo(
        gjennomforingId: UUID,
        deltakerStatus: DeltakerStatus.Type? = null,
    ): PrisinformasjonData? {
        val prisinfoMap = PrisinfoRepoAdapter.hentPrisinfoMap(gjennomforingId)

        return velgPrisinfo(prisinfoMap, deltakerStatus)
    }

    /**
     * Velger aktiv pris og pris til godkjenning uten databaseoppslag.
     *
     * Uten GJELDENDE brukes ENDRING som aktiv pris for KLADD, UTKAST_TIL_PAMELDING
     * og SOKT_INN. For andre statuser vises ENDRING som pris til godkjenning.
     *
     * @param prisinfoMap prisinfo fordelt på rolle
     * @param deltakerStatus deltakerens status
     * @return valgt prisinformasjon, eller `null` hvis ingen relevant prisinfo finnes
     */
    internal fun velgPrisinfo(
        prisinfoMap: Map<PrisinfoDbo.Rolle, PrisinformasjonDto>,
        deltakerStatus: DeltakerStatus.Type? = null,
    ): PrisinformasjonData? {
        if (prisinfoMap.isEmpty()) return null

        val gjeldendePrisinfo = prisinfoMap[PrisinfoDbo.Rolle.GJELDENDE]
        val prisinfoTilGodkjenning = prisinfoMap[PrisinfoDbo.Rolle.ENDRING]

        if (gjeldendePrisinfo != null) {
            return PrisinformasjonData(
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
            )
        ) {
            // Hvis statusen er kladd eller utkast, så er prisinformasjon med status ENDRING den aktive endringen på deltakelsen
            PrisinformasjonData(
                aktiv = prisinfoTilGodkjenning,
                tilGodkjenning = null,
            )
        } else {
            // Arenadeltakere kan ha andre statuser enn kladd og utkast og i tillegg mangle prisinformasjon(uten at FORSLAG blir aktiv)
            PrisinformasjonData(
                aktiv = null, // gjeldendePrisinfo
                tilGodkjenning = prisinfoTilGodkjenning,
            )
        }
    }
}
