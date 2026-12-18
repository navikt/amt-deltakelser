package no.nav.amt.lib.ktor.clients.distribusjon

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.jackson3.jackson
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.test.runTest
import no.nav.amt.internapi.distribusjon.DigitalBrukerResponse
import no.nav.amt.lib.testing.utils.ClientTestUtils.createMockHttpClient
import no.nav.amt.lib.testing.utils.ClientTestUtils.mockAzureAdClient
import no.nav.amt.lib.utils.objectMapper
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KClass

class AmtDistribusjonClientTest {
    @ParameterizedTest
    @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
    fun `skal kaste riktig exception ved feilrespons`(testCase: Pair<HttpStatusCode, KClass<out Throwable>>) {
        val (statusCode, expectedExceptionType) = testCase

        val digitalBrukerLambda: suspend (AmtDistribusjonClient) -> Boolean =
            { client -> client.digitalBruker("~personident~") }

        runFailureTest(
            exceptionType = expectedExceptionType,
            statusCode = statusCode,
            digitalBrukerLambda,
        )
    }

    @Test
    fun `digitalBruker skal returnere true`() = runTest {
        val distribusjonClient = createAmtDistribusjonClient(responseBody = DigitalBrukerResponse(erDigital = true))
        val erDigitalBruker = distribusjonClient.digitalBruker("~personident~")
        erDigitalBruker shouldBe true
    }

    @Test
    fun `digitalBruker skal returnere false`() = runTest {
        val distribusjonClient = createAmtDistribusjonClient(responseBody = DigitalBrukerResponse(erDigital = false))
        val erDigitalBruker = distribusjonClient.digitalBruker("~personident~")
        erDigitalBruker shouldBe false
    }

    @Test
    fun `digitalBruker henter status på nytt ved hvert kall`() = runTest {
        val requestCount = AtomicInteger()
        val httpClient = HttpClient(MockEngine) {
            install(ContentNegotiation) { jackson { findAndAddModules() } }
            engine {
                addHandler { request ->
                    request.url.toString() shouldBe EXPECTED_URL
                    val erDigital = requestCount.getAndIncrement() > 0
                    respond(
                        content = ByteReadChannel(objectMapper.writeValueAsBytes(DigitalBrukerResponse(erDigital))),
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            }
        }
        val distribusjonClient = AmtDistribusjonClient(
            baseUrl = DISTRIBUSJON_BASE_URL,
            scope = "scope",
            httpClient = httpClient,
            azureAdTokenClient = mockAzureAdClient(),
        )

        distribusjonClient.digitalBruker("~personident~") shouldBe false
        distribusjonClient.digitalBruker("~personident~") shouldBe true
        requestCount.get() shouldBe 2
    }

    companion object {
        private fun runFailureTest(
            exceptionType: KClass<out Throwable>,
            statusCode: HttpStatusCode,
            block: suspend (AmtDistribusjonClient) -> Any,
        ) {
            val thrown = Assertions.assertThrows(exceptionType.java) {
                runTest {
                    block(createAmtDistribusjonClient(statusCode))
                }
            }
            thrown.message shouldStartWith "Kunne ikke hente om bruker er digital fra amt-distribusjon."
        }

        private fun createAmtDistribusjonClient(
            statusCode: HttpStatusCode = HttpStatusCode.OK,
            responseBody: DigitalBrukerResponse? = null,
        ) = AmtDistribusjonClient(
            baseUrl = DISTRIBUSJON_BASE_URL,
            scope = "scope",
            httpClient = createMockHttpClient(EXPECTED_URL, responseBody, statusCode),
            azureAdTokenClient = mockAzureAdClient(),
        )

        private const val DISTRIBUSJON_BASE_URL = "http://amt-distribusjon"
        private const val EXPECTED_URL = "$DISTRIBUSJON_BASE_URL/digital"
    }
}
