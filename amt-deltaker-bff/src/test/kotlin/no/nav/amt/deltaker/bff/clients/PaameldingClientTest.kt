package no.nav.amt.deltaker.bff.clients

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.bff.testdata.OpprettTestDeltakelseRequest
import no.nav.amt.deltaker.bff.utils.TestData
import no.nav.amt.internapi.deltaker.response.DeltakerResponse
import no.nav.amt.lib.testing.utils.ClientTestUtils.createMockHttpClient
import no.nav.amt.lib.testing.utils.ClientTestUtils.mockAzureAdClient
import no.nav.amt.lib.testing.utils.TestData.lagNavBruker
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.time.LocalDate
import java.util.UUID
import kotlin.reflect.KClass

class PaameldingClientTest {
    @Nested
    inner class OpprettKladd {
        val deltakerlisteId: UUID = UUID.randomUUID()
        val expectedUrl = "$DELTAKER_BASE_URL/kladd"
        val expectedErrorMessage = "Kunne ikke opprette kladd i amt-deltaker i deltakerliste $deltakerlisteId"
        val opprettKladdLambda: suspend (PaameldingClient) -> DeltakerResponse =
            { client -> client.opprettKladd(deltakerlisteId = deltakerlisteId, personIdent = "~personident~") }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(
                exceptionType = expectedExceptionType,
                statusCode = statusCode,
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = opprettKladdLambda,
            )
        }

        @Test
        fun `skal returnere KladdResponse`() {
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = deltakerResponseInTest,
                block = opprettKladdLambda,
            )
        }
    }

    @Nested
    inner class Utkast {
        val expectedUrl = "$DELTAKER_BASE_URL/pamelding/${deltakerInTest.id}"
        val expectedErrorMessage = "Kunne ikke oppdatere utkast i amt-deltaker for deltaker ${deltakerInTest.id}"

        val navBruker = lagNavBruker(deltakerInTest.id, navEnhetId = UUID.randomUUID())
        val deltakerListe = TestData.lagDeltakerliste()

        val opprettTestDeltakelseRequest = OpprettTestDeltakelseRequest(
            personident = navBruker.personident,
            deltakerlisteId = deltakerListe.id,
            startdato = LocalDate.now().minusDays(1),
            deltakelsesprosent = 60,
            dagerPerUke = 3,
        )
        val utkast = Testdata.lagUtkast(opprettTestDeltakelseRequest)

        val deltakerLambda: suspend (PaameldingClient) -> DeltakerResponse =
            { client -> client.utkast(deltakerInTest.id, utkast) }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(
                exceptionType = expectedExceptionType,
                statusCode = statusCode,
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = deltakerLambda,
            )
        }

        @Test
        fun `skal returnere DeltakerResponse`() {
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = deltakerResponseInTest,
                block = deltakerLambda,
            )
        }
    }

    @Nested
    inner class SlettKladd {
        val expectedUrl = "$DELTAKER_BASE_URL/kladd/${deltakerInTest.id}"
        val expectedErrorMessage = "Kunne ikke slette kladd i amt-deltaker."
        val slettKladdLambda: suspend (PaameldingClient) -> Unit = { client -> client.slettKladd(deltakerInTest.id) }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(
                exceptionType = expectedExceptionType,
                statusCode = statusCode,
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = slettKladdLambda,
            )
        }

        @Test
        fun `skal slette kladd uten feil`() {
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = null,
                block = slettKladdLambda,
            )
        }
    }

    @Nested
    inner class AvbrytUtkast {
        val expectedUrl = "$DELTAKER_BASE_URL/pamelding/${deltakerInTest.id}/avbryt"
        val expectedErrorMessage = "Kunne ikke avbryte utkast i amt-deltaker for deltaker ${deltakerInTest.id}"
        val avbrytUtkastLambda: suspend (PaameldingClient) -> Unit =
            { client ->
                client.avbrytUtkast(
                    deltakerId = deltakerInTest.id,
                    avbruttAv = "~avbruttAv~",
                    avbruttAvEnhet = "~avbruttAvEnhet~",
                )
            }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(
                exceptionType = expectedExceptionType,
                statusCode = statusCode,
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = avbrytUtkastLambda,
            )
        }

        @Test
        fun `skal avbryte utkast uten feil`() {
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = null,
                block = avbrytUtkastLambda,
            )
        }
    }

    @Nested
    inner class InnbyggerGodkjennUtkast {
        val expectedUrl = "$DELTAKER_BASE_URL/pamelding/${deltakerInTest.id}/innbygger/godkjenn-utkast"
        val expectedErrorMessage = "Kunne ikke fatte vedtak i amt-deltaker for deltaker ${deltakerInTest.id}"
        val innbyggerGodkjennUtkastLambda: suspend (PaameldingClient) -> DeltakerResponse =
            { client -> client.innbyggerGodkjennUtkast(deltakerInTest.id) }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(
                exceptionType = expectedExceptionType,
                statusCode = statusCode,
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = innbyggerGodkjennUtkastLambda,
            )
        }

        @Test
        fun `skal returnere UtkastResponse`() {
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = deltakerResponseInTest,
                block = innbyggerGodkjennUtkastLambda,
            )
        }
    }

    private companion object {
        const val DELTAKER_BASE_URL = "http://amt-deltaker"
        val deltakerInTest = TestData.lagDeltakerOld()
        val deltakerResponseInTest = TestData.lagDeltakerResponse(deltakerInTest)

        fun runFailureTest(
            exceptionType: KClass<out Throwable>,
            statusCode: HttpStatusCode,
            expectedUrl: String,
            expectedError: String,
            block: suspend (PaameldingClient) -> Any,
        ) = runTest {
            // Arrange
            val paameldingClient = createPaameldingClient(expectedUrl, statusCode)

            // Act
            val thrown = shouldThrow<Throwable> {
                block(paameldingClient)
            }

            // Assert
            thrown shouldBeInstanceOf exceptionType
            thrown.message shouldStartWith expectedError
        }

        fun <T> runHappyPathTest(
            expectedUrl: String,
            expectedResponse: T,
            block: suspend (PaameldingClient) -> T,
        ) = runTest {
            // Arrange
            val deltakerClient = createPaameldingClient(expectedUrl, HttpStatusCode.OK, expectedResponse)

            // Act
            val response = block(deltakerClient)

            // Assert
            if (expectedResponse != null) {
                response shouldBe expectedResponse
            }
        }

        fun createPaameldingClient(
            expectedUrl: String,
            statusCode: HttpStatusCode = HttpStatusCode.OK,
            responseBody: Any? = null,
        ) = PaameldingClient(
            baseUrl = DELTAKER_BASE_URL,
            scope = "scope",
            httpClient = createMockHttpClient(expectedUrl, responseBody, statusCode),
            azureAdTokenClient = mockAzureAdClient(),
        )
    }
}
