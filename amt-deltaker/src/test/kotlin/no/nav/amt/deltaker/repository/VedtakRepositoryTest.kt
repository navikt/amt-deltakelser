package no.nav.amt.deltaker.repository

import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.navansatt.NavAnsattRepository
import no.nav.amt.deltaker.navenhet.NavEnhetRepository
import no.nav.amt.deltaker.service.DeltakerTestUtils.sammenlignVedtak
import no.nav.amt.deltaker.utils.data.TestData
import no.nav.amt.deltaker.utils.data.TestRepository
import no.nav.amt.lib.models.deltaker.Vedtak
import no.nav.amt.lib.testing.DatabaseTestExtension
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.time.LocalDateTime
import java.util.UUID

class VedtakRepositoryTest {
    private val vedtakRepository = VedtakRepository()
    private val navEnhetRepository = NavEnhetRepository()
    private val navAnsattRepository = NavAnsattRepository()

    private val navEnhet = lagNavEnhet()
    private val navAnsatt = lagNavAnsatt(navEnhetId = navEnhet.id)

    companion object {
        @RegisterExtension
        val dbExtension = DatabaseTestExtension()
    }

    @BeforeEach
    fun setup() {
        navEnhetRepository.upsert(navEnhet)
        navAnsattRepository.upsert(navAnsatt)
    }

    @Test
    fun `fatter innbyggers vedtak bare én gang og bevarer øvrige vedtaksopplysninger`() {
        // Arrange
        val deltaker = TestData.lagDeltaker()
        TestRepository.insert(deltaker)
        val vedtak = vedtakRepository.upsert(
            TestData.lagVedtak(
                deltakerVedVedtak = deltaker,
                opprettetAv = navAnsatt,
                opprettetAvEnhet = navEnhet,
            ),
        )

        // Act
        val fattet = vedtakRepository.fattVedtakForInnbygger(vedtak.id)
        val fattetVedtak = vedtakRepository.get(vedtak.id).shouldNotBeNull()
        val fattetIgjen = vedtakRepository.fattVedtakForInnbygger(vedtak.id)

        // Assert
        fattet shouldBe true
        fattetVedtak.fattet.shouldNotBeNull()
        fattetVedtak shouldBe vedtak.copy(fattet = fattetVedtak.fattet, sistEndret = fattetVedtak.sistEndret)
        fattetIgjen shouldBe false
        vedtakRepository.get(vedtak.id) shouldBe fattetVedtak
    }

    @Test
    fun `fatter ikke avbrutt vedtak og lar det forbli uendret`() {
        // Arrange
        val deltaker = TestData.lagDeltaker()
        TestRepository.insert(deltaker)
        val vedtak = vedtakRepository.upsert(
            TestData.lagVedtak(
                deltakerVedVedtak = deltaker,
                opprettetAv = navAnsatt,
                opprettetAvEnhet = navEnhet,
                gyldigTil = LocalDateTime.now(),
            ),
        )

        // Act
        val fattet = vedtakRepository.fattVedtakForInnbygger(vedtak.id)

        // Assert
        fattet shouldBe false
        vedtakRepository.get(vedtak.id) shouldBe vedtak
    }

    @Test
    fun `oppretter ikke vedtak når vedtaks-ID ikke finnes`() {
        // Arrange
        val vedtakId = UUID.randomUUID()

        // Act
        val fattet = vedtakRepository.fattVedtakForInnbygger(vedtakId)

        // Assert
        fattet shouldBe false
        vedtakRepository.get(vedtakId) shouldBe null
    }

    @Test
    fun `upsert - nytt vedtak - inserter`() {
        val deltaker = TestData.lagDeltaker()
        val vedtak: Vedtak = TestData.lagVedtak(
            deltakerVedVedtak = deltaker,
            opprettetAv = navAnsatt,
            opprettetAvEnhet = navEnhet,
        )
        TestRepository.insert(deltaker)

        val upsertedVedtak = vedtakRepository.upsert(vedtak)

        sammenlignVedtak(upsertedVedtak, vedtak)
    }

    @Test
    fun `upsert - oppdatert vedtak - oppdaterer`() {
        val deltaker = TestData.lagDeltaker()
        val vedtak: Vedtak = TestData.lagVedtak(
            deltakerVedVedtak = deltaker,
            opprettetAv = navAnsatt,
            opprettetAvEnhet = navEnhet,
        )
        TestRepository.insert(deltaker)
        vedtakRepository.upsert(vedtak)

        val oppdatertVedtak = vedtak.copy(fattet = LocalDateTime.now())

        val upsertedVedtak = vedtakRepository.upsert(oppdatertVedtak)

        sammenlignVedtak(upsertedVedtak, oppdatertVedtak)
    }

    @Test
    fun `upsert - vedtak fattet av nav - inserter`() {
        val deltaker = TestData.lagDeltaker()
        val vedtak: Vedtak = TestData.lagVedtak(
            deltakerVedVedtak = deltaker,
            opprettetAv = navAnsatt,
            opprettetAvEnhet = navEnhet,
            fattet = LocalDateTime.now(),
            fattetAvNav = true,
        )
        TestRepository.insert(deltaker)

        val upsertedVedtak = vedtakRepository.upsert(vedtak)

        sammenlignVedtak(upsertedVedtak, vedtak)
    }
}
