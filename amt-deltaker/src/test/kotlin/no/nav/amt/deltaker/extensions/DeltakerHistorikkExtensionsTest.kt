package no.nav.amt.deltaker.extensions

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerEndring
import no.nav.amt.deltaker.utils.data.TestData.lagInnsok
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.testing.utils.TestData.lagDeltakerVedImport
import no.nav.amt.lib.testing.utils.TestData.lagImportertFraArena
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class DeltakerHistorikkExtensionsTest {
    private val tidspunkt = LocalDateTime.of(2026, 11, 30, 12, 0)

    @Test
    fun `tom historikk gir ingen vedtaksdato`() {
        // Arrange
        val historikk = emptyList<DeltakerHistorikk>()

        // Act
        val resultat = historikk.getForsteVedtakFattet()

        // Assert
        resultat.shouldBeNull()
    }

    @Test
    fun `historikk med bare endringer og innsøk gir ingen vedtaksdato`() {
        // Arrange
        val historikk = listOf(
            DeltakerHistorikk.Endring(lagDeltakerEndring(endret = tidspunkt)),
            DeltakerHistorikk.InnsokPaaFellesOppstart(lagInnsok(innsokt = tidspunkt.minusDays(1))),
        )

        // Act
        val resultat = historikk.getForsteVedtakFattet()

        // Assert
        resultat.shouldBeNull()
    }

    @Test
    fun `bruker fattet-datoen og ikke opprettelsesdatoen for ett vedtak`() {
        // Arrange
        val vedtak = lagVedtak(opprettet = tidspunkt.minusDays(2), fattet = tidspunkt)
        val historikk = listOf(DeltakerHistorikk.Vedtak(vedtak))

        // Act
        val resultat = historikk.getForsteVedtakFattet()

        // Assert
        resultat shouldBe tidspunkt.toLocalDate()
    }

    @Test
    fun `velger vedtaket med tidligst opprettelsestidspunkt uavhengig av rekkefølge og fattet-dato`() {
        // Arrange
        val eldste = lagVedtak(opprettet = tidspunkt.minusDays(4), fattet = tidspunkt)
        val nyere = lagVedtak(opprettet = tidspunkt.minusDays(3), fattet = tidspunkt.minusDays(2))
        val historikk = listOf(
            DeltakerHistorikk.Vedtak(nyere),
            DeltakerHistorikk.Endring(lagDeltakerEndring(endret = tidspunkt.minusDays(5))),
            DeltakerHistorikk.Vedtak(eldste),
        )

        // Act
        val resultat = historikk.getForsteVedtakFattet()

        // Assert
        resultat shouldBe eldste.fattet?.toLocalDate()
    }

    @Test
    fun `vedtak uten fattet-tidspunkt gir ingen vedtaksdato`() {
        // Arrange
        val historikk = listOf(DeltakerHistorikk.Vedtak(lagVedtak(opprettet = tidspunkt, fattet = null)))

        // Act
        val resultat = historikk.getForsteVedtakFattet()

        // Assert
        resultat.shouldBeNull()
    }

    @Test
    fun `returnerer null når eldste vedtak ikke er fattet selv om et nyere vedtak er fattet`() {
        // Arrange
        val eldste = lagVedtak(opprettet = tidspunkt.minusDays(1), fattet = null)
        val nyere = lagVedtak(opprettet = tidspunkt, fattet = tidspunkt)
        val historikk = listOf(DeltakerHistorikk.Vedtak(nyere), DeltakerHistorikk.Vedtak(eldste))

        // Act
        val resultat = historikk.getForsteVedtakFattet()

        // Assert
        resultat.shouldBeNull()
    }

    @Test
    fun `beholder innkommende rekkefølge ved likt opprettelsestidspunkt`() {
        // Arrange
        val forste = DeltakerHistorikk.Vedtak(lagVedtak(opprettet = tidspunkt, fattet = tidspunkt.plusDays(2)))
        val andre = DeltakerHistorikk.Vedtak(lagVedtak(opprettet = tidspunkt, fattet = tidspunkt.plusDays(1)))
        val historikk = listOf(forste, andre)

        // Act
        val resultat = historikk.getForsteVedtakFattet()
        val omvendtResultat = historikk.reversed().getForsteVedtakFattet()

        // Assert
        resultat shouldBe forste.vedtak.fattet?.toLocalDate()
        omvendtResultat shouldBe andre.vedtak.fattet?.toLocalDate()
    }

    @Test
    fun `Arena-import gir søknadsdatoen og ikke importdatoen`() {
        // Arrange
        val innsoktDato = tidspunkt.toLocalDate().minusMonths(2)
        val import = lagImportertFraArena(
            importertDato = tidspunkt,
            deltakerVedImport = lagDeltakerVedImport(innsoktDato = innsoktDato, startdato = innsoktDato.plusDays(1)),
        )
        val historikk = listOf(DeltakerHistorikk.ImportertFraArena(import))

        // Act
        val resultat = historikk.getForsteVedtakFattet()

        // Assert
        resultat shouldBe innsoktDato
    }

    @Test
    fun `Arena-import prioriteres selv når vedtak har en tidligere fattet-dato`() {
        // Arrange
        val import = lagImportertFraArena(
            importertDato = tidspunkt,
            deltakerVedImport = lagDeltakerVedImport(innsoktDato = tidspunkt.toLocalDate()),
        )
        val vedtak = lagVedtak(opprettet = tidspunkt.minusMonths(2), fattet = tidspunkt.minusMonths(1))
        val historikk = listOf(
            DeltakerHistorikk.Vedtak(vedtak),
            DeltakerHistorikk.ImportertFraArena(import),
        )

        // Act
        val resultat = historikk.getForsteVedtakFattet()

        // Assert
        resultat shouldBe import.deltakerVedImport.innsoktDato
    }

    @Test
    fun `velger tidligste søknadsdato når historikken inneholder flere Arena-importer`() {
        // Arrange
        val tidligstInnsokt = lagImportertFraArena(
            importertDato = tidspunkt,
            deltakerVedImport = lagDeltakerVedImport(innsoktDato = tidspunkt.toLocalDate().minusMonths(2)),
        )
        val senereInnsokt = lagImportertFraArena(
            importertDato = tidspunkt.minusDays(1),
            deltakerVedImport = lagDeltakerVedImport(innsoktDato = tidspunkt.toLocalDate().minusMonths(1)),
        )
        val historikk = listOf(
            DeltakerHistorikk.ImportertFraArena(senereInnsokt),
            DeltakerHistorikk.ImportertFraArena(tidligstInnsokt),
        )

        // Act
        val resultat = historikk.getForsteVedtakFattet()

        // Assert
        resultat shouldBe tidligstInnsokt.deltakerVedImport.innsoktDato
    }
}
