package no.nav.amt.lib.ktor.clients.arrangor

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import no.nav.amt.lib.testing.utils.ClientTestUtils.createMockHttpClient
import no.nav.amt.lib.testing.utils.ClientTestUtils.mockAzureAdClient
import no.nav.amt.lib.testing.utils.TestData
import no.nav.amt.lib.testing.utils.TestData.lagArrangor
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.UUID
import kotlin.reflect.KClass

class AmtArrangorClientTest {
    @Nested
    inner class HentArrangorByOrgnummer {
        val expectedUrl = "$ARRANGOR_BASE_URL/api/service/arrangor/organisasjonsnummer/$orgnrInTest"
        val expectedErrorMessage = "Kunne ikke hente arrangør med orgnummer $orgnrInTest"
        val hentArrangorLambda: suspend (AmtArrangorClient) -> ArrangorResponse =
            { client -> client.hentArrangor(orgnrInTest) }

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
                block = hentArrangorLambda,
            )
        }

        @Test
        fun `skal returnere ArrangorDto`() {
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = expectedArrangor,
                block = hentArrangorLambda,
            )
        }
    }

    @Nested
    inner class HentArrangorById {
        val expectedUrl = "$ARRANGOR_BASE_URL/api/service/arrangor/$arrangorIdInTest"
        val expectedErrorMessage = "Kunne ikke hente arrangør med id $arrangorIdInTest"
        val hentArrangorLambda: suspend (AmtArrangorClient) -> ArrangorResponse =
            { client -> client.hentArrangor(arrangorIdInTest) }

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
                block = hentArrangorLambda,
            )
        }

        @Test
        fun `skal returnere ArrangorDto`() {
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = expectedArrangor,
                block = hentArrangorLambda,
            )
        }
    }

    private companion object {
        val orgnrInTest = TestData.randomOrgnr()
        val arrangorIdInTest: UUID = UUID.randomUUID()
        const val ARRANGOR_BASE_URL = "http://amt-arrangor"

        val overordnetArrangor = lagArrangor()
        val arrangor = lagArrangor(overordnetArrangorId = overordnetArrangor.id)
        val expectedArrangor =
            ArrangorResponse(arrangor.id, arrangor.navn, arrangor.organisasjonsnummer, overordnetArrangor)

        fun runFailureTest(
            exceptionType: KClass<out Throwable>,
            statusCode: HttpStatusCode,
            expectedUrl: String,
            expectedError: String,
            block: suspend (AmtArrangorClient) -> Any,
        ) = runTest {
            // Arrange
            val arrangorClient = createArrangorClient(
                expectedUrl = expectedUrl,
                statusCode = statusCode,
            )

            // Act
            val thrown = shouldThrow<Throwable> {
                block(arrangorClient)
            }

            // Assert
            thrown shouldBeInstanceOf exceptionType
            thrown.message shouldStartWith expectedError
        }

        fun runHappyPathTest(
            expectedUrl: String,
            expectedResponse: ArrangorResponse,
            block: suspend (AmtArrangorClient) -> ArrangorResponse,
        ) = runTest {
            // Arrange
            val arrangorClient = createArrangorClient(
                expectedUrl = expectedUrl,
                statusCode = HttpStatusCode.OK,
                responseBody = expectedResponse,
            )

            // Act
            val response = block(arrangorClient)

            // Assert
            response shouldBe expectedResponse
        }

        fun createArrangorClient(
            expectedUrl: String,
            statusCode: HttpStatusCode = HttpStatusCode.OK,
            responseBody: ArrangorResponse? = null,
        ) = AmtArrangorClient(
            baseUrl = ARRANGOR_BASE_URL,
            scope = "scope",
            httpClient = createMockHttpClient(expectedUrl, responseBody, statusCode),
            azureAdTokenClient = mockAzureAdClient(),
        )
    }
}
