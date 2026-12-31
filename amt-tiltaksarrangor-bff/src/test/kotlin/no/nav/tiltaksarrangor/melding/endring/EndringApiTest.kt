package no.nav.tiltaksarrangor.melding.endring

import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import no.nav.tiltaksarrangor.IntegrationTestBase
import no.nav.tiltaksarrangor.melding.endring.request.LeggTilOppstartsdatoRequest
import no.nav.tiltaksarrangor.model.Deltaker
import no.nav.tiltaksarrangor.testutils.DeltakerContext
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import tools.jackson.module.kotlin.readValue
import java.time.LocalDate
import java.util.UUID

@AutoConfigureMockMvc
class EndringApiTest(
    private val mockMvc: MockMvc,
) : IntegrationTestBase() {
    private val leggTilOppstartsdatoRequest = LeggTilOppstartsdatoRequest(LocalDate.now(), LocalDate.now().plusMonths(3))

    @Test
    fun `skal teste token autentisering`() {
        val deltakerId = UUID.randomUUID()
        mockMvc
            .post("/tiltaksarrangor/deltaker/$deltakerId/endring/legg-til-oppstartsdato") {
                contentType = MediaType.APPLICATION_JSON
                content = objectMapper.writeValueAsString(leggTilOppstartsdatoRequest)
            }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `endring - har ikke tilgang til deltakerliste - skal returnere 403`() {
        with(DeltakerContext(applicationContext)) {
            setKoordinatorDeltakerliste(UUID.randomUUID())

            mockMvc
                .post("/tiltaksarrangor/deltaker/${deltaker.id}/endring/legg-til-oppstartsdato") {
                    contentType = MediaType.APPLICATION_JSON
                    content = objectMapper.writeValueAsString(leggTilOppstartsdatoRequest)
                    header(HttpHeaders.AUTHORIZATION, "Bearer ${getTokenxToken(fnr = koordinator.personIdent)}")
                }.andExpect { status { isForbidden() } }
        }
    }

    @Test
    fun `endring - deltaker adressebeskyttet, ansatt er ikke veileder - skal returnere 403`() {
        with(DeltakerContext(applicationContext)) {
            setDeltakerAdressebeskyttet()

            mockMvc
                .post("/tiltaksarrangor/deltaker/${deltaker.id}/endring/legg-til-oppstartsdato") {
                    contentType = MediaType.APPLICATION_JSON
                    content = objectMapper.writeValueAsString(leggTilOppstartsdatoRequest)
                    header(HttpHeaders.AUTHORIZATION, "Bearer ${getTokenxToken(fnr = koordinator.personIdent)}")
                }.andExpect { status { isForbidden() } }
        }
    }

    @Test
    fun `endring - deltaker skjult - skal returnere 400`() {
        with(DeltakerContext(applicationContext)) {
            setDeltakerSkjult()

            mockMvc
                .post("/tiltaksarrangor/deltaker/${deltaker.id}/endring/legg-til-oppstartsdato") {
                    contentType = MediaType.APPLICATION_JSON
                    content = objectMapper.writeValueAsString(leggTilOppstartsdatoRequest)
                    header(HttpHeaders.AUTHORIZATION, "Bearer ${getTokenxToken(fnr = koordinator.personIdent)}")
                }.andExpect { status { isBadRequest() } }
        }
    }

    @Test
    @DisplayName("POST /tiltaksarrangor/deltaker/{deltakerId}/endring/legg-til-oppstartsdato - ugyldig json")
    fun `endring - ugyldig json - returnerer sanitert 400-feil`() {
        val response = mockMvc
            .post("/tiltaksarrangor/deltaker/${UUID.randomUUID()}/endring/legg-til-oppstartsdato") {
                contentType = MediaType.APPLICATION_JSON
                content = "{"
                header(HttpHeaders.AUTHORIZATION, "Bearer ${getTokenxToken(fnr = "12345678910")}")
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.title") { value("Bad Request") }
                jsonPath("$.detail") { value("Forespørselen inneholder ugyldige data") }
                jsonPath("$.stacktrace") { doesNotHaveJsonPath() }
            }.andReturn()

        response.response.contentType.shouldNotBeNull()
        response.response.contentType.shouldStartWith("application/problem+json")

        response.response.contentAsString.shouldContain("\"status\":400")
        response.response.contentAsString.shouldNotContain("JSON parse error")
        response.response.contentAsString.shouldNotContain("Unexpected end-of-input")
        response.response.contentAsString.shouldNotContain("stacktrace")
    }

    @Test
    @DisplayName("PUT /tiltaksarrangor/deltaker/{deltakerId}/endring/legg-til-oppstartsdato - ugyldig metode")
    fun `endring - ugyldig metode - returnerer sanitert 405 med allow-header`() {
        val response = mockMvc
            .put("/tiltaksarrangor/deltaker/${UUID.randomUUID()}/endring/legg-til-oppstartsdato") {
                contentType = MediaType.APPLICATION_JSON
                content = objectMapper.writeValueAsString(leggTilOppstartsdatoRequest)
                header(HttpHeaders.AUTHORIZATION, "Bearer ${getTokenxToken(fnr = "12345678910")}")
            }.andExpect {
                status { isMethodNotAllowed() }
                jsonPath("$.title") { value("Method Not Allowed") }
                jsonPath("$.detail") { value("Forespørselen kunne ikke behandles") }
                jsonPath("$.stacktrace") { doesNotHaveJsonPath() }
            }.andReturn()

        val allowHeader = response.response.getHeader(HttpHeaders.ALLOW)
        allowHeader.shouldNotBeNull()
        allowHeader.shouldContain("POST")

        response.response.contentType.shouldNotBeNull()
        response.response.contentType.shouldStartWith("application/problem+json")
        response.response.contentAsString.shouldNotContain("HttpRequestMethodNotSupportedException")
        response.response.contentAsString.shouldNotContain("stacktrace")
    }

    @Test
    fun `startdato - ny endring - skal returnere 200 og riktig response`() {
        with(DeltakerContext(applicationContext)) {
            setVenterPaOppstart()

            val response = mockMvc
                .post("/tiltaksarrangor/deltaker/${deltaker.id}/endring/legg-til-oppstartsdato") {
                    contentType = MediaType.APPLICATION_JSON
                    content = objectMapper.writeValueAsString(leggTilOppstartsdatoRequest)
                    header(HttpHeaders.AUTHORIZATION, "Bearer ${getTokenxToken(fnr = koordinator.personIdent)}")
                }.andExpect { status { isOk() } }
                .andReturn()
                .response

            val responseBody = objectMapper.readValue<Deltaker>(response.contentAsString)

            responseBody.startDato shouldBe leggTilOppstartsdatoRequest.startdato
            responseBody.sluttDato shouldBe leggTilOppstartsdatoRequest.sluttdato
        }
    }
}
