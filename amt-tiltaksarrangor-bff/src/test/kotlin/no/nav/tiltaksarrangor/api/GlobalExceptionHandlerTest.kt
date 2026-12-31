package no.nav.tiltaksarrangor.api

import io.kotest.matchers.shouldBe
import no.nav.amt.lib.spring.boot.client.exception.RetryableUpstreamServiceException
import no.nav.amt.lib.spring.boot.client.exception.UpstreamServiceException
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.ResourceAccessException

class GlobalExceptionHandlerTest {
    private val handler = GlobalExceptionHandler(includeStacktrace = false)

    @Test
    fun `retryable upstream error becomes 503`() {
        val exception = RetryableUpstreamServiceException(
            serviceName = "upstream",
            operation = "read",
            statusCode = null,
            cause = ResourceAccessException("connection failed"),
        )

        val response = handler.handleRetryableUpstream(exception)

        response.status shouldBe HttpStatus.SERVICE_UNAVAILABLE.value()
        response.title shouldBe "Service Unavailable"
        response.detail shouldBe "Nedstrømstjeneste er utilgjengelig"
    }

    @Test
    fun `non-retryable upstream error becomes 502`() {
        val exception = UpstreamServiceException(
            serviceName = "upstream",
            operation = "read",
            statusCode = 400,
            cause = HttpClientErrorException(HttpStatus.BAD_REQUEST),
        )

        val response = handler.handleUpstream(exception)

        response.status shouldBe HttpStatus.BAD_GATEWAY.value()
        response.title shouldBe "Bad Gateway"
        response.detail shouldBe "Nedstrømstjeneste svarte med feil"
    }

    @Test
    fun `manglende domenedata returnerer 404`() {
        val exception = NoSuchElementException("Fant ikke ressurs")

        val response = handler.handleNotFound(exception)

        response.status shouldBe HttpStatus.NOT_FOUND.value()
        response.title shouldBe "Not Found"
        response.detail shouldBe "Ressursen finnes ikke"
    }
}
