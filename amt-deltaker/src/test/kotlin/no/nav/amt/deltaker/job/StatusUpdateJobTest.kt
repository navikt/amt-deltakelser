package no.nav.amt.deltaker.job

import io.kotest.matchers.shouldBe
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.ZonedDateTime

class StatusUpdateJobTest {
    @ParameterizedTest
    @CsvSource(
        "2026-12-11T00:00:00+01:00[Europe/Oslo], 2026-12-11T00:01:00+01:00[Europe/Oslo]",
        "2026-12-11T00:00:59+01:00[Europe/Oslo], 2026-12-11T00:01:00+01:00[Europe/Oslo]",
        "2026-12-11T00:01:00+01:00[Europe/Oslo], 2026-12-11T00:01:00+01:00[Europe/Oslo]",
        "2026-12-11T00:01:00.001+01:00[Europe/Oslo], 2026-12-11T01:01:00+01:00[Europe/Oslo]",
        "2026-12-11T23:59:59+01:00[Europe/Oslo], 2026-12-12T00:01:00+01:00[Europe/Oslo]",
        "2026-03-29T01:30:00+01:00[Europe/Oslo], 2026-03-29T03:01:00+02:00[Europe/Oslo]",
        "2026-10-25T02:30:00+02:00[Europe/Oslo], 2026-10-25T02:01:00+01:00[Europe/Oslo]",
    )
    fun `første kjøring er ett minutt over nærmeste ikke passerte time`(
        tidspunkt: String,
        forventetTidspunkt: String,
    ) {
        // Arrange
        val naa = ZonedDateTime.parse(tidspunkt)
        val forventet = ZonedDateTime.parse(forventetTidspunkt)

        // Act
        val nesteKjoring = StatusUpdateJob.nesteKjoring(naa)

        // Assert
        nesteKjoring shouldBe forventet
    }
}
