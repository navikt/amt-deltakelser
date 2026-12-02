package no.nav.amt.internapi.deltaker.response

import com.fasterxml.jackson.annotation.JsonTypeInfo
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import java.time.LocalDate

@JsonTypeInfo(use = JsonTypeInfo.Id.SIMPLE_NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
sealed interface ForslagEndringResponse {
    data class ForlengDeltakelse(
        val sluttdato: LocalDate,
    ) : ForslagEndringResponse {
        constructor(model: ForslagFraTiltaksarrangor.ForlengDeltakelse) : this(
            sluttdato = model.sluttdato,
        )
    }

    data class AvsluttDeltakelse(
        val sluttdato: LocalDate?,
        val aarsak: EndringAarsakResponse?,
        val harDeltatt: Boolean?,
        val harFullfort: Boolean?,
    ) : ForslagEndringResponse {
        constructor(model: ForslagFraTiltaksarrangor.AvsluttDeltakelse) : this(
            sluttdato = model.sluttdato,
            aarsak = model.aarsak?.let(EndringAarsakResponse::fromModel),
            harDeltatt = model.harDeltatt,
            harFullfort = model.harFullfort,
        )
    }

    data class EndreAvslutning(
        val aarsak: EndringAarsakResponse?,
        val harDeltatt: Boolean?,
        val harFullfort: Boolean?,
        val sluttdato: LocalDate? = null,
    ) : ForslagEndringResponse {
        constructor(model: ForslagFraTiltaksarrangor.EndreAvslutning) : this(
            aarsak = model.aarsak?.let(EndringAarsakResponse::fromModel),
            harDeltatt = model.harDeltatt,
            harFullfort = model.harFullfort,
            sluttdato = model.sluttdato,
        )
    }

    data class IkkeAktuell(
        val aarsak: EndringAarsakResponse,
    ) : ForslagEndringResponse {
        constructor(model: ForslagFraTiltaksarrangor.IkkeAktuell) : this(
            aarsak = EndringAarsakResponse.fromModel(model.aarsak),
        )
    }

    data class Deltakelsesmengde(
        val deltakelsesprosent: Int,
        val dagerPerUke: Int?,
        val gyldigFra: LocalDate?,
    ) : ForslagEndringResponse {
        constructor(model: ForslagFraTiltaksarrangor.Deltakelsesmengde) : this(
            deltakelsesprosent = model.deltakelsesprosent,
            dagerPerUke = model.dagerPerUke,
            gyldigFra = model.gyldigFra,
        )
    }

    data class Startdato(
        val startdato: LocalDate,
        val sluttdato: LocalDate?,
    ) : ForslagEndringResponse {
        constructor(model: ForslagFraTiltaksarrangor.Startdato) : this(
            startdato = model.startdato,
            sluttdato = model.sluttdato,
        )
    }

    data class Sluttdato(
        val sluttdato: LocalDate,
    ) : ForslagEndringResponse {
        constructor(model: ForslagFraTiltaksarrangor.Sluttdato) : this(
            sluttdato = model.sluttdato,
        )
    }

    data class Sluttarsak(
        val aarsak: EndringAarsakResponse,
    ) : ForslagEndringResponse {
        constructor(model: ForslagFraTiltaksarrangor.Sluttarsak) : this(
            aarsak = EndringAarsakResponse.fromModel(model.aarsak),
        )
    }

    data object FjernOppstartsdato : ForslagEndringResponse

    companion object {
        fun fromModel(model: ForslagFraTiltaksarrangor.Endring): ForslagEndringResponse = when (model) {
            is ForslagFraTiltaksarrangor.ForlengDeltakelse -> ForlengDeltakelse(model)
            is ForslagFraTiltaksarrangor.AvsluttDeltakelse -> AvsluttDeltakelse(model)
            is ForslagFraTiltaksarrangor.EndreAvslutning -> EndreAvslutning(model)
            is ForslagFraTiltaksarrangor.IkkeAktuell -> IkkeAktuell(model)
            is ForslagFraTiltaksarrangor.Deltakelsesmengde -> Deltakelsesmengde(model)
            is ForslagFraTiltaksarrangor.Startdato -> Startdato(model)
            is ForslagFraTiltaksarrangor.Sluttdato -> Sluttdato(model)
            is ForslagFraTiltaksarrangor.Sluttarsak -> Sluttarsak(model)
            ForslagFraTiltaksarrangor.FjernOppstartsdato -> FjernOppstartsdato
        }
    }
}
