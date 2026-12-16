package no.nav.amt.deltaker.kafka.payload

import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.Deltakelsesmengde
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.Deltakelsesmengde.Companion.EMPTY_DELTAKELSESPROSENT
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengder
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengderMedFallback

internal object DeltakelsesmengderKafkaMapper {
    fun buildV1(
        deltaker: Deltaker,
        historikk: List<DeltakerHistorikk>,
    ): List<DeltakerV1Dto.DeltakelsesmengdeDto> = getDeltakelsesmengder(deltaker, historikk).toDeltakelsesmengdeV1Dto()

    fun buildEksternV1(
        deltaker: Deltaker,
        historikk: List<DeltakerHistorikk>,
    ): List<DeltakerEksternV1Dto.DeltakelsesmengdeDto> = getDeltakelsesmengder(
        deltaker = deltaker,
        historikk = historikk,
        isForDeltakerExternalTopic = true,
    ).toDeltakelsesmengdeEksternV1Dto()

    private fun getDeltakelsesmengder(
        deltaker: Deltaker,
        historikk: List<DeltakerHistorikk>,
        isForDeltakerExternalTopic: Boolean = false,
    ): List<Deltakelsesmengde> {
        val skalBeregneDeltakelsesmengder = isForDeltakerExternalTopic || deltaker.gjennomforing.tiltakstype.harDeltakelsesmengde

        if (!skalBeregneDeltakelsesmengder) return emptyList()

        val mengder = if (isForDeltakerExternalTopic) {
            historikk.toDeltakelsesmengder(isForDeltakerExternalTopic = true)
        } else {
            historikk.toDeltakelsesmengderMedFallback()
        }

        return deltaker.startdato
            ?.let {
                mengder.periode(
                    fraOgMed = deltaker.startdato,
                    tilOgMed = deltaker.sluttdato,
                )
            }
            ?: mengder
    }

    private fun List<Deltakelsesmengde>.toDeltakelsesmengdeV1Dto(): List<DeltakerV1Dto.DeltakelsesmengdeDto> = this.map {
        DeltakerV1Dto.DeltakelsesmengdeDto(
            // toDeltakelsesmengderMedFallback() setter 100 % for endringer uten prosent
            // og filtrerer bort vedtak/import uten prosent. Derfor er verdien ikke null her.
            deltakelsesprosent = requireNotNull(it.deltakelsesprosent),
            dagerPerUke = it.dagerPerUke,
            gyldigFra = it.gyldigFra,
            opprettet = it.opprettet,
        )
    }

    private fun List<Deltakelsesmengde>.toDeltakelsesmengdeEksternV1Dto(): List<DeltakerEksternV1Dto.DeltakelsesmengdeDto> = this.map {
        DeltakerEksternV1Dto.DeltakelsesmengdeDto(
            deltakelsesprosent = it.deltakelsesprosent?.takeIf { prosent -> prosent > EMPTY_DELTAKELSESPROSENT },
            dagerPerUke = it.dagerPerUke,
            gyldigFraDato = it.gyldigFra,
            opprettetTidspunkt = it.opprettet,
        )
    }
}
