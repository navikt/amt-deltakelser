package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltaker.Innhold
import java.time.LocalDate
import java.util.UUID

data class EnkeltplassDeltakerUpdateDbo(
    val id: UUID,
    val startdato: LocalDate?,
    val sluttdato: LocalDate?,
    val deltakelsesinnhold: Deltakelsesinnhold?,
    val dagerPerUke: Float?,
)

/**
 * Bygger deltakeroppdateringen som brukes ved oppdatering og påmelding til enkeltplass.
 *
 * @param deltaker deltakeren som skal oppdateres, og som tiltakets ledetekst hentes fra
 * @param startdato startdato som skal lagres, eller null
 * @param sluttdato sluttdato som skal lagres, eller null
 * @param beskrivelse fritekstinnhold, eller null for tomt deltakelsesinnhold
 * @param dagerPerUke antall dager per uke, eller null
 * @return oppdateringsdata med deltakelsesinnhold og antall dager konvertert til Float
 */
internal fun lagDeltakerUpdateDbo(
    deltaker: Deltaker,
    startdato: LocalDate?,
    sluttdato: LocalDate?,
    beskrivelse: String?,
    dagerPerUke: Int?,
) = EnkeltplassDeltakerUpdateDbo(
    id = deltaker.id,
    startdato = startdato,
    sluttdato = sluttdato,
    dagerPerUke = dagerPerUke?.toFloat(),
    deltakelsesinnhold = Deltakelsesinnhold(
        ledetekst = deltaker.gjennomforing.tiltakstype.innhold
            ?.ledetekst,
        innhold = beskrivelse?.let { listOf(Innhold.createFritekstInnhold(it)) } ?: emptyList(),
    ),
)
