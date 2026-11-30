package no.nav.amt.deltaker.extensions

import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.extensions.getInnsoktDatoFraImportertDeltaker
import java.time.LocalDate

/**
 * Finner første vedtaksdato, med søknadsdato fra Arena-import som førstevalg.
 *
 * Uten Arena-import brukes fattet-datoen fra vedtaket med tidligst opprettelsestidspunkt.
 * Hvis dette vedtaket ikke er fattet, returneres `null` selv om senere vedtak er fattet.
 * Ved likt opprettelsestidspunkt velges det første vedtaket i innkommende rekkefølge.
 *
 * @receiver deltakerhistorikken som skal vurderes
 * @return tidligste søknadsdato fra Arena-import, ellers første vedtaks fattet-dato eller `null`
 */
internal fun List<DeltakerHistorikk>.getForsteVedtakFattet(): LocalDate? {
    getInnsoktDatoFraImportertDeltaker()?.let { return it }

    val vedtak = filterIsInstance<DeltakerHistorikk.Vedtak>().map { it.vedtak }
    val forsteVedtak = vedtak.minByOrNull { it.opprettet }

    return forsteVedtak?.fattet?.toLocalDate()
}
