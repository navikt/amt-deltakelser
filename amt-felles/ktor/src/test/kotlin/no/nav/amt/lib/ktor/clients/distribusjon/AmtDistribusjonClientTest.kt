package no.nav.amt.lib.ktor.clients.distribusjon

import com.github.benmanes.caffeine.cache.Cache
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import no.nav.amt.internapi.distribusjon.DigitalBrukerResponse
import no.nav.amt.lib.testing.utils.ClientTestUtils.createMockHttpClient
import no.nav.amt.lib.testing.utils.ClientTestUtils.mockAzureAdClient
import no.nav.amt.lib.testing.utils.CountingCache
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import kotlin.reflect.KClass

class AmtDistribusjonClientTest {
    @ParameterizedTest
    @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
    fun `skal kaste riktig exception ved feilrespons`(
        statusCode: HttpStatusCode,
        expectedExceptionType: KClass<out Throwable>,
    ) {
        val digitalBrukerLambda: suspend (AmtDistribusjonClient) -> Boolean =
            { client -> client.digitalBruker("~personident~") }

        runFailureTest(
            exceptionType = expectedExceptionType,
            statusCode = statusCode,
            block = digitalBrukerLambda,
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
    fun `skal bruke cache ved andre kall til digitalBruker`() = runTest {
        val countingCache = CountingCache<String, Boolean>()

        val distribusjonClient = createAmtDistribusjonClient(
            responseBody = DigitalBrukerResponse(erDigital = false),
            cache = countingCache,
        )

        distribusjonClient.digitalBruker("~personident~")
        distribusjonClient.digitalBruker("~personident~")

        countingCache.putCount shouldBe 1
    }

    private companion object {
        fun runFailureTest(
            exceptionType: KClass<out Throwable>,
            statusCode: HttpStatusCode,
            block: suspend (AmtDistribusjonClient) -> Any,
        ) = runTest {
            // Arrange
            val amtDistribusjonClient = createAmtDistribusjonClient(statusCode)

            // Act
            val thrown = shouldThrow<Throwable> {
                block(amtDistribusjonClient)
            }

            // Assert
            thrown shouldBeInstanceOf exceptionType
            thrown.message shouldStartWith "Kunne ikke hente om bruker er digital fra amt-distribusjon."
        }

        fun createAmtDistribusjonClient(
            statusCode: HttpStatusCode = HttpStatusCode.OK,
            responseBody: DigitalBrukerResponse? = null,
            cache: Cache<String, Boolean>? = null,
        ) = if (cache == null) {
            AmtDistribusjonClient(
                baseUrl = DISTRIBUSJON_BASE_URL,
                scope = "scope",
                httpClient = createMockHttpClient(EXPECTED_URL, responseBody, statusCode),
                azureAdTokenClient = mockAzureAdClient(),
            )
        } else {
            AmtDistribusjonClient(
                baseUrl = DISTRIBUSJON_BASE_URL,
                scope = "scope",
                httpClient = createMockHttpClient(EXPECTED_URL, responseBody, statusCode),
                azureAdTokenClient = mockAzureAdClient(),
                digitalBrukerCache = cache,
            )
        }

        const val DISTRIBUSJON_BASE_URL = "http://amt-distribusjon"
        const val EXPECTED_URL = "$DISTRIBUSJON_BASE_URL/digital"
    }
}
