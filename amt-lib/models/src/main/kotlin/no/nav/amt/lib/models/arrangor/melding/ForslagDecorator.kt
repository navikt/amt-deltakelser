package no.nav.amt.lib.models.arrangor.melding

import com.fasterxml.jackson.annotation.JsonTypeInfo

/**
 * Wrapper/decorator rundt [ForslagFraTiltaksarrangor] som kan legge til ekstra informasjon basert på status.
 *
 * Brukes for å berike [ForslagFraTiltaksarrangor] med informasjon som ikke finnes i domenemodellen,
 * for eksempel visningsnavn for NAV-ansatt når status er Avvist.
 *
 * @property forslag Den originale [ForslagFraTiltaksarrangor]-objektet som dekoratoren pakker rundt.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.SIMPLE_NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
sealed interface ForslagDecorator {
    val forslag: ForslagFraTiltaksarrangor

    data class DefaultDecorator(
        override val forslag: ForslagFraTiltaksarrangor,
    ) : ForslagDecorator

    data class AvvistStatusDecorator(
        override val forslag: ForslagFraTiltaksarrangor,
        val avvistAvEnhetNavn: String,
        val avvistAvAnsattNavn: String,
    ) : ForslagDecorator
}
