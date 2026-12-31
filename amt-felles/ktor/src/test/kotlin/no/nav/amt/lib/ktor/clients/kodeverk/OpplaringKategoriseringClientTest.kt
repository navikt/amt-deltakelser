package no.nav.amt.lib.ktor.clients.kodeverk

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.testing.utils.ClientTestUtils.createMockHttpClient
import no.nav.amt.lib.testing.utils.ClientTestUtils.mockAzureAdClient
import no.nav.amt.lib.testing.utils.CountingCache
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import kotlin.reflect.KClass

class OpplaringKategoriseringClientTest {
    @Nested
    inner class HentOpplaringKategoriseringTests {
        val tiltakskodeInTest = Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING

        val hentKategoriseringLambda: suspend (OpplaringKategoriseringClient) -> OpplaringKategoriseringResponse =
            { client -> client.hentOpplaringKategorisering(tiltakskodeInTest) }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(
                exceptionType = expectedExceptionType,
                statusCode = statusCode,
                expectedUrl = KATEGORISERINGER_EXPECTED_URL,
                expectedErrorMessage = "Kunne ikke hente opplæringkategorisering for tiltakskode $tiltakskodeInTest fra Mulighetsrommet",
                block = hentKategoriseringLambda,
            )
        }

        @Test
        fun `skal returnere kategorisering`() = runTest {
            runHappyPathTest(
                expectedUrl = KATEGORISERINGER_EXPECTED_URL,
                expectedResponse = OpplaringKategoriseringResponse(
                    tiltakskode = tiltakskodeInTest,
                    alternativer = emptyList(),
                ),
                block = hentKategoriseringLambda,
            )
        }

        @Test
        fun `skal bruke cache ved andre kall til hentOpplaringKategorisering`() = runTest {
            val countingCache = CountingCache<Tiltakskode, OpplaringKategoriseringResponse>()

            val opplaringKategoriseringClient = createOpplaringKategoriseringClient(
                expectedUrl = KATEGORISERINGER_EXPECTED_URL,
                responseBody = OpplaringKategoriseringResponse(
                    tiltakskode = tiltakskodeInTest,
                    alternativer = emptyList(),
                ),
                cache = countingCache,
            )

            opplaringKategoriseringClient.hentOpplaringKategorisering(tiltakskodeInTest)
            opplaringKategoriseringClient.hentOpplaringKategorisering(tiltakskodeInTest)

            countingCache.putCount shouldBe 1
        }
    }

    @Nested
    inner class SertifiseringSok {
        val sertifiseringSokLambda: suspend (OpplaringKategoriseringClient) -> List<SertifiseringResponse> =
            { client -> client.sertifiseringSok("term") }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(
                exceptionType = expectedExceptionType,
                statusCode = statusCode,
                expectedUrl = SERTIFISERINGER_EXPECTED_URL,
                expectedErrorMessage = "Kunne ikke hente sertifiseringer fra Mulighetsrommet",
                block = sertifiseringSokLambda,
            )
        }

        @Test
        fun `sertifiseringSok skal returnere søkeresultat`() = runTest {
            val expectedResponse = listOf(
                SertifiseringResponse(konseptId = 1, label = "Sertifisering 1"),
                SertifiseringResponse(konseptId = 2, label = "Sertifisering 2"),
            )

            runHappyPathTest(
                expectedUrl = SERTIFISERINGER_EXPECTED_URL,
                expectedResponse = expectedResponse,
                block = sertifiseringSokLambda,
            )
        }
    }

    private companion object {
        const val KATEGORISERINGER_BASE_URL = "http://mulighetsrommet/"

        const val KATEGORISERINGER_EXPECTED_URL =
            "$KATEGORISERINGER_BASE_URL/api/kodeverk/opplaring/kategorisering?tiltakskode=ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING"

        const val SERTIFISERINGER_EXPECTED_URL =
            "$KATEGORISERINGER_BASE_URL/api/kodeverk/opplaring/sertifiseringer/sok?q=term"

        fun runFailureTest(
            exceptionType: KClass<out Throwable>,
            statusCode: HttpStatusCode,
            expectedUrl: String,
            expectedErrorMessage: String,
            block: suspend (OpplaringKategoriseringClient) -> Any,
        ) = runTest {
            // Arrange
            val opplaringKategoriseringClient = createOpplaringKategoriseringClient(expectedUrl, statusCode)

            // Act
            val thrown = shouldThrow<Throwable> {
                block(opplaringKategoriseringClient)
            }

            // Assert
            thrown shouldBeInstanceOf exceptionType
            thrown.message shouldStartWith expectedErrorMessage
        }

        suspend fun <T> runHappyPathTest(
            expectedUrl: String,
            expectedResponse: T,
            block: suspend (OpplaringKategoriseringClient) -> T,
        ) {
            val opplaringKategoriseringClient = createOpplaringKategoriseringClient(
                expectedUrl = expectedUrl,
                statusCode = HttpStatusCode.OK,
                responseBody = expectedResponse,
            )

            if (expectedResponse == null) {
                shouldNotThrowAny { block(opplaringKategoriseringClient) }
            } else {
                block(opplaringKategoriseringClient) shouldBe expectedResponse
            }
        }

        fun createOpplaringKategoriseringClient(
            expectedUrl: String,
            statusCode: HttpStatusCode = HttpStatusCode.OK,
            responseBody: Any? = null,
            cache: CountingCache<Tiltakskode, OpplaringKategoriseringResponse>? = null,
        ) = if (cache == null) {
            OpplaringKategoriseringClient(
                baseUrl = KATEGORISERINGER_BASE_URL,
                scope = "scope",
                httpClient = createMockHttpClient(
                    expectedUrl = expectedUrl,
                    responseBody = responseBody,
                    statusCode = statusCode,
                ),
                azureAdTokenClient = mockAzureAdClient(),
            )
        } else {
            OpplaringKategoriseringClient(
                baseUrl = KATEGORISERINGER_BASE_URL,
                scope = "scope",
                httpClient = createMockHttpClient(
                    expectedUrl = expectedUrl,
                    responseBody = responseBody,
                    statusCode = statusCode,
                ),
                azureAdTokenClient = mockAzureAdClient(),
                kategoriseringCache = cache,
            )
        }
    }
}
