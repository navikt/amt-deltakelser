package no.nav.amt.deltaker.kafka.payload

import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold

/**
 * Mapper valgt deltakelsesinnhold til intern og ekstern V1 uten databaseoppslag.
 */
internal object DeltakelsesinnholdKafkaMapper {
    /**
     * Beholder innholdselementenes standardtekst, også for fritekstinnhold.
     *
     * @param deltakelsesinnhold innholdet som skal mappes
     * @return intern V1-mapping med bare valgte elementer i opprinnelig rekkefølge
     */
    fun buildV1(deltakelsesinnhold: Deltakelsesinnhold) = DeltakerV1Dto.DeltakelsesinnholdDto(
        ledetekst = deltakelsesinnhold.ledetekst,
        innhold = deltakelsesinnhold.innhold.filter { it.valgt }.map {
            DeltakerV1Dto.InnholdDto(
                tekst = it.tekst,
                innholdskode = it.innholdskode,
            )
        },
    )

    /**
     * Bruker beskrivelsen som tekst for valgte fritekstelementer.
     *
     * @param deltakelsesinnhold innholdet som skal mappes
     * @return ekstern V1-mapping med bare valgte elementer i opprinnelig rekkefølge
     * @throws NullPointerException hvis et valgt fritekstelement mangler beskrivelse
     */
    fun buildEksternV1(deltakelsesinnhold: Deltakelsesinnhold) = DeltakerEksternV1Dto.DeltakelsesinnholdDto(
        ledetekst = deltakelsesinnhold.ledetekst,
        valgtInnhold = deltakelsesinnhold.innhold.filter { it.valgt }.map {
            DeltakerEksternV1Dto.InnholdDto(
                tekst = if (it.erFritekstInnholdsElement) it.beskrivelse!! else it.tekst,
                innholdskode = it.innholdskode,
            )
        },
    )
}
