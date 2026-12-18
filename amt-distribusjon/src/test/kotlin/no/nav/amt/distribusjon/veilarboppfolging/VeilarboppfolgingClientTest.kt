package no.nav.amt.distribusjon.veilarboppfolging

import com.github.benmanes.caffeine.cache.Cache
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import no.nav.amt.distribusjon.testEnvironment
import no.nav.amt.lib.testing.utils.ClientTestUtils.createMockHttpClient
import no.nav.amt.lib.testing.utils.ClientTestUtils.mockAzureAdClient
import no.nav.amt.lib.testing.utils.CountingCache
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.util.UUID

class VeilarboppfolgingClientTest {
    @Nested
    inner class OpprettEllerHentSakTests {
        @Test
        fun `skal returnere sak når opprettEllerHentSak kalles med gyldig respons`() = runTest {
            val expectedSak = Sak(oppfolgingsperiodeId, sakId = 42, fagsaksystem = "~fagsaksystem~")

            val sut = createVeilarboppfolgingClient(
                expectedUrl = opprettEllerHentSakUrl,
                responseBody = expectedSak,
            )

            val actualSak = sut.opprettEllerHentSak(oppfolgingsperiodeId)

            actualSak shouldBe expectedSak
        }

        @Test
        fun `skal kaste feil når opprettEllerHentSak returnerer feilkode`() = runTest {
            val sut = createVeilarboppfolgingClient(
                expectedUrl = opprettEllerHentSakUrl,
                statusCode = HttpStatusCode.BadRequest,
                responseBody = null,
            )

            val thrown = shouldThrow<IllegalStateException> {
                sut.opprettEllerHentSak(oppfolgingsperiodeId)
            }

            thrown.message shouldStartWith "Kunne ikke hente sak fra veilarboppfolging for oppfolgingsperiode $oppfolgingsperiodeId"
        }
    }

    @Nested
    inner class ErUnderManuellOppfolgingTests {
        @Test
        fun `skal returnere true når bruker er under manuell oppfølging`() = runTest {
            val sut = createVeilarboppfolgingClient(
                expectedUrl = ER_UNDER_MANUELL_OPPFOLGING_URL,
                responseBody = ManuellV2Response(true),
            )

            val result = sut.erUnderManuellOppfolging("~personident~")

            result shouldBe true
        }

        @Test
        fun `skal returnere false når bruker ikke er under manuell oppfølging`() = runTest {
            val sut = createVeilarboppfolgingClient(
                expectedUrl = ER_UNDER_MANUELL_OPPFOLGING_URL,
                responseBody = ManuellV2Response(false),
            )

            val result = sut.erUnderManuellOppfolging("~personident~")

            result shouldBe false
        }

        @Test
        fun `skal bruke cache ved andre kall til erUnderManuellOppfolging`() = runTest {
            val countingCache = CountingCache<String, Boolean>()

            val sut = createVeilarboppfolgingClient(
                expectedUrl = ER_UNDER_MANUELL_OPPFOLGING_URL,
                responseBody = ManuellV2Response(false),
                cache = countingCache,
            )

            sut.erUnderManuellOppfolging("~personident~")
            sut.erUnderManuellOppfolging("~personident~")

            countingCache.putCount shouldBe 1
        }

        @Test
        fun `skal hente fersk status selv om cache inneholder verdi`() = runTest {
            val countingCache = CountingCache<String, Boolean>().apply {
                put("~personident~", true)
            }
            val sut = createVeilarboppfolgingClient(
                expectedUrl = ER_UNDER_MANUELL_OPPFOLGING_URL,
                responseBody = ManuellV2Response(false),
                cache = countingCache,
            )

            val resultat = sut.erUnderManuellOppfolging(
                personident = "~personident~",
                fresh = true,
            )

            resultat shouldBe false
            countingCache.putCount shouldBe 2
        }

        @Test
        fun `skal kaste feil når erUnderManuellOppfolging returnerer feilkode`() = runTest {
            val sut = createVeilarboppfolgingClient(
                expectedUrl = ER_UNDER_MANUELL_OPPFOLGING_URL,
                responseBody = null,
                statusCode = HttpStatusCode.BadRequest,
            )

            val thrown = shouldThrow<IllegalStateException> {
                sut.erUnderManuellOppfolging("~personident~")
            }

            thrown.message shouldStartWith "Kunne ikke hente manuell oppfølging fra veilarboppfolging"
        }
    }

    private fun <T> createVeilarboppfolgingClient(
        expectedUrl: String,
        statusCode: HttpStatusCode = HttpStatusCode.OK,
        responseBody: T? = null,
        cache: Cache<String, Boolean>? = null,
    ): VeilarboppfolgingClient = if (cache != null) {
        VeilarboppfolgingClient(
            httpClient = createMockHttpClient(expectedUrl, responseBody, statusCode),
            azureAdTokenClient = mockAzureAdClient(),
            environment = testEnvironment,
            manuellOppfolgingCache = cache,
        )
    } else {
        VeilarboppfolgingClient(
            httpClient = createMockHttpClient(expectedUrl, responseBody, statusCode),
            azureAdTokenClient = mockAzureAdClient(),
            environment = testEnvironment,
        )
    }

    companion object {
        val oppfolgingsperiodeId: UUID = UUID.randomUUID()
        val opprettEllerHentSakUrl = "http://veilarboppfolging/veilarboppfolging/api/v3/sak/$oppfolgingsperiodeId"
        const val ER_UNDER_MANUELL_OPPFOLGING_URL = "http://veilarboppfolging/veilarboppfolging/api/v3/hent-manuell"
    }
}
