package no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Tilskudd.Tilskuddstype

/** Prisinnhold i Kafka-kontrakten, adskilt fra den interne DTO-modellen. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes(
    JsonSubTypes.Type(value = Prisinformasjon.Anskaffelse::class, name = "Anskaffelse"),
    JsonSubTypes.Type(value = Prisinformasjon.Tilskudd::class, name = "Tilskudd"),
    JsonSubTypes.Type(value = Prisinformasjon.IngenKostnader::class, name = "IngenKostnader"),
)
sealed interface Prisinformasjon {
    /**
     * Pris for en anskaffelse.
     *
     * @param pris Avtalt pris fra Mulighetsrommet.
     */
    data class Anskaffelse(
        val pris: Int,
    ) : Prisinformasjon

    /**
     * Tilskuddsbeløp fordelt på type; ved Arena-import kan beløpene ennå ikke være fastsatt.
     *
     * @param tilskudd Beløp per tilskuddstype, eventuelt tomt ved tilskudd etter søknad.
     * @param tilleggsopplysninger Utfyllende opplysninger, eller `null` hvis de mangler.
     */
    data class Tilskudd(
        val tilskudd: Map<Tilskuddstype, Int>,
        val tilleggsopplysninger: String?,
    ) : Prisinformasjon

    /**
     * Prisinformasjon for en enkeltplass uten kostnader.
     *
     * @param tilleggsopplysninger Opplysninger om at enkeltplassen ikke har kostnader.
     */
    data class IngenKostnader(
        val tilleggsopplysninger: String,
    ) : Prisinformasjon
}
