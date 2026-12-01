package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.extensions.tilVedtaksInformasjon
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.repository.OpplaringKategoriseringRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.deltakerliste.SertifiseringValg
import no.nav.amt.lib.models.person.NavAnsatt
import no.nav.amt.lib.models.person.NavEnhet
import java.util.UUID

/**
 * Delt lagringslogikk for oppdatering og påmelding til enkeltplass.
 * Kalleren eier transaksjonen. Metodene starter ikke egne transaksjoner.
 *
 * @param vedtakService tjenesten som oppretter eller oppdaterer vedtak
 */
class EnkeltplassLagringService(
    private val vedtakService: VedtakService,
) {
    /**
     * Oppretter eller oppdaterer et vedtak som ennå ikke er fattet.
     *
     * @param deltaker deltakeren vedtaket gjelder
     * @param endretAv Nav-ansatt som utfører endringen
     * @param endretAvEnhet Nav-enheten som utfører endringen
     * @return en kopi av deltakeren med vedtaksinformasjon fra det lagrede vedtaket
     */
    fun lagreVedtakIkkeFattet(
        deltaker: Deltaker,
        endretAv: NavAnsatt,
        endretAvEnhet: NavEnhet,
    ): Deltaker {
        val vedtak = vedtakService.opprettEllerOppdaterVedtak(
            fattetAvNav = false,
            endretAv = endretAv,
            endretAvEnhet = endretAvEnhet,
            deltaker = deltaker.toDeltakerVedVedtak(),
            fattetDato = null,
        )

        return deltaker.copy(vedtaksinformasjon = vedtak.tilVedtaksInformasjon())
    }

    /**
     * Lagrer eventuell prisinformasjon før kategoriserings- og sertifiseringsvalg.
     *
     * @param gjennomforingId gjennomføringen verdiene skal lagres på
     * @param kodeverkValg valgte kodeverks-ID-er. Null beholder eksisterende valg, et tomt sett fjerner dem.
     * @param sertifiseringValg valgte sertifiseringer. Null beholder eksisterende valg, et tomt sett fjerner dem.
     * @param prisinformasjon ny prisinformasjon, eller null for å beholde eksisterende prisinformasjon
     * @param kategoriseringForTiltak kodeverket som brukes til å validere og tolke kategoriseringsvalgene
     */
    fun lagreKategoriseringOgPrisinfo(
        gjennomforingId: UUID,
        kodeverkValg: Set<UUID>?,
        sertifiseringValg: Set<SertifiseringValg>?,
        prisinformasjon: PrisinformasjonDto?,
        kategoriseringForTiltak: OpplaringKategoriseringResponse,
    ) {
        prisinformasjon?.let {
            PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(
                gjennomforingId = gjennomforingId,
                prisinformasjon = it,
            )
        }

        val opplaringKategoriseringValg = kategoriseringForTiltak.toOpplaringKategoriseringValg(
            kategoriseringValg = kodeverkValg ?: emptySet(),
            sertifiseringValg = sertifiseringValg ?: emptySet(),
        )

        OpplaringKategoriseringRepoAdapter.lagreOpplaringKategoriseringValg(
            gjennomforingId = gjennomforingId,
            valgteVerdier = kodeverkValg?.let { opplaringKategoriseringValg.valgteKategoriseringer },
            valgteSertifiseringer = sertifiseringValg?.let { opplaringKategoriseringValg.valgteSertifiseringer },
        )
    }
}
