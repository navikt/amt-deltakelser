package no.nav.amt.deltaker.bff.veileder.api.response

import com.fasterxml.jackson.annotation.JsonTypeInfo
import no.nav.amt.deltaker.bff.commonresponse.PrisinformasjonResponse
import no.nav.amt.internapi.deltaker.response.DeltakelsesinnholdResponse.InnholdResponse
import no.nav.amt.internapi.deltaker.response.DeltakerEndringAarsakResponse
import no.nav.amt.internapi.deltaker.response.OpplaringKategoriseringValgResponse
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltakerliste.Oppstartstype
import no.nav.amt.lib.models.person.NavAnsatt
import no.nav.amt.lib.models.person.NavEnhet
import java.time.LocalDate
import java.util.UUID

@JsonTypeInfo(use = JsonTypeInfo.Id.SIMPLE_NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
sealed interface DeltakerEndringEndringResponse {
    data class EndreBakgrunnsinformasjon(
        val bakgrunnsinformasjon: String?,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.EndreBakgrunnsinformasjon) : this(
            bakgrunnsinformasjon = model.bakgrunnsinformasjon,
        )
    }

    data class EndreInnhold(
        val ledetekst: String?,
        val innhold: List<InnholdResponse>,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.EndreInnhold) : this(
            ledetekst = model.ledetekst,
            innhold = model.innhold.map(::InnholdResponse),
        )
    }

    data class EndreDeltakelsesmengde(
        val deltakelsesprosent: Float?,
        val dagerPerUke: Float?,
        val gyldigFra: LocalDate?,
        val begrunnelse: String?,
        val pavirkerPris: Boolean,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.EndreDeltakelsesmengde) : this(
            deltakelsesprosent = model.deltakelsesprosent,
            dagerPerUke = model.dagerPerUke,
            gyldigFra = model.gyldigFra,
            begrunnelse = model.begrunnelse,
            pavirkerPris = model.pavirkerPris,
        )
    }

    data class EndreStartdato(
        val startdato: LocalDate?,
        val sluttdato: LocalDate?,
        val begrunnelse: String?,
        val pavirkerPris: Boolean,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.EndreStartdato) : this(
            startdato = model.startdato,
            sluttdato = model.sluttdato,
            begrunnelse = model.begrunnelse,
            pavirkerPris = model.pavirkerPris,
        )
    }

    data class EndreSluttdato(
        val sluttdato: LocalDate,
        val begrunnelse: String?,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.EndreSluttdato) : this(
            sluttdato = model.sluttdato,
            begrunnelse = model.begrunnelse,
        )
    }

    data class ForlengDeltakelse(
        val sluttdato: LocalDate,
        val begrunnelse: String?,
        val pavirkerPris: Boolean,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.ForlengDeltakelse) : this(
            sluttdato = model.sluttdato,
            begrunnelse = model.begrunnelse,
            pavirkerPris = model.pavirkerPris,
        )
    }

    data class IkkeAktuell(
        val aarsak: DeltakerEndringAarsakResponse,
        val begrunnelse: String?,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.IkkeAktuell) : this(
            aarsak = DeltakerEndringAarsakResponse(model.aarsak),
            begrunnelse = model.begrunnelse,
        )
    }

    data class AvsluttDeltakelse(
        val aarsak: DeltakerEndringAarsakResponse?,
        val sluttdato: LocalDate,
        val begrunnelse: String?,
        val harFullfort: Boolean,
        val oppstartstype: Oppstartstype?,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.AvsluttDeltakelse, oppstartstype: Oppstartstype?) : this(
            aarsak = model.aarsak?.let(::DeltakerEndringAarsakResponse),
            sluttdato = model.sluttdato,
            begrunnelse = model.begrunnelse,
            harFullfort = true,
            oppstartstype = oppstartstype,
        )

        constructor(model: DeltakerEndring.Endring.AvbrytDeltakelse, oppstartstype: Oppstartstype?) : this(
            aarsak = DeltakerEndringAarsakResponse(model.aarsak),
            sluttdato = model.sluttdato,
            begrunnelse = model.begrunnelse,
            harFullfort = false,
            oppstartstype = oppstartstype,
        )
    }

    data class EndreAvslutning(
        val aarsak: DeltakerEndringAarsakResponse?,
        val sluttdato: LocalDate?,
        val begrunnelse: String?,
        val harFullfort: Boolean?,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.EndreAvslutning) : this(
            aarsak = model.aarsak?.let(::DeltakerEndringAarsakResponse),
            sluttdato = model.sluttdato,
            begrunnelse = model.begrunnelse,
            harFullfort = model.harFullfort,
        )
    }

    data class EndreSluttarsak(
        val aarsak: DeltakerEndringAarsakResponse,
        val begrunnelse: String?,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.EndreSluttarsak) : this(
            aarsak = DeltakerEndringAarsakResponse(model.aarsak),
            begrunnelse = model.begrunnelse,
        )
    }

    data class ReaktiverDeltakelse(
        val reaktivertDato: LocalDate,
        val begrunnelse: String,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.ReaktiverDeltakelse) : this(
            reaktivertDato = model.reaktivertDato,
            begrunnelse = model.begrunnelse,
        )
    }

    data class FjernOppstartsdato(
        val begrunnelse: String?,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.FjernOppstartsdato) : this(
            begrunnelse = model.begrunnelse,
        )
    }

    data class EndrePrisinfo(
        val prisinfo: PrisinformasjonResponse,
        val begrunnelse: String?, // påkrevd i frontend, men følger samme mønster som øvrige endringer
        val status: DeltakerEndring.Endring.EndrePrisinfo.Status?,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.EndrePrisinfo) : this(
            prisinfo = PrisinformasjonResponse.fromModel(model.prisinfo),
            begrunnelse = model.begrunnelse,
            status = model.status,
        )
    }

    data class GodkjennPrisinfoHovedvedtak(
        val prisinformasjon: PrisinformasjonResponse,
        val vedtak: VedtakResponse,
    ) : DeltakerEndringEndringResponse {
        constructor(
            model: DeltakerEndring.Endring.GodkjennPrisinfoHovedvedtak,
            enheter: Map<UUID, NavEnhet>,
            ansatte: Map<UUID, NavAnsatt>,
        ) : this(
            prisinformasjon = PrisinformasjonResponse.fromModel(model.prisinformasjon),
            vedtak = VedtakResponse.fromModel(model.vedtak, enheter, ansatte),
        )
    }

    data class GodkjennPrisinfoEndringsvedtak(
        val prisinformasjon: PrisinformasjonResponse,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak) : this(
            prisinformasjon = PrisinformasjonResponse.fromModel(model.prisinformasjon),
        )
    }

    data class EndreOpplaringKategorisering(
        val opplaringKategoriseringValg: OpplaringKategoriseringValgResponse,
        val beskrivelse: String,
        val pavirkerPris: Boolean,
    ) : DeltakerEndringEndringResponse {
        constructor(model: DeltakerEndring.Endring.EndreOpplaringKategorisering) : this(
            opplaringKategoriseringValg = OpplaringKategoriseringValgResponse.fromModel(model.opplaringKategoriseringValg),
            beskrivelse = model.beskrivelse,
            pavirkerPris = model.pavirkerPris,
        )
    }

    companion object {
        fun fromModel(
            model: DeltakerEndring.Endring,
            oppstartstype: Oppstartstype?,
            enheter: Map<UUID, NavEnhet>,
            ansatte: Map<UUID, NavAnsatt>,
        ): DeltakerEndringEndringResponse = when (model) {
            is DeltakerEndring.Endring.EndrePrisinfo -> EndrePrisinfo(model)
            is DeltakerEndring.Endring.GodkjennPrisinfoHovedvedtak -> GodkjennPrisinfoHovedvedtak(model, enheter, ansatte)
            is DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak -> GodkjennPrisinfoEndringsvedtak(model)
            is DeltakerEndring.Endring.AvsluttDeltakelse -> AvsluttDeltakelse(model, oppstartstype)
            is DeltakerEndring.Endring.EndreAvslutning -> EndreAvslutning(model)
            is DeltakerEndring.Endring.AvbrytDeltakelse -> AvsluttDeltakelse(model, oppstartstype)
            is DeltakerEndring.Endring.EndreBakgrunnsinformasjon -> EndreBakgrunnsinformasjon(model)
            is DeltakerEndring.Endring.EndreDeltakelsesmengde -> EndreDeltakelsesmengde(model)
            is DeltakerEndring.Endring.EndreInnhold -> EndreInnhold(model)
            is DeltakerEndring.Endring.EndreOpplaringKategorisering -> EndreOpplaringKategorisering(model)
            is DeltakerEndring.Endring.EndreSluttarsak -> EndreSluttarsak(model)
            is DeltakerEndring.Endring.EndreSluttdato -> EndreSluttdato(model)
            is DeltakerEndring.Endring.EndreStartdato -> EndreStartdato(model)
            is DeltakerEndring.Endring.FjernOppstartsdato -> FjernOppstartsdato(model)
            is DeltakerEndring.Endring.ForlengDeltakelse -> ForlengDeltakelse(model)
            is DeltakerEndring.Endring.IkkeAktuell -> IkkeAktuell(model)
            is DeltakerEndring.Endring.ReaktiverDeltakelse -> ReaktiverDeltakelse(model)
        }
    }
}
