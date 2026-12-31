package no.nav.amt.deltaker.bff.clients

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.bff.clients.arrangorsok.ArrangorsokClient
import no.nav.amt.deltaker.bff.clients.arrangorsok.EnhetResponse
import no.nav.amt.lib.testing.utils.ClientTestUtils.createMockHttpClient
import no.nav.amt.lib.testing.utils.ClientTestUtils.mockAzureAdClient
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import kotlin.reflect.KClass

class ArrangorsokClientTest {
    @Nested
    inner class UnderenhetSokTests {
        val underenhetSokLambda: suspend (ArrangorsokClient) -> List<EnhetResponse> =
            { client ->
                client.underenhetSok(term = "term with space")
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
                block = underenhetSokLambda,
            )
        }

        @Test
        fun `skal returnere underenheter`() {
            runHappyPathTest(
                expectedResponse = listOf(
                    EnhetResponse(
                        organisasjonsnummer = "987654321",
                        navn = "Firma AS",
                        overordnetEnhet = "987654321",
                    ),
                ),
                block = underenhetSokLambda,
            )
        }

        @Test
        fun `skal formatere navn til title case`() = runTest {
            val raNavnFraValp = listOf(
                EnhetResponse(
                    organisasjonsnummer = "987654321",
                    navn = "FIRMA AS",
                    overordnetEnhet = "987654321",
                ),
            )

            val arrangorsokClient = createArrangorsokClient(
                expectedUrl = EXPECTED_UNDERENHET_SOK_URL,
                statusCode = HttpStatusCode.OK,
                responseBody = raNavnFraValp,
            )

            val underenheter = underenhetSokLambda(arrangorsokClient)

            underenheter shouldBe listOf(
                EnhetResponse(
                    organisasjonsnummer = "987654321",
                    navn = "Firma AS",
                    overordnetEnhet = "987654321",
                ),
            )
        }
    }

    private companion object {
        const val ARRANGORSOK_BASE_URL = "http://arrangorsok"
        const val EXPECTED_UNDERENHET_SOK_URL = "$ARRANGORSOK_BASE_URL/api/v1/virksomhet/underenhet?sok=term+with+space"

        fun runFailureTest(
            exceptionType: KClass<out Throwable>,
            statusCode: HttpStatusCode,
            block: suspend (ArrangorsokClient) -> Any,
        ) = runTest {
            // Arrange
            val arrangorsokClient = createArrangorsokClient(EXPECTED_UNDERENHET_SOK_URL, statusCode)

            // Act
            val thrown = shouldThrow<Throwable> {
                block(arrangorsokClient)
            }

            // Assert
            thrown shouldBeInstanceOf exceptionType
            thrown.message shouldStartWith "Kunne ikke hente underenheter fra Mulighetsrommet"
        }

        fun <T> runHappyPathTest(
            expectedResponse: T,
            block: suspend (ArrangorsokClient) -> T,
        ) = runTest {
            // Arrange
            val arrangorsokClient = createArrangorsokClient(
                expectedUrl = EXPECTED_UNDERENHET_SOK_URL,
                statusCode = HttpStatusCode.OK,
                responseBody = expectedResponse,
            )

            // Act
            val response = block(arrangorsokClient)

            // Assert
            if (expectedResponse != null) {
                response shouldBe expectedResponse
            }
        }

        fun createArrangorsokClient(
            expectedUrl: String,
            statusCode: HttpStatusCode = HttpStatusCode.OK,
            responseBody: Any? = null,
        ) = ArrangorsokClient(
            baseUrl = ARRANGORSOK_BASE_URL,
            scope = "scope",
            httpClient = createMockHttpClient(
                expectedUrl = expectedUrl,
                responseBody = responseBody,
                statusCode = statusCode,
            ),
            azureAdTokenClient = mockAzureAdClient(),
        )
    }
}
