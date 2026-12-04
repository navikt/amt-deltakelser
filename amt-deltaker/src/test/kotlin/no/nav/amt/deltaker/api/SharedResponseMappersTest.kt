package no.nav.amt.deltaker.api

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import no.nav.amt.deltaker.api.response.SharedResponseMappers
import no.nav.amt.deltaker.tiltaksarrangor.forslag.ForslagRepository
import no.nav.amt.deltaker.tiltaksarrangor.vurdering.VurderingRepository
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.amt.lib.models.arrangor.melding.Vurderingstype
import no.nav.amt.lib.models.deltaker.Vurdering
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class SharedResponseMappersTest {
    @Test
    fun `hentEndringsforslagVenterPaSvar - returnerer kun forslag som venter på svar`() {
        // Arrange
        val deltakerId = UUID.randomUUID()
        val forslagRepository = mockk<ForslagRepository>()

        val venter = lagForslag(deltakerId, ForslagFraTiltaksarrangor.Status.VenterPaSvar)
        val tilbakekalt = lagForslag(
            deltakerId,
            ForslagFraTiltaksarrangor.Status.Tilbakekalt(
                tilbakekaltAvArrangorAnsattId = UUID.randomUUID(),
                tilbakekalt = LocalDateTime.now(),
            ),
        )
        val godkjent = lagForslag(
            deltakerId,
            ForslagFraTiltaksarrangor.Status.Godkjent(
                godkjentAv = ForslagFraTiltaksarrangor.NavAnsatt(UUID.randomUUID(), UUID.randomUUID()),
                godkjent = LocalDateTime.now(),
            ),
        )

        every { forslagRepository.getForDeltaker(deltakerId) } returns listOf(venter, tilbakekalt, godkjent)

        // Act
        val resultat = SharedResponseMappers.hentEndringsforslagVenterPaSvar(forslagRepository, deltakerId)

        // Assert
        resultat shouldBe listOf(venter)
    }

    @Test
    fun `hentEndringsforslagVenterPaSvar - tomt resultat når ingen venter`() {
        // Arrange
        val deltakerId = UUID.randomUUID()
        val forslagRepository = mockk<ForslagRepository>()
        every { forslagRepository.getForDeltaker(deltakerId) } returns emptyList()

        // Act
        val resultat = SharedResponseMappers.hentEndringsforslagVenterPaSvar(forslagRepository, deltakerId)

        // Assert
        resultat shouldHaveSize 0
    }

    @Test
    fun `hentSisteVurdering - returnerer vurdering med høyest gyldigFra`() {
        // Arrange
        val deltakerId = UUID.randomUUID()
        val vurderingRepository = mockk<VurderingRepository>()

        val eldst = lagVurdering(deltakerId, LocalDateTime.now().minusDays(10), Vurderingstype.OPPFYLLER_IKKE_KRAVENE)
        val midt = lagVurdering(deltakerId, LocalDateTime.now().minusDays(5), Vurderingstype.OPPFYLLER_KRAVENE)
        val nyest = lagVurdering(deltakerId, LocalDateTime.now(), Vurderingstype.OPPFYLLER_IKKE_KRAVENE)

        every { vurderingRepository.getForDeltaker(deltakerId) } returns listOf(eldst, nyest, midt)

        // Act
        val resultat = SharedResponseMappers.hentSisteVurdering(vurderingRepository, deltakerId)

        // Assert
        resultat shouldBe nyest
    }

    @Test
    fun `hentSisteVurdering - returnerer null når ingen vurderinger finnes`() {
        // Arrange
        val deltakerId = UUID.randomUUID()
        val vurderingRepository = mockk<VurderingRepository>()
        every { vurderingRepository.getForDeltaker(deltakerId) } returns emptyList()

        // Act
        val resultat = SharedResponseMappers.hentSisteVurdering(vurderingRepository, deltakerId)

        // Assert
        resultat shouldBe null
    }

    private fun lagForslag(
        deltakerId: UUID,
        status: ForslagFraTiltaksarrangor.Status,
    ) = ForslagFraTiltaksarrangor(
        id = UUID.randomUUID(),
        deltakerId = deltakerId,
        opprettetAvArrangorAnsattId = UUID.randomUUID(),
        opprettet = LocalDateTime.now(),
        begrunnelse = null,
        endring = ForslagFraTiltaksarrangor.ForlengDeltakelse(LocalDate.now().plusWeeks(2)),
        status = status,
    )

    private fun lagVurdering(
        deltakerId: UUID,
        gyldigFra: LocalDateTime,
        type: Vurderingstype,
    ) = Vurdering(
        id = UUID.randomUUID(),
        deltakerId = deltakerId,
        opprettetAvArrangorAnsattId = UUID.randomUUID(),
        gyldigFra = gyldigFra,
        vurderingstype = type,
        begrunnelse = null,
    )
}
