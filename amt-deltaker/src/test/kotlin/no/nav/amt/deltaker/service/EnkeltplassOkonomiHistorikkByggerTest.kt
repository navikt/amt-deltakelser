package no.nav.amt.deltaker.service

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.OkonomiGodkjentForHistorikk
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Anskaffelse
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.util.UUID

class EnkeltplassOkonomiHistorikkByggerTest {
    private val vedtakFattet = LocalDateTime.of(2026, 11, 30, 12, 0)

    @Nested
    inner class ByggTests {
        @Test
        fun `tom liste gir tom historikk`() {
            // Arrange
            val vedtak = lagVedtak(fattet = vedtakFattet)

            // Act
            val resultat = EnkeltplassOkonomiHistorikkBygger.bygg(emptyList(), vedtak)

            // Assert
            resultat.shouldBeEmpty()
        }

        @Test
        fun `en prisinfo før vedtaket blir første godkjenning og beholder alle øvrige felt`() {
            // Arrange
            val vedtak = lagVedtak(fattet = vedtakFattet)
            val prisinfo = lagGodkjentPrisinfo(vedtakFattet.minusSeconds(1))

            // Act
            val resultat = EnkeltplassOkonomiHistorikkBygger.bygg(listOf(prisinfo), vedtak)

            // Assert
            resultat shouldBe listOf(
                DeltakerHistorikk.EnkeltplassOkonomiGodkjent(
                    prisinfo.copy(erForsteGodkjenning = true, vedtak = vedtak),
                ),
            )
        }

        @Test
        fun `beholder én prisinfo før vedtaket og alle senere godkjenninger i innkommende rekkefølge`() {
            // Arrange
            val vedtak = lagVedtak(fattet = vedtakFattet)
            val forVedtak = lagGodkjentPrisinfo(vedtakFattet.minusSeconds(1))
            val etterVedtak = listOf(
                lagGodkjentPrisinfo(vedtakFattet.plusSeconds(1), pris = 200),
                lagGodkjentPrisinfo(vedtakFattet.plusSeconds(2), pris = 300),
            )

            // Act
            val resultat = EnkeltplassOkonomiHistorikkBygger.bygg(listOf(forVedtak) + etterVedtak, vedtak)

            // Assert
            resultat.map { it.okonomiGodkjent } shouldBe
                listOf(forVedtak.copy(erForsteGodkjenning = true, vedtak = vedtak)) + etterVedtak
        }

        @Test
        fun `utelater eldre godkjenninger før vedtaket og markerer bare den siste`() {
            // Arrange
            val vedtak = lagVedtak(fattet = vedtakFattet)
            val eldste = lagGodkjentPrisinfo(vedtakFattet.minusMinutes(2))
            val sisteForVedtak = lagGodkjentPrisinfo(vedtakFattet.minusMinutes(1), pris = 200)
            val etterVedtak = lagGodkjentPrisinfo(vedtakFattet.plusMinutes(1), pris = 300)

            // Act
            val resultat = EnkeltplassOkonomiHistorikkBygger.bygg(listOf(eldste, sisteForVedtak, etterVedtak), vedtak)

            // Assert
            resultat.map { it.okonomiGodkjent } shouldBe listOf(
                sisteForVedtak.copy(erForsteGodkjenning = true, vedtak = vedtak),
                etterVedtak,
            )
        }

        @Test
        fun `godkjenning på nøyaktig vedtakstidspunkt regnes som første godkjenning`() {
            // Arrange
            val vedtak = lagVedtak(fattet = vedtakFattet)
            val tidligere = lagGodkjentPrisinfo(vedtakFattet.minusNanos(1))
            val samtidig = lagGodkjentPrisinfo(vedtakFattet, pris = 200)
            val senere = lagGodkjentPrisinfo(vedtakFattet.plusNanos(1), pris = 300)

            // Act
            val resultat = EnkeltplassOkonomiHistorikkBygger.bygg(listOf(tidligere, samtidig, senere), vedtak)

            // Assert
            resultat.map { it.okonomiGodkjent } shouldBe listOf(
                samtidig.copy(erForsteGodkjenning = true, vedtak = vedtak),
                senere,
            )
        }

        @Test
        fun `velger siste oppføring i innkommende rekkefølge når flere har likt tidspunkt før vedtaket`() {
            // Arrange
            val vedtak = lagVedtak(fattet = vedtakFattet)
            val forste = lagGodkjentPrisinfo(vedtakFattet.minusSeconds(1))
            val siste = lagGodkjentPrisinfo(forste.sistEndret, pris = 200)

            // Act
            val resultat = EnkeltplassOkonomiHistorikkBygger.bygg(listOf(forste, siste), vedtak)

            // Assert
            resultat.map { it.okonomiGodkjent } shouldBe listOf(siste.copy(erForsteGodkjenning = true, vedtak = vedtak))
        }

        @Test
        fun `beholder bare siste godkjenning når alle ligger før vedtaket`() {
            // Arrange
            val vedtak = lagVedtak(fattet = vedtakFattet)
            val prisinfoer = listOf(
                lagGodkjentPrisinfo(vedtakFattet.minusMinutes(3)),
                lagGodkjentPrisinfo(vedtakFattet.minusMinutes(2), pris = 200),
                lagGodkjentPrisinfo(vedtakFattet.minusMinutes(1), pris = 300),
            )

            // Act
            val resultat = EnkeltplassOkonomiHistorikkBygger.bygg(prisinfoer, vedtak)

            // Assert
            resultat.map { it.okonomiGodkjent } shouldBe listOf(prisinfoer.last().copy(erForsteGodkjenning = true, vedtak = vedtak))
        }

        @Test
        fun `beholder alle uten markering når ingen godkjenninger ligger før vedtaket`() {
            // Arrange
            val vedtak = lagVedtak(fattet = vedtakFattet)
            val prisinfoer = listOf(
                lagGodkjentPrisinfo(vedtakFattet.plusSeconds(1)),
                lagGodkjentPrisinfo(vedtakFattet.plusSeconds(2), pris = 200),
            )

            // Act
            val resultat = EnkeltplassOkonomiHistorikkBygger.bygg(prisinfoer, vedtak)

            // Assert
            resultat.map { it.okonomiGodkjent } shouldBe prisinfoer
        }

        @Test
        fun `beholder alle uten markering når vedtaket ikke er fattet`() {
            // Arrange
            val vedtak = lagVedtak(fattet = null)
            val prisinfoer = listOf(
                lagGodkjentPrisinfo(vedtakFattet.minusSeconds(1)),
                lagGodkjentPrisinfo(vedtakFattet.plusSeconds(1), pris = 200),
            )

            // Act
            val resultat = EnkeltplassOkonomiHistorikkBygger.bygg(prisinfoer, vedtak)

            // Assert
            resultat.map { it.okonomiGodkjent } shouldBe prisinfoer
        }

        @Test
        fun `beholder alle uten markering når vedtak mangler`() {
            // Arrange
            val prisinfoer = listOf(
                lagGodkjentPrisinfo(vedtakFattet.minusSeconds(1)),
                lagGodkjentPrisinfo(vedtakFattet.plusSeconds(1), pris = 200),
            )

            // Act
            val resultat = EnkeltplassOkonomiHistorikkBygger.bygg(prisinfoer, vedtak = null)

            // Assert
            resultat.map { it.okonomiGodkjent } shouldBe prisinfoer
        }

        @Test
        fun `nullstiller tidligere markering og vedtak uten å endre innkommende prisinfo`() {
            // Arrange
            val vedtak = lagVedtak(fattet = vedtakFattet)
            val prisinfo = lagGodkjentPrisinfo(vedtakFattet.plusSeconds(1)).copy(
                erForsteGodkjenning = true,
                vedtak = vedtak,
            )

            // Act
            val resultat = EnkeltplassOkonomiHistorikkBygger.bygg(listOf(prisinfo), vedtak)

            // Assert
            resultat.single().okonomiGodkjent shouldBe prisinfo.copy(erForsteGodkjenning = false, vedtak = null)
            prisinfo.erForsteGodkjenning shouldBe true
            prisinfo.vedtak shouldBe vedtak
        }

        @Test
        fun `beholder prisinfo uten prisinformasjon og knytter til det lagrede vedtaket`() {
            // Arrange
            val vedtak = lagVedtak(fattet = vedtakFattet)
            val prisinfo = lagGodkjentPrisinfo(vedtakFattet.minusSeconds(1)).copy(prisinformasjon = null)

            // Act
            val resultat = EnkeltplassOkonomiHistorikkBygger.bygg(listOf(prisinfo), vedtak)

            // Assert
            resultat.single().okonomiGodkjent shouldBe prisinfo.copy(erForsteGodkjenning = true, vedtak = vedtak)
            (resultat.single().okonomiGodkjent.vedtak === vedtak) shouldBe true
        }
    }

    private fun lagGodkjentPrisinfo(
        sistEndret: LocalDateTime,
        pris: Int = 100,
    ) = OkonomiGodkjentForHistorikk(
        sistEndret = sistEndret,
        sistEndretAvNavAnsattId = UUID.randomUUID(),
        sistEndretAvNavEnhetId = UUID.randomUUID(),
        prisinformasjon = Anskaffelse(pris = pris, begrunnelse = "Pris $pris"),
    )
}
