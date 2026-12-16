package no.nav.amt.internapi.hendelse

import com.fasterxml.jackson.annotation.JsonTypeInfo
import no.nav.amt.lib.models.arrangor.melding.EndringFraArrangor
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.amt.lib.models.arrangor.melding.Vurderingstype
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltaker.DeltakerEndring.Aarsak
import no.nav.amt.lib.models.deltaker.DeltakerEndring.Endring
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringValg
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.tiltakskoordinator.EndringFraTiltakskoordinator
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.UUID

/**
 * Payload for deltaker-hendelse-v1 topic
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.SIMPLE_NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
sealed interface HendelseType {
    sealed interface HendelseMedForslag : HendelseType {
        val begrunnelseFraNav: String?
        val begrunnelseFraArrangor: String?
        val endringFraForslag: ForslagFraTiltaksarrangor.Endring?
    }

    sealed interface HendelseSystemKanOpprette : HendelseType

    // Hendelser initiert av tiltakskoordinator/tiltaksansvarlig
    data object SettPaaVenteliste : HendelseType

    data object TildelPlass : HendelseType

    data class Avslag(
        val aarsak: EndringFraTiltakskoordinator.Avslag.Aarsak,
        val begrunnelseFraNav: String?,
        val vurderingFraArrangor: Vurdering?,
    ) : HendelseType {
        data class Vurdering(
            val vurderingstype: Vurderingstype,
            val begrunnelse: String?,
        )
    }

    data class OpprettUtkast(
        val utkast: UtkastDto,
    ) : HendelseType

    data class EndreUtkast(
        val utkast: UtkastDto,
    ) : HendelseType

    data class AvbrytUtkast(
        val utkast: UtkastDto,
    ) : HendelseSystemKanOpprette

    /**
     * Opprettes i tilfelle økonomiansvarlig har godkjent en deltakelse i sin helhet(i motsetning til en individuell prisendring)
     * Medfører hovedvedtak
     * ops "Utkast" er i betydningen "gjennomføringutkast"(deltakelsen som godkjennes vil alltid være Søkt inn)
     */
    data class EnkeltplassOkonomiGodkjennUtkast(
        val utkast: UtkastDto,
    ) : HendelseType

    /**
     * Opprettes når en NAV-veileder endrer pris, uavhengig av deltakerens status.
     * @kreverGodkjenning brukes for å bestemme hvilke kanaler som skal varsles. Skal være true når status på deltakelsen er forbi søkt inn
     * Disse endringen må eksplisitt godkjennes av økonomiansvarlig med EnkeltplassGodkjennPrisendring
     */
    data class EnkeltplassEndrePrisinfo(
        val kreverGodkjenning: Boolean,
        val prisinfo: PrisinformasjonDto,
        val begrunnelse: String? = null,
    ) : HendelseType

    /**
     * Opprettes i tilfelle økonomiansvarlig har godkjent en EnkeltplassEndrePrisinfo
     */
    data class EnkeltplassGodkjennPrisendring(
        val prisinfo: PrisinformasjonDto,
        val begrunnelse: String? = null, // må være nullable med default for bakoverkompabilitet
    ) : HendelseType

    data class EnkeltplassTilbakekallPrisendring(
        val prisinformasjonId: UUID,
    ) : HendelseType

    data class EnkeltplassEndreOpplaringKategorisering(
        val opplaringKategoriseringValg: OpplaringKategoriseringValg,
        val innholdFritekst: String? = null,
        val pavirkerPris: Boolean = false,
    ) : HendelseType

    data class InnbyggerGodkjennUtkast(
        val utkast: UtkastDto,
    ) : HendelseType

    data class NavGodkjennUtkast(
        val utkast: UtkastDto,
    ) : HendelseType

    data class EndreBakgrunnsinformasjon(
        val bakgrunnsinformasjon: String?,
    ) : HendelseType

    data class EndreInnhold(
        val innhold: List<InnholdDto>,
    ) : HendelseType

    data class EndreDeltakelsesmengde(
        val deltakelsesprosent: Float?,
        val dagerPerUke: Float?,
        val gyldigFra: LocalDate?,
        val pavirkerPris: Boolean = false,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagFraTiltaksarrangor.Endring?,
    ) : HendelseMedForslag

    data class EndreStartdato(
        val startdato: LocalDate?,
        val sluttdato: LocalDate? = null,
        val pavirkerPris: Boolean = false,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagFraTiltaksarrangor.Endring?,
    ) : HendelseMedForslag

    data class EndreSluttdato(
        val sluttdato: LocalDate,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagFraTiltaksarrangor.Endring?,
    ) : HendelseMedForslag

    data class ForlengDeltakelse(
        val sluttdato: LocalDate,
        val pavirkerPris: Boolean = false,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagFraTiltaksarrangor.Endring?,
    ) : HendelseMedForslag

    data class IkkeAktuell(
        val aarsak: Aarsak,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagFraTiltaksarrangor.Endring?,
    ) : HendelseMedForslag

    data class AvsluttDeltakelse(
        val aarsak: Aarsak?,
        val sluttdato: LocalDate,
        val harFullfort: Boolean?,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagFraTiltaksarrangor.Endring?,
    ) : HendelseMedForslag

    data class EndreAvslutning(
        val aarsak: Aarsak?,
        val harFullfort: Boolean?,
        val sluttdato: LocalDate?,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagFraTiltaksarrangor.Endring?,
    ) : HendelseMedForslag

    data class AvbrytDeltakelse(
        val aarsak: Aarsak?,
        val sluttdato: LocalDate,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagFraTiltaksarrangor.Endring?,
    ) : HendelseMedForslag

    data class EndreSluttarsak(
        val aarsak: Aarsak,
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagFraTiltaksarrangor.Endring?,
    ) : HendelseMedForslag

    data class FjernOppstartsdato(
        override val begrunnelseFraNav: String?,
        override val begrunnelseFraArrangor: String?,
        override val endringFraForslag: ForslagFraTiltaksarrangor.Endring?,
    ) : HendelseMedForslag

    data class DeltakerSistBesokt(
        val sistBesokt: ZonedDateTime,
    ) : HendelseType

    data class ReaktiverDeltakelse(
        val utkast: UtkastDto,
        val begrunnelseFraNav: String,
    ) : HendelseType

    data class LeggTilOppstartsdato(
        val startdato: LocalDate,
        val sluttdato: LocalDate?,
    ) : HendelseType
}

data class UtkastDto(
    val startdato: LocalDate?,
    val sluttdato: LocalDate?,
    val dagerPerUke: Float?,
    val deltakelsesprosent: Float?,
    val bakgrunnsinformasjon: String?,
    val innhold: List<InnholdDto>?,
)

data class InnholdDto(
    val tekst: String,
    val innholdskode: String,
    val beskrivelse: String?,
)

fun DeltakerEndring.toHendelseEndring(
    utkast: UtkastDto? = null,
    deltakerStatus: DeltakerStatus.Type? = null,
) = when (val endring = this.endring) {
    is Endring.EndrePrisinfo -> if (endring.status == Endring.EndrePrisinfo.Status.TILBAKEKALT) {
        HendelseType.EnkeltplassTilbakekallPrisendring(
            prisinformasjonId = requireNotNull(endring.prisinformasjonId) { "Missing prisinformasjonId for tilbakekalt prisinfo" },
        )
    } else {
        HendelseType.EnkeltplassEndrePrisinfo(
            // Når deltakelsen er SØKT INN er prisendringen automatisk iverksatt og krever ikke egen godkjenning.
            // I senere statuser (vedtak fattet) må endringen godkjennes eksplisitt i tiltaksadministrasjon.
            kreverGodkjenning = deltakerStatus != DeltakerStatus.Type.SOKT_INN,
            prisinfo = endring.prisinfo,
            begrunnelse = endring.begrunnelse,
        )
    }

    is Endring.GodkjennPrisinfoHovedvedtak,
    is Endring.GodkjennPrisinfoEndringsvedtak,
    -> error("Godkjent prisinfo skal ikke publiseres som en deltakerendring")

    is Endring.EndreOpplaringKategorisering -> HendelseType.EnkeltplassEndreOpplaringKategorisering(
        opplaringKategoriseringValg = endring.opplaringKategoriseringValg,
        innholdFritekst = endring.beskrivelse,
        pavirkerPris = endring.pavirkerPris,
    )

    is Endring.AvsluttDeltakelse -> HendelseType.AvsluttDeltakelse(
        aarsak = endring.aarsak,
        sluttdato = endring.sluttdato,
        harFullfort = endring.harFullfort,
        begrunnelseFraNav = endring.begrunnelse,
        begrunnelseFraArrangor = forslag?.begrunnelse,
        endringFraForslag = forslag?.endring,
    )

    is Endring.EndreAvslutning -> HendelseType.EndreAvslutning(
        aarsak = endring.aarsak,
        harFullfort = endring.harFullfort,
        sluttdato = endring.sluttdato,
        begrunnelseFraNav = endring.begrunnelse,
        begrunnelseFraArrangor = forslag?.begrunnelse,
        endringFraForslag = forslag?.endring,
    )

    is Endring.AvbrytDeltakelse -> HendelseType.AvbrytDeltakelse(
        aarsak = endring.aarsak,
        sluttdato = endring.sluttdato,
        begrunnelseFraNav = endring.begrunnelse,
        begrunnelseFraArrangor = forslag?.begrunnelse,
        endringFraForslag = forslag?.endring,
    )

    is Endring.EndreBakgrunnsinformasjon -> HendelseType.EndreBakgrunnsinformasjon(
        endring.bakgrunnsinformasjon,
    )

    is Endring.EndreDeltakelsesmengde -> HendelseType.EndreDeltakelsesmengde(
        endring.deltakelsesprosent,
        endring.dagerPerUke,
        endring.gyldigFra,
        pavirkerPris = endring.pavirkerPris,
        begrunnelseFraNav = endring.begrunnelse,
        begrunnelseFraArrangor = forslag?.begrunnelse,
        endringFraForslag = forslag?.endring,
    )

    is Endring.EndreInnhold -> HendelseType.EndreInnhold(
        endring.innhold.map { InnholdDto(it.tekst, it.innholdskode, it.beskrivelse) },
    )

    is Endring.EndreSluttarsak -> HendelseType.EndreSluttarsak(
        endring.aarsak,
        begrunnelseFraNav = endring.begrunnelse,
        begrunnelseFraArrangor = forslag?.begrunnelse,
        endringFraForslag = forslag?.endring,
    )

    is Endring.EndreSluttdato -> HendelseType.EndreSluttdato(
        endring.sluttdato,
        begrunnelseFraNav = endring.begrunnelse,
        begrunnelseFraArrangor = forslag?.begrunnelse,
        endringFraForslag = forslag?.endring,
    )

    is Endring.EndreStartdato -> HendelseType.EndreStartdato(
        endring.startdato,
        endring.sluttdato,
        pavirkerPris = endring.pavirkerPris,
        begrunnelseFraNav = endring.begrunnelse,
        begrunnelseFraArrangor = forslag?.begrunnelse,
        endringFraForslag = forslag?.endring,
    )

    is Endring.ForlengDeltakelse -> HendelseType.ForlengDeltakelse(
        sluttdato = endring.sluttdato,
        pavirkerPris = endring.pavirkerPris,
        begrunnelseFraNav = endring.begrunnelse,
        begrunnelseFraArrangor = forslag?.begrunnelse,
        endringFraForslag = forslag?.endring,
    )

    is Endring.IkkeAktuell -> HendelseType.IkkeAktuell(
        aarsak = endring.aarsak,
        begrunnelseFraNav = endring.begrunnelse,
        begrunnelseFraArrangor = forslag?.begrunnelse,
        endringFraForslag = forslag?.endring,
    )

    is Endring.FjernOppstartsdato -> HendelseType.FjernOppstartsdato(
        begrunnelseFraNav = endring.begrunnelse,
        begrunnelseFraArrangor = forslag?.begrunnelse,
        endringFraForslag = forslag?.endring,
    )

    is Endring.ReaktiverDeltakelse -> utkast?.let {
        HendelseType.ReaktiverDeltakelse(
            utkast,
            endring.begrunnelse,
        )
    } ?: throw IllegalStateException("Mangler utkast for reaktivert deltakelse")
}

fun EndringFraArrangor.toHendelseEndring() = when (val endring = this.endring) {
    is EndringFraArrangor.LeggTilOppstartsdato -> HendelseType.LeggTilOppstartsdato(
        startdato = endring.startdato,
        sluttdato = endring.sluttdato,
    )
}
