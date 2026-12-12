package no.nav.amt.lib.models.deltaker

import com.fasterxml.jackson.annotation.JsonTypeInfo
import java.time.LocalDateTime
import java.util.UUID

/*
    Lagres som Json i amt-tiltaksarrangor-bff
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.SIMPLE_NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
sealed interface DeltakerHistorikk {
    val sistEndret: LocalDateTime
    val sorteringsDato: LocalDateTime
        get() = sistEndret

    fun navAnsatte(): List<UUID> = emptyList()

    fun navEnheter(): List<UUID> = emptyList()

    data class VurderingFraArrangor(
        val data: VurderingFraArrangorData,
    ) : DeltakerHistorikk {
        override val sistEndret = data.opprettet
    }

    data class ImportertFraArena(
        val importertFraArena: no.nav.amt.lib.models.deltaker.ImportertFraArena,
    ) : DeltakerHistorikk {
        override val sistEndret = importertFraArena.importertDato
        override val sorteringsDato: LocalDateTime = importertFraArena.deltakerVedImport.innsoktDato.atStartOfDay()
    }

    data class Endring(
        val endring: DeltakerEndring,
    ) : DeltakerHistorikk {
        override val sistEndret = endring.endret

        override fun navAnsatte(): List<UUID> {
            val vedtaksoppretter = when (val godkjenning = endring.endring) {
                is DeltakerEndring.Endring.GodkjennPrisinfoHovedvedtak -> godkjenning.vedtak.opprettetAv
                else -> null
            }

            return listOfNotNull(
                endring.endretAv,
                vedtaksoppretter,
            )
        }

        override fun navEnheter(): List<UUID> {
            val vedtaksoppretterEnhet = when (val godkjenning = endring.endring) {
                is DeltakerEndring.Endring.GodkjennPrisinfoHovedvedtak -> godkjenning.vedtak.opprettetAvEnhet
                else -> null
            }

            return listOfNotNull(
                endring.endretAvEnhet,
                vedtaksoppretterEnhet,
            )
        }
    }

    data class Vedtak(
        val vedtak: no.nav.amt.lib.models.deltaker.Vedtak,
    ) : DeltakerHistorikk {
        override val sistEndret = vedtak.sistEndret

        override fun navAnsatte() = listOf(vedtak.sistEndretAv, vedtak.opprettetAv)

        override fun navEnheter() = listOf(vedtak.sistEndretAvEnhet, vedtak.opprettetAvEnhet)
    }

    data class InnsokPaaFellesOppstart(
        val data: Innsok,
    ) : DeltakerHistorikk {
        override val sistEndret = data.innsokt

        override fun navAnsatte() = listOf(data.innsoktAv)

        override fun navEnheter() = listOf(data.innsoktAvEnhet)
    }

    data class Forslag(
        val forslag: no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor,
    ) : DeltakerHistorikk {
        override val sistEndret = forslag.sistEndret

        override fun navAnsatte() = listOfNotNull(forslag.getNavAnsatt()?.id)

        override fun navEnheter() = listOfNotNull(forslag.getNavAnsatt()?.enhetId)
    }

    data class EndringFraArrangor(
        val endringFraArrangor: no.nav.amt.lib.models.arrangor.melding.EndringFraArrangor,
    ) : DeltakerHistorikk {
        override val sistEndret = endringFraArrangor.opprettet
    }

    data class EndringFraTiltakskoordinator(
        val endringFraTiltakskoordinator: no.nav.amt.lib.models.tiltakskoordinator.EndringFraTiltakskoordinator,
    ) : DeltakerHistorikk {
        override val sistEndret = endringFraTiltakskoordinator.endret

        override fun navAnsatte() = listOf(endringFraTiltakskoordinator.endretAv)

        override fun navEnheter() = listOf(endringFraTiltakskoordinator.endretAvEnhet)
    }
}
