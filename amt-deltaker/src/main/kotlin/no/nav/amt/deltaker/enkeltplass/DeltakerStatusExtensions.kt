package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import java.time.LocalDate

/**
 * Utleder status fra dagens dato: FULLFORT etter sluttdato, VENTER_PA_OPPSTART før startdato,
 * ellers DELTAR. Start- og sluttdato er inkludert i deltakelsesperioden.
 *
 * @receiver Enkeltplassdeltakeren med startdato og sluttdato.
 * @return Deltakerstatusen som gjelder på dagens dato etter økonomigodkjenning.
 * @throws IllegalArgumentException hvis gjeldende status ikke er `SOKT_INN`.
 * @throws IllegalStateException hvis startdato eller sluttdato mangler.
 */
internal fun Deltaker.statusEtterGodkjentEnkeltplassOkonomi(): DeltakerStatus.Type {
    require(this.status.type == DeltakerStatus.Type.SOKT_INN) {
        "Denne metoden krever at eksisterende status er SOKT_INN. Status er ${this.status.type.name}, deltaker ${this.id}"
    }

    val idag = LocalDate.now()
    val startdato = this.startdato ?: error("Startdato mangler for deltaker $id")
    val sluttdato = this.sluttdato ?: error("Sluttdato mangler for deltaker $id")

    return when {
        sluttdato.isBefore(idag) -> DeltakerStatus.Type.FULLFORT
        startdato.isAfter(idag) -> DeltakerStatus.Type.VENTER_PA_OPPSTART
        else -> DeltakerStatus.Type.DELTAR
    }
}
