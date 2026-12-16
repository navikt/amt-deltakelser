package no.nav.amt.lib.models.deltaker

import com.fasterxml.jackson.annotation.JsonTypeInfo
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

/*
    Dette objektet representerer en endring på deltaker eller en godkjent prisopplysning for enkeltplass.
    Det brukes til å populere deltakerhistorikk sammen med EndringFraArrangor, og
    som intern domenemodell i amt-deltaker-bff (blant annet).

    https://www.figma.com/board/AIPGnJY7UEFfADbShTPBWh/Domenemodell-Endringer?node-id=0-1&p=f&t=QDpzR8FzLQuPDWiY-0
    OBS! Endring lagres i amt-deltaker deltaker_endring.endring som json så nye felter her må være optional
 */
data class DeltakerEndring(
    val id: UUID,
    val deltakerId: UUID,
    val endring: Endring,
    val endretAv: UUID,
    val endretAvEnhet: UUID,
    val endret: LocalDateTime,
    val forslag: ForslagFraTiltaksarrangor?,
) {
    data class Aarsak(
        val type: Type,
        val beskrivelse: String? = null,
    ) {
        init {
            if (beskrivelse != null && type != Type.ANNET) {
                error("Aarsak $type skal ikke ha beskrivelse")
            }
        }

        enum class Type {
            SYK,
            FATT_JOBB,
            TRENGER_ANNEN_STOTTE,
            UTDANNING,
            IKKE_MOTT,
            ANNET,
        }
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.SIMPLE_NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
    sealed interface Endring {
        data class EndreBakgrunnsinformasjon(
            val bakgrunnsinformasjon: String?,
        ) : Endring

        // Dette er ikke en faktisk Endring etter samme definisjon som de andre
        // endringene i denne klassen. Det kan være enten en endring som er godkjent, tilbakekalt eller ventende
        data class EndrePrisinfo(
            val prisinfo: PrisinformasjonDto,
            val begrunnelse: String?, // påkrevd i frontend, men følger samme mønster som øvrige endringer
            val prisinformasjonId: UUID? = null,
            val status: Status? = null,
        ) : Endring {
            enum class Status {
                /**
                 * Før vedtak er fattet kan veileder endre prisinfo direkte på påmeldingen
                 */
                ENDRET_DIREKTE,

                /**
                 * Hvis vedtak er fattet må prisinfo-endring godkjennes av eksternt system
                 */
                SENDT_TIL_GODKJENNING,

                /**
                 * Veileder kan tilbakekalle en endring
                 */
                TILBAKEKALT,
            }
        }

        /** Prisgodkjenning som fører til at hovedvedtak fattes. */
        data class GodkjennPrisinfoHovedvedtak(
            val prisinformasjonId: UUID,
            val prisinformasjon: PrisinformasjonDto,
            val vedtak: Vedtak,
        ) : Endring

        /** Prisgodkjenning som håndteres som endringsvedtak, også ved Arena-import. */
        data class GodkjennPrisinfoEndringsvedtak(
            val prisinformasjonId: UUID,
            val prisinformasjon: PrisinformasjonDto,
        ) : Endring

        data class EndreOpplaringKategorisering(
            val opplaringKategoriseringValg: OpplaringKategoriseringValg,
            val beskrivelse: String,
            val pavirkerPris: Boolean = false,
        ) : Endring

        data class EndreInnhold(
            val ledetekst: String?,
            val innhold: List<Innhold>,
        ) : Endring

        data class EndreDeltakelsesmengde(
            val deltakelsesprosent: Float?,
            val dagerPerUke: Float?,
            val gyldigFra: LocalDate?,
            val begrunnelse: String?,
            val pavirkerPris: Boolean = false,
        ) : Endring

        data class EndreStartdato(
            val startdato: LocalDate?,
            val sluttdato: LocalDate?,
            val begrunnelse: String?,
            val pavirkerPris: Boolean = false,
        ) : Endring

        data class EndreSluttdato(
            val sluttdato: LocalDate,
            val begrunnelse: String?,
        ) : Endring

        data class ForlengDeltakelse(
            val sluttdato: LocalDate,
            val begrunnelse: String?,
            val pavirkerPris: Boolean = false,
        ) : Endring

        data class IkkeAktuell(
            val aarsak: Aarsak,
            val begrunnelse: String?,
        ) : Endring

        data class AvsluttDeltakelse(
            val aarsak: Aarsak?,
            val sluttdato: LocalDate,
            val begrunnelse: String?,
            val harFullfort: Boolean?,
        ) : Endring

        data class EndreAvslutning(
            val aarsak: Aarsak?,
            val harFullfort: Boolean?,
            val sluttdato: LocalDate? = null,
            val begrunnelse: String?,
        ) : Endring

        data class AvbrytDeltakelse(
            val aarsak: Aarsak,
            val sluttdato: LocalDate,
            val begrunnelse: String?,
        ) : Endring

        data class EndreSluttarsak(
            val aarsak: Aarsak,
            val begrunnelse: String?,
        ) : Endring

        data class ReaktiverDeltakelse(
            val reaktivertDato: LocalDate,
            val begrunnelse: String,
        ) : Endring

        data class FjernOppstartsdato(
            val begrunnelse: String?,
        ) : Endring
    }
}
