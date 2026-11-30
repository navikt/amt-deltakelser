package no.nav.amt.deltaker.kafka.dto

import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.extensions.toVurderingFraArrangorData
import no.nav.amt.deltaker.kafka.payload.DeltakerSisteEndringMapper
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerEndring
import no.nav.amt.deltaker.utils.data.TestData.lagEndringFraArrangor
import no.nav.amt.deltaker.utils.data.TestData.lagForslag
import no.nav.amt.deltaker.utils.data.TestData.lagInnsok
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.deltaker.utils.data.TestData.lagVurdering
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.OkonomiGodkjentForHistorikk
import no.nav.amt.lib.models.kafka.SisteEndring
import no.nav.amt.lib.models.tiltakskoordinator.EndringFraTiltakskoordinator
import no.nav.amt.lib.testing.utils.TestData.lagImportertFraArena
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.util.UUID

class DeltakerSisteEndringMapperTest {
    private val sistEndret = LocalDateTime.of(2026, 1, 1, 12, 0)
    private val navAnsatt = lagNavAnsatt()
    private val navEnhet = lagNavEnhet()
    private val vedtak = lagVedtak(
        sistEndretAv = navAnsatt,
        sistEndretAvEnhet = navEnhet,
        sistEndret = sistEndret.minusDays(10),
    )
    private val endring = lagDeltakerEndring(
        endret = sistEndret.minusDays(5),
    )
    private val ignorerteOppforinger = listOf(
        DeltakerHistorikk.Forslag(lagForslag()),
        DeltakerHistorikk.EndringFraArrangor(lagEndringFraArrangor()),
        DeltakerHistorikk.ImportertFraArena(lagImportertFraArena()),
        DeltakerHistorikk.VurderingFraArrangor(lagVurdering(deltakerId = vedtak.deltakerId).toVurderingFraArrangorData()),
        DeltakerHistorikk.InnsokPaaFellesOppstart(lagInnsok()),
        DeltakerHistorikk.EndringFraTiltakskoordinator(
            EndringFraTiltakskoordinator(
                id = UUID.randomUUID(),
                deltakerId = vedtak.deltakerId,
                endring = EndringFraTiltakskoordinator.TildelPlass,
                endretAv = navAnsatt.id,
                endretAvEnhet = navEnhet.id,
                endret = sistEndret,
            ),
        ),
        DeltakerHistorikk.EnkeltplassOkonomiGodkjent(
            OkonomiGodkjentForHistorikk(
                sistEndret = sistEndret,
                sistEndretAvNavAnsattId = navAnsatt.id,
                sistEndretAvNavEnhetId = navEnhet.id,
            ),
        ),
    )

    @Test
    fun `tom historikk gir ingen endringsmetadata`() {
        // Act
        val metadata = DeltakerSisteEndringMapper.build(emptyList(), sistEndret)

        // Assert
        metadata shouldBe null
    }

    @Test
    fun `historikk uten vedtak eller deltakerendringer gir ingen endringsmetadata`() {
        ignorerteOppforinger.forEach { oppforing ->
            // Act
            val metadata = DeltakerSisteEndringMapper.build(listOf(oppforing), sistEndret)

            // Assert
            metadata shouldBe null
        }
    }

    @Test
    fun `vedtak gir sist endret ansatt og enhet med deltakerens tidsstempel`() {
        // Act
        val metadata = DeltakerSisteEndringMapper.build(listOf(DeltakerHistorikk.Vedtak(vedtak)), sistEndret)

        // Assert
        metadata shouldBe SisteEndring(
            utfortAvNavAnsattId = navAnsatt.id,
            navEnhetId = navEnhet.id,
            timestamp = sistEndret,
        )
    }

    @Test
    fun `deltakerendring gir endret av ansatt og enhet med deltakerens tidsstempel`() {
        // Act
        val metadata = DeltakerSisteEndringMapper.build(listOf(DeltakerHistorikk.Endring(endring)), sistEndret)

        // Assert
        metadata shouldBe SisteEndring(
            utfortAvNavAnsattId = endring.endretAv,
            navEnhetId = endring.endretAvEnhet,
            timestamp = sistEndret,
        )
    }

    @Test
    fun `første vedtak i innkommende rekkefølge velges selv om et senere vedtak er nyere`() {
        // Arrange
        val nyereVedtak = lagVedtak(sistEndret = sistEndret)
        val historikk = listOf(DeltakerHistorikk.Vedtak(vedtak), DeltakerHistorikk.Vedtak(nyereVedtak))

        // Act
        val metadata = DeltakerSisteEndringMapper.build(historikk, sistEndret)

        // Assert
        metadata shouldBe SisteEndring(navAnsatt.id, navEnhet.id, sistEndret)
    }

    @Test
    fun `første deltakerendring i innkommende rekkefølge velges selv om en senere endring er nyere`() {
        // Arrange
        val nyereEndring = lagDeltakerEndring(endret = sistEndret)
        val historikk = listOf(DeltakerHistorikk.Endring(endring), DeltakerHistorikk.Endring(nyereEndring))

        // Act
        val metadata = DeltakerSisteEndringMapper.build(historikk, sistEndret)

        // Assert
        metadata shouldBe SisteEndring(endring.endretAv, endring.endretAvEnhet, sistEndret)
    }

    @Test
    fun `rekkefølgen avgjør valget mellom vedtak og deltakerendring`() {
        // Arrange
        val vedtakHistorikk = DeltakerHistorikk.Vedtak(vedtak)
        val endringHistorikk = DeltakerHistorikk.Endring(endring)

        // Act
        val vedtakForst = DeltakerSisteEndringMapper.build(listOf(vedtakHistorikk, endringHistorikk), sistEndret)
        val endringForst = DeltakerSisteEndringMapper.build(listOf(endringHistorikk, vedtakHistorikk), sistEndret)

        // Assert
        vedtakForst shouldBe SisteEndring(navAnsatt.id, navEnhet.id, sistEndret)
        endringForst shouldBe SisteEndring(endring.endretAv, endring.endretAvEnhet, sistEndret)
    }

    @Test
    fun `andre historikktyper foran vedtak eller deltakerendring påvirker ikke valget`() {
        listOf(DeltakerHistorikk.Vedtak(vedtak), DeltakerHistorikk.Endring(endring)).forEach { oppforing ->
            // Arrange
            val historikk = ignorerteOppforinger + oppforing
            val forventet = when (oppforing) {
                is DeltakerHistorikk.Vedtak -> SisteEndring(navAnsatt.id, navEnhet.id, sistEndret)
                is DeltakerHistorikk.Endring -> SisteEndring(endring.endretAv, endring.endretAvEnhet, sistEndret)
                else -> error("Testen krever vedtak eller deltakerendring")
            }

            // Act
            val metadata = DeltakerSisteEndringMapper.build(historikk, sistEndret)

            // Assert
            metadata shouldBe forventet
        }
    }
}
