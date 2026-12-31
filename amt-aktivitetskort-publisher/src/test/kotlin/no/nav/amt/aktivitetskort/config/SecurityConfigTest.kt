package no.nav.amt.aktivitetskort.config

import jakarta.servlet.DispatcherType
import jakarta.servlet.RequestDispatcher
import no.nav.amt.aktivitetskort.IntegrationTestBase
import org.junit.jupiter.api.Test
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

@AutoConfigureMockMvc
class SecurityConfigTest(
    private val mockMvc: MockMvc,
) : IntegrationTestBase() {
    @Test
    fun `internt kall uten token bevarer 404-responsen etter error-dispatch`() {
        val path = "/internal/security-config-test"

        mockMvc
            .get("/error") {
                with { request ->
                    request.dispatcherType = DispatcherType.ERROR
                    request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 404)
                    request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, path)
                    request
                }
            }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `vanlig kall til error uten token krever autentisering`() {
        mockMvc
            .get("/error")
            .andExpect { status { isForbidden() } }
    }
}
