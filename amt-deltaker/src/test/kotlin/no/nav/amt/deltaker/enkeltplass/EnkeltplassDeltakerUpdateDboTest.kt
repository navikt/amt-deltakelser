package no.nav.amt.deltaker.enkeltplass

import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltaker.Innhold
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate

class EnkeltplassDeltakerUpdateDboTest {
    @Nested
    inner class LagDeltakerUpdateDbo {
        @Test
        fun `bygger oppdatering med angitte datoer beskrivelse og dager per uke`() {
            // Arrange
            val deltaker = lagDeltaker()
            val startdato = LocalDate.of(2027, 1, 1)
            val sluttdato = LocalDate.of(2027, 6, 1)

            // Act
            val resultat = lagDeltakerUpdateDbo(deltaker, startdato, sluttdato, "Deltakelse på enkeltplass", 3)

            // Assert
            resultat shouldBe EnkeltplassDeltakerUpdateDbo(
                id = deltaker.id,
                startdato = startdato,
                sluttdato = sluttdato,
                deltakelsesinnhold = Deltakelsesinnhold(
                    deltaker.gjennomforing.tiltakstype.innhold
                        ?.ledetekst,
                    listOf(Innhold.createFritekstInnhold("Deltakelse på enkeltplass")),
                ),
                dagerPerUke = 3F,
            )
        }

        @Test
        fun `beholder nullverdier og bygger tomt deltakelsesinnhold uten beskrivelse`() {
            // Arrange
            val deltaker = lagDeltaker()

            // Act
            val resultat = lagDeltakerUpdateDbo(deltaker, null, null, null, null)

            // Assert
            resultat shouldBe EnkeltplassDeltakerUpdateDbo(
                id = deltaker.id,
                startdato = null,
                sluttdato = null,
                deltakelsesinnhold = Deltakelsesinnhold(
                    deltaker.gjennomforing.tiltakstype.innhold
                        ?.ledetekst,
                    emptyList(),
                ),
                dagerPerUke = null,
            )
        }

        @Test
        fun `bygger deltakelsesinnhold uten ledetekst når tiltakstypen mangler innhold`() {
            // Arrange
            val opprinnelig = lagDeltaker()
            val deltaker = opprinnelig.copy(
                gjennomforing = opprinnelig.gjennomforing.copy(
                    tiltakstype = opprinnelig.gjennomforing.tiltakstype.copy(innhold = null),
                ),
            )

            // Act
            val resultat = lagDeltakerUpdateDbo(deltaker, null, null, "Deltakelse på enkeltplass", null)

            // Assert
            resultat.deltakelsesinnhold shouldBe Deltakelsesinnhold(
                ledetekst = null,
                innhold = listOf(Innhold.createFritekstInnhold("Deltakelse på enkeltplass")),
            )
        }
    }
}
