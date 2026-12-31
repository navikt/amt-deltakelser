package no.nav.tiltaksarrangor.api

import jakarta.servlet.http.HttpServletRequest
import no.nav.amt.lib.spring.boot.client.exception.RetryableUpstreamServiceException
import no.nav.amt.lib.spring.boot.client.exception.UpstreamServiceException
import no.nav.tiltaksarrangor.model.exceptions.SkjultDeltakerException
import no.nav.tiltaksarrangor.model.exceptions.UnauthorizedException
import no.nav.tiltaksarrangor.model.exceptions.ValidationException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler

@RestControllerAdvice
class GlobalExceptionHandler(
    @Value($$"${rest.include-stacktrace}") private val includeStacktrace: Boolean,
) : ResponseEntityExceptionHandler() {
    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(ValidationException::class, SkjultDeltakerException::class)
    fun handleBadRequest(ex: Exception): ProblemDetail = createProblemDetail(
        status = HttpStatus.BAD_REQUEST,
        detail = detailForStatus(HttpStatus.BAD_REQUEST),
        exception = ex,
    )

    @ExceptionHandler(AuthenticationException::class)
    fun handleUnauthorized(ex: AuthenticationException): ProblemDetail = createProblemDetail(
        status = HttpStatus.UNAUTHORIZED,
        detail = detailForStatus(HttpStatus.UNAUTHORIZED),
        exception = ex,
    )

    @ExceptionHandler(AccessDeniedException::class, UnauthorizedException::class)
    fun handleForbidden(ex: Exception): ProblemDetail = createProblemDetail(
        status = HttpStatus.FORBIDDEN,
        detail = detailForStatus(HttpStatus.FORBIDDEN),
        exception = ex,
    )

    @ExceptionHandler(RetryableUpstreamServiceException::class)
    fun handleRetryableUpstream(ex: RetryableUpstreamServiceException): ProblemDetail = createProblemDetail(
        status = HttpStatus.SERVICE_UNAVAILABLE,
        detail = detailForStatus(HttpStatus.SERVICE_UNAVAILABLE),
        exception = ex,
    )

    @ExceptionHandler(UpstreamServiceException::class)
    fun handleUpstream(ex: UpstreamServiceException): ProblemDetail = createProblemDetail(
        status = HttpStatus.BAD_GATEWAY,
        detail = detailForStatus(HttpStatus.BAD_GATEWAY),
        exception = ex,
    )

    @ExceptionHandler(NoSuchElementException::class)
    fun handleNotFound(ex: NoSuchElementException): ProblemDetail = createProblemDetail(
        status = HttpStatus.NOT_FOUND,
        detail = detailForStatus(HttpStatus.NOT_FOUND),
        exception = ex,
    )

    @ExceptionHandler(IllegalStateException::class)
    fun handleIllegalState(ex: IllegalStateException): ProblemDetail = createProblemDetail(
        status = HttpStatus.INTERNAL_SERVER_ERROR,
        detail = detailForStatus(HttpStatus.INTERNAL_SERVER_ERROR),
        exception = ex,
    )

    @ExceptionHandler(Exception::class)
    fun handleUnexpected(
        ex: Exception,
        request: HttpServletRequest,
    ): ProblemDetail {
        log.error("Internal server error - ${ex.message} - ${request.method}: ${request.requestURI}", ex)
        return createProblemDetail(
            status = HttpStatus.INTERNAL_SERVER_ERROR,
            detail = detailForStatus(HttpStatus.INTERNAL_SERVER_ERROR),
            exception = ex,
        )
    }

    override fun handleExceptionInternal(
        ex: Exception,
        body: Any?,
        headers: HttpHeaders,
        statusCode: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any>? {
        val sanitizedBody = createProblemDetail(
            status = statusCode,
            detail = detailForStatus(statusCode),
            exception = ex,
        )

        return super.handleExceptionInternal(
            ex,
            sanitizedBody,
            headers,
            statusCode,
            request,
        )
    }

    private fun createProblemDetail(
        status: HttpStatusCode,
        detail: String,
        exception: Throwable,
    ): ProblemDetail {
        if (status.is4xxClientError) {
            log.warn("Noe er feil med request: ${exception.message}, statuskode ${status.value()}", exception)
        } else {
            log.error("Noe gikk galt: ${exception.message}, statuskode ${status.value()}", exception)
        }
        return ProblemDetail
            .forStatusAndDetail(status, detail)
            .apply {
                title = HttpStatus
                    .resolve(status.value())
                    ?.reasonPhrase
                    ?: "HTTP-feil"

                if (includeStacktrace) {
                    setProperty("stacktrace", exception.stackTraceToString())
                }
            }
    }

    private fun detailForStatus(status: HttpStatusCode): String = when (status.value()) {
        HttpStatus.BAD_REQUEST.value() -> "Forespørselen inneholder ugyldige data"
        HttpStatus.UNAUTHORIZED.value() -> "Ikke autentisert"
        HttpStatus.FORBIDDEN.value() -> "Ikke tilgang"
        HttpStatus.NOT_FOUND.value() -> "Ressursen finnes ikke"
        HttpStatus.BAD_GATEWAY.value() -> "Nedstrømstjeneste svarte med feil"
        HttpStatus.SERVICE_UNAVAILABLE.value() -> "Nedstrømstjeneste er utilgjengelig"
        HttpStatus.INTERNAL_SERVER_ERROR.value() -> "En uventet feil oppstod"
        else -> "Forespørselen kunne ikke behandles"
    }
}
