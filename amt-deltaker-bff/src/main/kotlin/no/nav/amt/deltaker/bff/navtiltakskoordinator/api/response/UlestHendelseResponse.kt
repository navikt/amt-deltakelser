package no.nav.amt.deltaker.bff.navtiltakskoordinator.api.response

import com.fasterxml.jackson.annotation.JsonTypeInfo
import no.nav.amt.deltaker.bff.navtiltakskoordinator.ulestdeltakerhendelse.model.AnsvarligNavnOgEnhet
import no.nav.amt.deltaker.bff.navtiltakskoordinator.ulestdeltakerhendelse.model.UlestHendelse
import no.nav.amt.deltaker.bff.navtiltakskoordinator.ulestdeltakerhendelse.model.UlestHendelseType
import no.nav.amt.internapi.deltaker.response.DeltakerEndringAarsakResponse
import no.nav.amt.internapi.deltaker.response.EndringAarsakResponse
import no.nav.amt.internapi.deltaker.response.ForslagEndringResponse
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

data class UlestHendelseResponse(
    val id: UUID,
    val opprettet: LocalDateTime,
    val deltakerId: UUID,
    val ansvarlig: AnsvarligNavnOgEnhetResponse?,
    val hendelse: UlestHendelseTypeResponse,
) {
    constructor(model: UlestHendelse) : this(
        id = model.id,
        opprettet = model.opprettet,
        deltakerId = model.deltakerId,
        ansvarlig = model.ansvarlig?.let(::AnsvarligNavnOgEnhetResponse),
        hendelse = UlestHendelseTypeResponse.fromModel(model.hendelse),
    )

    /**
     * Lager en renset kopi uten å endre originalen. Kalleren avgjør om persontilgangen krever rensing.
     * Beholder ID, type og strukturerte data, slik at hendelsen fortsatt kan vises og markeres som lest.
     */
    fun utenFritekst() = copy(hendelse = hendelse.utenFritekst())

    data class AnsvarligNavnOgEnhetResponse(
        val endretAvNavn: String,
        val endretAvEnhet: String? = null,
    ) {
        constructor(model: AnsvarligNavnOgEnhet) : this(
            endretAvNavn = model.endretAvNavn,
            endretAvEnhet = model.endretAvEnhet,
        )
    }
}

private fun UlestHendelseTypeResponse.utenFritekst(): UlestHendelseTypeResponse = when (this) {
    UlestHendelseTypeResponse.InnbyggerGodkjennUtkast,
    UlestHendelseTypeResponse.NavGodkjennUtkast,
    is UlestHendelseTypeResponse.LeggTilOppstartsdato,
    -> this
    is UlestHendelseTypeResponse.FjernOppstartsdato -> copy(
        begrunnelseFraNav = null,
        begrunnelseFraArrangor = null,
        endringFraForslag = endringFraForslag?.utenFritekst(),
    )
    is UlestHendelseTypeResponse.EndreStartdato -> copy(
        begrunnelseFraNav = null,
        begrunnelseFraArrangor = null,
        endringFraForslag = endringFraForslag?.utenFritekst(),
    )
    is UlestHendelseTypeResponse.IkkeAktuell -> copy(
        aarsak = aarsak.copy(beskrivelse = null),
        begrunnelseFraNav = null,
        begrunnelseFraArrangor = null,
        endringFraForslag = endringFraForslag?.utenFritekst(),
    )
    is UlestHendelseTypeResponse.AvsluttDeltakelse -> copy(
        aarsak = aarsak?.copy(beskrivelse = null),
        begrunnelseFraNav = null,
        begrunnelseFraArrangor = null,
        endringFraForslag = endringFraForslag?.utenFritekst(),
    )
    is UlestHendelseTypeResponse.AvbrytDeltakelse -> copy(
        aarsak = aarsak?.copy(beskrivelse = null),
        begrunnelseFraNav = null,
        begrunnelseFraArrangor = null,
        endringFraForslag = endringFraForslag?.utenFritekst(),
    )
    // Frontend krever en streng også når reaktiveringsbegrunnelsen er skjult.
    is UlestHendelseTypeResponse.ReaktiverDeltakelse -> copy(begrunnelseFraNav = "")
}

private fun ForslagEndringResponse.utenFritekst(): ForslagEndringResponse = when (this) {
    is ForslagEndringResponse.AvsluttDeltakelse -> copy(aarsak = aarsak?.utenFritekst())
    is ForslagEndringResponse.EndreAvslutning -> copy(aarsak = aarsak?.utenFritekst())
    is ForslagEndringResponse.IkkeAktuell -> copy(aarsak = aarsak.utenFritekst())
    is ForslagEndringResponse.Sluttarsak -> copy(aarsak = aarsak.utenFritekst())
    is ForslagEndringResponse.ForlengDeltakelse,
    is ForslagEndringResponse.Deltakelsesmengde,
    is ForslagEndringResponse.Startdato,
    is ForslagEndringResponse.Sluttdato,
    ForslagEndringResponse.FjernOppstartsdato,
    -> this
}

private fun EndringAarsakResponse.utenFritekst(): EndringAarsakResponse = when (this) {
    // Også nestede «Annet»-årsaker har en påkrevd streng i frontendkontrakten.
    is EndringAarsakResponse.Annet -> copy(beskrivelse = "")
    EndringAarsakResponse.Syk,
    EndringAarsakResponse.FattJobb,
    EndringAarsakResponse.TrengerAnnenStotte,
    EndringAarsakResponse.Utdanning,
    EndringAarsakResponse.IkkeMott,
    -> this
}

@JsonTypeInfo(use = JsonTypeInfo.Id.SIMPLE_NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
sealed interface UlestHendelseTypeResponse {
    sealed interface HendelseMedForslagResponse : UlestHendelseTypeResponse {
        val begrunnelseFraNav: String?
        val begrunnelseFraArrangor: String?
        val endringFraForslag: ForslagEndringResponse?
    }

    data object InnbyggerGodkjennUtkast : UlestHendelseTypeResponse

    data object NavGodkjennUtkast : UlestHendelseTypeResponse

    data class LeggTilOppstartsdato(
        val startdato: LocalDate,
        val sluttdato: LocalDate?,
    ) : UlestHendelseTypeResponse {
        constructor(model: UlestHendelseType.LeggTilOppstartsdato) : this(
            startdato = model.startdato,
            sluttdato = model.sluttdato,
        )
    }

    data class FjernOppstartsdato(
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagEndringResponse?,
    ) : HendelseMedForslagResponse {
        constructor(model: UlestHendelseType.FjernOppstartsdato) : this(
            begrunnelseFraNav = model.begrunnelseFraNav,
            begrunnelseFraArrangor = model.begrunnelseFraArrangor,
            endringFraForslag = model.endringFraForslag?.let(ForslagEndringResponse::fromModel),
        )
    }

    data class EndreStartdato(
        val startdato: LocalDate?,
        val sluttdato: LocalDate? = null,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagEndringResponse?,
    ) : HendelseMedForslagResponse {
        constructor(model: UlestHendelseType.EndreStartdato) : this(
            startdato = model.startdato,
            sluttdato = model.sluttdato,
            begrunnelseFraNav = model.begrunnelseFraNav,
            begrunnelseFraArrangor = model.begrunnelseFraArrangor,
            endringFraForslag = model.endringFraForslag?.let(ForslagEndringResponse::fromModel),
        )
    }

    data class IkkeAktuell(
        val aarsak: DeltakerEndringAarsakResponse,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagEndringResponse?,
    ) : HendelseMedForslagResponse {
        constructor(model: UlestHendelseType.IkkeAktuell) : this(
            aarsak = DeltakerEndringAarsakResponse(model.aarsak),
            begrunnelseFraNav = model.begrunnelseFraNav,
            begrunnelseFraArrangor = model.begrunnelseFraArrangor,
            endringFraForslag = model.endringFraForslag?.let(ForslagEndringResponse::fromModel),
        )
    }

    data class AvsluttDeltakelse(
        val aarsak: DeltakerEndringAarsakResponse?,
        val sluttdato: LocalDate,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagEndringResponse?,
    ) : HendelseMedForslagResponse {
        constructor(model: UlestHendelseType.AvsluttDeltakelse) : this(
            aarsak = model.aarsak?.let(::DeltakerEndringAarsakResponse),
            sluttdato = model.sluttdato,
            begrunnelseFraNav = model.begrunnelseFraNav,
            begrunnelseFraArrangor = model.begrunnelseFraArrangor,
            endringFraForslag = model.endringFraForslag?.let(ForslagEndringResponse::fromModel),
        )
    }

    data class AvbrytDeltakelse(
        val aarsak: DeltakerEndringAarsakResponse?,
        val sluttdato: LocalDate,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagEndringResponse?,
    ) : HendelseMedForslagResponse {
        constructor(model: UlestHendelseType.AvbrytDeltakelse) : this(
            aarsak = model.aarsak?.let(::DeltakerEndringAarsakResponse),
            sluttdato = model.sluttdato,
            begrunnelseFraNav = model.begrunnelseFraNav,
            begrunnelseFraArrangor = model.begrunnelseFraArrangor,
            endringFraForslag = model.endringFraForslag?.let(ForslagEndringResponse::fromModel),
        )
    }

    data class ReaktiverDeltakelse(
        val begrunnelseFraNav: String,
    ) : UlestHendelseTypeResponse {
        constructor(model: UlestHendelseType.ReaktiverDeltakelse) : this(
            begrunnelseFraNav = model.begrunnelseFraNav,
        )
    }

    companion object {
        fun fromModel(model: UlestHendelseType): UlestHendelseTypeResponse = when (model) {
            UlestHendelseType.InnbyggerGodkjennUtkast -> InnbyggerGodkjennUtkast
            UlestHendelseType.NavGodkjennUtkast -> NavGodkjennUtkast
            is UlestHendelseType.LeggTilOppstartsdato -> LeggTilOppstartsdato(model)
            is UlestHendelseType.FjernOppstartsdato -> FjernOppstartsdato(model)
            is UlestHendelseType.EndreStartdato -> EndreStartdato(model)
            is UlestHendelseType.IkkeAktuell -> IkkeAktuell(model)
            is UlestHendelseType.AvsluttDeltakelse -> AvsluttDeltakelse(model)
            is UlestHendelseType.AvbrytDeltakelse -> AvbrytDeltakelse(model)
            is UlestHendelseType.ReaktiverDeltakelse -> ReaktiverDeltakelse(model)
        }
    }
}
