package no.nav.amt.deltaker.service

import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.OkonomiGodkjentForHistorikk
import no.nav.amt.lib.models.deltaker.Vedtak

/**
 * Bygger økonomihistorikk fra godkjente prisinfoer og et lagret vedtak, uten databaseoppslag.
 */
internal object EnkeltplassOkonomiHistorikkBygger {
    /**
     * Markerer den siste prisinfoen fra før eller samtidig med vedtaket som førstegangsgodkjenning.
     * Eldre prisinfoer fra før vedtaket utelates. Uten fattet-tidspunkt beholdes alle uten markering.
     *
     * @param godkjentePrisinfoer godkjente prisinfoer sortert eldste først, med eksisterende rekkefølge ved likt tidspunkt
     * @param vedtak det lagrede vedtaket som knyttes til førstegangsgodkjenningen
     * @return økonomihistorikk i innkommende rekkefølge, uten eldre godkjenninger fra før vedtaket
     */
    fun bygg(
        godkjentePrisinfoer: List<OkonomiGodkjentForHistorikk>,
        vedtak: Vedtak?,
    ): List<DeltakerHistorikk.EnkeltplassOkonomiGodkjent> {
        val vedtakFattetTidspunkt = vedtak?.fattet

        // Prisinfoene kommer eldste først, så den siste før vedtaket utløste vedtaket.
        // MERK: Flere godkjente prisinfoer før hovedvedtak er edge-case som krever
        // innsats for å fremprovosere.
        val (prisinfoerForVedtak, prisinfoerEtterVedtak) = godkjentePrisinfoer.partition { prisinfo ->
            vedtakFattetTidspunkt?.let { prisinfo.sistEndret <= it } ?: false
        }

        // Hvis flere godkjenninger ligger før vedtaket, viser vi bare den siste fordi den utløste vedtaket.
        val prisinfoerForHistorikk = if (prisinfoerForVedtak.size > 1) {
            listOf(prisinfoerForVedtak.last()) + prisinfoerEtterVedtak
        } else {
            godkjentePrisinfoer
        }

        // Hvis en prisinfo utløste vedtaket, ligger den først i listen og får markeringen.
        return prisinfoerForHistorikk.mapIndexed { index, prisinformasjon ->
            val erForsteGodkjenning = prisinfoerForVedtak.isNotEmpty() && index == 0
            DeltakerHistorikk.EnkeltplassOkonomiGodkjent(
                prisinformasjon.copy(
                    erForsteGodkjenning = erForsteGodkjenning,
                    vedtak = if (erForsteGodkjenning) vedtak else null,
                ),
            )
        }
    }
}
