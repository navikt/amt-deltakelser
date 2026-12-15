package no.nav.amt.deltaker.bff.veileder.api.request

import io.kotest.assertions.throwables.shouldNotThrow
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.string.shouldContain
import no.nav.amt.deltaker.bff.utils.TestData
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import org.junit.jupiter.api.Test

class ReaktiverDeltakelseRequestTest {
    private val request = ReaktiverDeltakelseRequest(begrunnelse = "begrunnelse")

    @Test
    fun `valider - enkeltplass - skal kaste exception`() {
        // Arrange
        val deltaker = TestData.lagDeltakerModel(
            gjennomforingResponse = TestData.lagGjennomforingResponse().copy(type = GjennomforingType.Enkeltplass),
            status = TestData.lagDeltakerStatus(DeltakerStatus.Type.IKKE_AKTUELL),
        )

        // Act
        val exception = shouldThrow<IllegalArgumentException> {
            request.valider(deltaker)
        }

        // Assert
        exception.message shouldContain "Det er ikke tillatt å reaktivere enkeltplass deltaker ${deltaker.id}."
    }

    @Test
    fun `valider - gruppe - skal ikke kaste exception`() {
        // Arrange
        val deltaker = TestData.lagDeltakerModel(
            gjennomforingResponse = TestData.lagGjennomforingResponse().copy(type = GjennomforingType.Gruppe),
            status = TestData.lagDeltakerStatus(DeltakerStatus.Type.IKKE_AKTUELL),
        )

        // Act & Assert
        shouldNotThrow<IllegalArgumentException> {
            request.valider(deltaker)
        }
    }
}
