package no.nav.amt.deltaker.api

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.api.response.SharedResponseMappers
import no.nav.amt.lib.models.arrangor.melding.Forslag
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

        val venter = lagForslag(deltakerId, Forslag.Status.VenterPaSvar)
        val tilbakekalt = lagForslag(
            deltakerId,
            Forslag.Status.Tilbakekalt(
                tilbakekaltAvArrangorAnsattId = UUID.randomUUID(),
                tilbakekalt = LocalDateTime.now(),
            ),
        )
        val godkjent = lagForslag(
            deltakerId,
            Forslag.Status.Godkjent(
                godkjentAv = Forslag.NavAnsatt(UUID.randomUUID(), UUID.randomUUID()),
                godkjent = LocalDateTime.now(),
            ),
        )

        // Act
        val resultat = SharedResponseMappers.hentEndringsforslagVenterPaSvar(listOf(venter, tilbakekalt, godkjent))

        // Assert
        resultat shouldBe listOf(venter)
    }

    @Test
    fun `hentEndringsforslagVenterPaSvar - tomt resultat når ingen venter`() {
        // Act
        val resultat = SharedResponseMappers.hentEndringsforslagVenterPaSvar(emptyList())

        // Assert
        resultat shouldHaveSize 0
    }

    @Test
    fun `hentSisteVurdering - returnerer vurdering med høyest gyldigFra`() {
        // Arrange
        val deltakerId = UUID.randomUUID()

        val eldst = lagVurdering(deltakerId, LocalDateTime.now().minusDays(10), Vurderingstype.OPPFYLLER_IKKE_KRAVENE)
        val midt = lagVurdering(deltakerId, LocalDateTime.now().minusDays(5), Vurderingstype.OPPFYLLER_KRAVENE)
        val nyest = lagVurdering(deltakerId, LocalDateTime.now(), Vurderingstype.OPPFYLLER_IKKE_KRAVENE)

        // Act
        val resultat = SharedResponseMappers.hentSisteVurdering(listOf(eldst, nyest, midt))

        // Assert
        resultat shouldBe nyest
    }

    @Test
    fun `hentSisteVurdering - returnerer null når ingen vurderinger finnes`() {
        // Act
        val resultat = SharedResponseMappers.hentSisteVurdering(emptyList())

        // Assert
        resultat shouldBe null
    }

    private fun lagForslag(
        deltakerId: UUID,
        status: Forslag.Status,
    ) = Forslag(
        id = UUID.randomUUID(),
        deltakerId = deltakerId,
        opprettetAvArrangorAnsattId = UUID.randomUUID(),
        opprettet = LocalDateTime.now(),
        begrunnelse = null,
        endring = Forslag.ForlengDeltakelse(LocalDate.now().plusWeeks(2)),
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
