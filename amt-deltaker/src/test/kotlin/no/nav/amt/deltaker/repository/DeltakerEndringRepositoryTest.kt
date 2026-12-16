package no.nav.amt.deltaker.repository

import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.navansatt.NavAnsattRepository
import no.nav.amt.deltaker.navenhet.NavEnhetRepository
import no.nav.amt.deltaker.service.DeltakerTestUtils.sammenlignDeltakerEndring
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerEndring
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestRepository
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringRepository
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Innhold
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.Deltakelsesmengde.Companion.FALLBACK_DELTAKELSESPROSENT
import no.nav.amt.lib.testing.DatabaseTestExtension
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.time.LocalDate
import java.time.LocalDateTime

class DeltakerEndringRepositoryTest {
    private val deltakerEndringRepository = DeltakerEndringRepository()

    private val navEnhetRepository = NavEnhetRepository()
    private val navAnsattRepository = NavAnsattRepository()

    companion object {
        @RegisterExtension
        val dbExtension = DatabaseTestExtension()
    }

    @Test
    fun `getForDeltaker - to endringer for deltaker, navansatt og enhet finnes - returnerer endring med navn for ansatt og enhet`() {
        val navEnhet1 = lagNavEnhet()
        navEnhetRepository.upsert(navEnhet1)

        val navAnsatt1 = lagNavAnsatt(navEnhetId = navEnhet1.id)
        navAnsattRepository.upsert(navAnsatt1)

        val navEnhet2 = lagNavEnhet()
        navEnhetRepository.upsert(navEnhet2)

        val navAnsatt2 = lagNavAnsatt(navEnhetId = navEnhet2.id)
        navAnsattRepository.upsert(navAnsatt2)

        val deltaker = lagDeltaker()
        val deltakerEndring = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endretAv = navAnsatt1.id,
            endretAvEnhet = navEnhet1.id,
        )
        val deltakerEndring2 = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endring = DeltakerEndring.Endring.EndreInnhold("ledetekst", listOf(Innhold("tekst", "type", true, null))),
            endretAv = navAnsatt2.id,
            endretAvEnhet = navEnhet2.id,
        )
        TestRepository.insert(deltaker)

        deltakerEndringRepository.upsert(deltakerEndring)
        deltakerEndringRepository.upsert(deltakerEndring2)

        val endringFraDb = deltakerEndringRepository.getForDeltaker(deltaker.id)

        endringFraDb.size shouldBe 2
        sammenlignDeltakerEndring(
            endringFraDb.first { it.id == deltakerEndring.id },
            deltakerEndring.copy(endretAv = navAnsatt1.id, endretAvEnhet = navEnhet1.id),
        )
        sammenlignDeltakerEndring(
            endringFraDb.first { it.id == deltakerEndring2.id },
            deltakerEndring2.copy(endretAv = navAnsatt2.id, endretAvEnhet = navEnhet2.id),
        )
    }

    @Test
    fun `getForDeltaker - deltaker er feilregistrert - returnerer tom liste`() {
        val navEnhet1 = lagNavEnhet()
        navEnhetRepository.upsert(navEnhet1)

        val navAnsatt1 = lagNavAnsatt(navEnhetId = navEnhet1.id)
        navAnsattRepository.upsert(navAnsatt1)

        val navEnhet2 = lagNavEnhet()
        navEnhetRepository.upsert(navEnhet2)

        val navAnsatt2 = lagNavAnsatt(navEnhetId = navEnhet2.id)
        navAnsattRepository.upsert(navAnsatt2)

        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.FEILREGISTRERT),
        )
        val deltakerEndring = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endretAv = navAnsatt1.id,
            endretAvEnhet = navEnhet1.id,
        )
        val deltakerEndring2 = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endring = DeltakerEndring.Endring.EndreInnhold("ledetekst", listOf(Innhold("tekst", "type", true, null))),
            endretAv = navAnsatt2.id,
            endretAvEnhet = navEnhet2.id,
        )
        TestRepository.insert(deltaker)

        deltakerEndringRepository.upsert(deltakerEndring)
        deltakerEndringRepository.upsert(deltakerEndring2)

        val endringFraDb = deltakerEndringRepository.getForDeltaker(deltaker.id)

        endringFraDb.size shouldBe 0
    }

    @Test
    fun `get - deltaker har flere gjeldende statuser - returnerer endring`() {
        // Arrange
        val navEnhet = lagNavEnhet()
        navEnhetRepository.upsert(navEnhet)
        val navAnsatt = lagNavAnsatt(navEnhetId = navEnhet.id)
        navAnsattRepository.upsert(navAnsatt)

        val now = LocalDateTime.now()
        val gyldigFra = now.minusDays(3)
        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(
                statusType = DeltakerStatus.Type.DELTAR,
                gyldigFra = gyldigFra,
                opprettet = now.minusDays(2),
            ),
        )
        TestRepository.insert(deltaker)
        DeltakerStatusRepository.lagreStatus(
            deltakerId = deltaker.id,
            deltakerStatus = lagDeltakerStatus(
                statusType = DeltakerStatus.Type.VENTER_PA_OPPSTART,
                gyldigFra = gyldigFra,
                opprettet = now.minusDays(1),
            ),
        )
        val deltakerEndring = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endretAv = navAnsatt.id,
            endretAvEnhet = navEnhet.id,
        )
        deltakerEndringRepository.upsert(deltakerEndring)

        // Act
        val endringFraDb = deltakerEndringRepository.get(deltakerEndring.id).getOrThrow()

        // Assert
        endringFraDb.id shouldBe deltakerEndring.id
    }

    @Test
    fun `getUbehandletDeltakelsesmengder - returnerer endringer som skal behandles i dag`() {
        val navEnhet = lagNavEnhet()
        navEnhetRepository.upsert(navEnhet)

        val navAnsatt = lagNavAnsatt(navEnhetId = navEnhet.id)
        navAnsattRepository.upsert(navAnsatt)

        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
        )
        TestRepository.insertAll(navEnhet, navAnsatt, deltaker)

        val behandlet = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endretAv = navAnsatt.id,
            endretAvEnhet = navEnhet.id,
            endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                deltakelsesprosent = FALLBACK_DELTAKELSESPROSENT,
                dagerPerUke = null,
                gyldigFra = LocalDate.now().plusMonths(1),
                begrunnelse = null,
            ),
        )

        val skalBehandles = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endretAv = navAnsatt.id,
            endretAvEnhet = navEnhet.id,
            endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                deltakelsesprosent = 42F,
                dagerPerUke = null,
                gyldigFra = LocalDate.now(),
                begrunnelse = null,
            ),
        )

        val skalBehandlesSenere = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endretAv = navAnsatt.id,
            endretAvEnhet = navEnhet.id,
            endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                deltakelsesprosent = FALLBACK_DELTAKELSESPROSENT,
                dagerPerUke = null,
                gyldigFra = LocalDate.now().plusMonths(1),
                begrunnelse = null,
            ),
        )

        deltakerEndringRepository.upsert(behandlet)
        deltakerEndringRepository.upsert(skalBehandles, null)
        deltakerEndringRepository.upsert(skalBehandlesSenere, null)

        val endringer = deltakerEndringRepository.getUbehandletDeltakelsesmengder()

        endringer.size shouldBe 1
        sammenlignDeltakerEndring(endringer.first(), skalBehandles)
    }

    @Test
    fun `getUbehandletDeltakelsesmengder - returnerer neste endring etter at første er behandlet`() {
        // Arrange
        val navEnhet = lagNavEnhet()
        navEnhetRepository.upsert(navEnhet)

        val navAnsatt = lagNavAnsatt(navEnhetId = navEnhet.id)
        navAnsattRepository.upsert(navAnsatt)

        val deltaker = lagDeltaker(
            status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
        )
        TestRepository.insertAll(navEnhet, navAnsatt, deltaker)

        val gyldigFra = LocalDate.now()
        val endringer = listOf(
            lagDeltakerEndring(
                deltakerId = deltaker.id,
                endretAv = navAnsatt.id,
                endretAvEnhet = navEnhet.id,
                endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                    deltakelsesprosent = 50F,
                    dagerPerUke = null,
                    gyldigFra = gyldigFra,
                    begrunnelse = null,
                ),
            ),
            lagDeltakerEndring(
                deltakerId = deltaker.id,
                endretAv = navAnsatt.id,
                endretAvEnhet = navEnhet.id,
                endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                    deltakelsesprosent = 60F,
                    dagerPerUke = null,
                    gyldigFra = gyldigFra,
                    begrunnelse = null,
                ),
            ),
        )
        endringer.forEach { deltakerEndringRepository.upsert(it, null) }

        // Act: Hent én rad, marker den som behandlet, og hent neste ventende rad.
        val firstBatch = deltakerEndringRepository.getUbehandletDeltakelsesmengder(limit = 1)
        firstBatch.size shouldBe 1
        deltakerEndringRepository.upsert(firstBatch.single(), LocalDateTime.now())

        val nextBatch = deltakerEndringRepository.getUbehandletDeltakelsesmengder(limit = 1)

        // Assert
        nextBatch.map { it.id } shouldBe endringer.filterNot { it.id == firstBatch.single().id }.map { it.id }
    }
}
