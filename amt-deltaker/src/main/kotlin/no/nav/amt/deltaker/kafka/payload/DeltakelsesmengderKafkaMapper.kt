package no.nav.amt.deltaker.kafka.payload

import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.Deltakelsesmengde
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.Deltakelsesmengder
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengderForDeltakerV1OgEksternV1

internal object DeltakelsesmengderKafkaMapper {
    fun buildV1(
        deltaker: Deltaker,
        historikk: List<DeltakerHistorikk>,
    ): List<DeltakerV1Dto.DeltakelsesmengdeDto> = if (deltaker.gjennomforing.tiltakstype.harDeltakelsesmengde) {
        getDeltakelsesmengder(
            deltaker = deltaker,
            historikk = historikk,
        ).toDeltakelsesmengdeV1Dto()
    } else {
        emptyList()
    }

    fun buildEksternV1(
        deltaker: Deltaker,
        historikk: List<DeltakerHistorikk>,
    ): List<DeltakerEksternV1Dto.DeltakelsesmengdeDto> = getDeltakelsesmengder(
        deltaker = deltaker,
        historikk = historikk,
    ).toDeltakelsesmengdeEksternV1Dto()

    private fun getDeltakelsesmengder(
        deltaker: Deltaker,
        historikk: List<DeltakerHistorikk>,
    ): Deltakelsesmengder = historikk
        .toDeltakelsesmengderForDeltakerV1OgEksternV1()
        .avgrensTilDeltakerperiode(deltaker)

    private fun Deltakelsesmengder.avgrensTilDeltakerperiode(deltaker: Deltaker): Deltakelsesmengder = deltaker.startdato
        ?.let {
            periode(
                fraOgMed = it,
                tilOgMed = deltaker.sluttdato,
            )
        }
        ?: this

    private fun List<Deltakelsesmengde>.toDeltakelsesmengdeV1Dto(): List<DeltakerV1Dto.DeltakelsesmengdeDto> = this.map {
        DeltakerV1Dto.DeltakelsesmengdeDto(
            deltakelsesprosent = it.deltakelsesprosent,
            dagerPerUke = it.dagerPerUke,
            gyldigFra = it.gyldigFra,
            opprettet = it.opprettet,
        )
    }

    private fun List<Deltakelsesmengde>.toDeltakelsesmengdeEksternV1Dto(): List<DeltakerEksternV1Dto.DeltakelsesmengdeDto> = this.map {
        DeltakerEksternV1Dto.DeltakelsesmengdeDto(
            deltakelsesprosent = it.deltakelsesprosent,
            dagerPerUke = it.dagerPerUke,
            gyldigFraDato = it.gyldigFra,
            opprettetTidspunkt = it.opprettet,
        )
    }
}
