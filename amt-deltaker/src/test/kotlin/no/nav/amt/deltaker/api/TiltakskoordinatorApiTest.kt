package no.nav.amt.deltaker.api

import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import no.nav.amt.deltaker.api.response.DeltakerResponseBuilder
import no.nav.amt.deltaker.api.response.TiltakskoordinatorResponseBuilder
import no.nav.amt.deltaker.api.tiltakskoordinator.DeltakerOppdateringResult
import no.nav.amt.deltaker.navtiltakskoordinator.TiltakskoordinatorService
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.service.DeltakerHistorikkService
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorService
import no.nav.amt.deltaker.utils.IntegrationTestBase
import no.nav.amt.deltaker.utils.data.TestData
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.internapi.deltaker.response.GjennomforingResponse
import no.nav.amt.internapi.deltaker.response.PaginatedResult
import no.nav.amt.internapi.deltaker.response.VisningsnavnResponse
import no.nav.amt.internapi.tiltakskoordinator.request.DeltakereRequest
import no.nav.amt.internapi.tiltakskoordinator.request.GiAvslagRequest
import no.nav.amt.internapi.tiltakskoordinator.request.TiltaksKoordinatorDeltakerlisteRequest
import no.nav.amt.internapi.tiltakskoordinator.response.DeltakerOppdateringResponse
import no.nav.amt.internapi.tiltakskoordinator.response.DeltakerlisteFilterCountsResponse
import no.nav.amt.internapi.tiltakskoordinator.response.TiltakskoordinatorDeltakerIListeResponse
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.tiltakskoordinator.EndringFraTiltakskoordinator
import no.nav.amt.lib.models.tiltakskoordinator.requests.DelMedArrangorRequest
import no.nav.amt.lib.utils.objectMapper
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.util.UUID

class TiltakskoordinatorApiTest : IntegrationTestBase() {
    override val tiltakskoordinatorService = mockk<TiltakskoordinatorService>()
    override val deltakerHistorikkService = mockk<DeltakerHistorikkService>()
    override val deltakerRepository = mockk<DeltakerRepository>()
    override val deltakerResponseBuilder = mockk<DeltakerResponseBuilder>()
    override val tiltakskoordinatorResponseBuilder = mockk<TiltakskoordinatorResponseBuilder>()
    override val arrangorService: ArrangorService = mockk()
    override val gjennomforingRepository: GjennomforingRepository = mockk()

    @Nested
    inner class GetGjennomforingTests {
        @Test
        fun `get gjennomforing - mangler token - returnerer 401`() {
            withTestApplicationContext { client ->
                client.get("/gjennomforing/${UUID.randomUUID()}").status shouldBe HttpStatusCode.Unauthorized
            }
        }

        @Test
        @DisplayName("GET /gjennomforing/{gjennomforingId} - har tilgang - returnerer 200 med gjennomføring")
        fun `get gjennomforing - gjennomføring finnes - returnerer 200 med gjennomføring`() {
            val deltakerliste = lagDeltakerliste()

            val expectedResponse = GjennomforingResponse(
                id = deltakerliste.id,
                type = deltakerliste.gjennomforingstype,
                tiltakstype = deltakerliste.tiltakstype,
                navn = deltakerliste.navn,
                status = deltakerliste.status,
                startDato = deltakerliste.startDato,
                sluttDato = deltakerliste.sluttDato,
                antallPlasser = deltakerliste.antallPlasser,
                oppstart = deltakerliste.oppstart,
                apentForPamelding = deltakerliste.apentForPamelding,
                oppmoteSted = deltakerliste.oppmoteSted,
                arrangor = null,
                pameldingstype = deltakerliste.pameldingstype,
                lopenummer = deltakerliste.lopenummer,
                visningsnavn = VisningsnavnResponse("Tittel"),
            )

            every { gjennomforingRepository.get(deltakerliste.id) } returns deltakerliste
            every {
                deltakerResponseBuilder.buildGjennomforingResponse(
                    gjennomforing = deltakerliste,
                    includePrisinfo = false,
                )
            } returns expectedResponse

            withTestApplicationContext { client ->
                client.get("/gjennomforing/${deltakerliste.id}") { noBodyRequest() }.apply {
                    status shouldBe HttpStatusCode.OK
                    bodyAsText() shouldBe objectMapper.writeValueAsString(expectedResponse)
                }
            }
        }

        @Test
        @DisplayName("GET /gjennomforing/{gjennomforingId} - gjennomføring finnes ikke - returnerer 404")
        fun `get gjennomforing - gjennomføring finnes ikke - returnerer 404`() {
            every { gjennomforingRepository.get(any()) } returns null

            withTestApplicationContext { client ->
                client.get("/gjennomforing/${UUID.randomUUID()}") { noBodyRequest() }.apply {
                    status shouldBe HttpStatusCode.NotFound
                }
            }
        }
    }

    @Test
    fun `skal teste autentisering - mangler token - returnerer 401`() {
        withTestApplicationContext { client ->
            client.post("$API_PATH/${UUID.randomUUID()}") { setBody("foo") }.status shouldBe HttpStatusCode.Unauthorized
            client.post("$API_PATH/del-med-arrangor") { setBody("foo") }.status shouldBe HttpStatusCode.Unauthorized
            client.post("$API_PATH/sett-paa-venteliste") { setBody("foo") }.status shouldBe HttpStatusCode.Unauthorized
            client.post("$API_PATH/tildel-plass") { setBody("foo") }.status shouldBe HttpStatusCode.Unauthorized
            client.post("$API_PATH/gi-avslag") { setBody("foo") }.status shouldBe HttpStatusCode.Unauthorized
            client.post("$API_PATH/${UUID.randomUUID()}/status-counts") { setBody("foo") }.status shouldBe HttpStatusCode.Unauthorized
        }
    }

    @Test
    fun `getDeltakereForGjennomforing - har tilgang - returnerer 200 og deltakere fra tiltakskoordinatorResponseBuilder`() {
        val gjennomforingId = UUID.randomUUID()
        val request = TiltaksKoordinatorDeltakerlisteRequest(
            gjennomforingId = gjennomforingId,
        )
        val deltakerResponse = mockk<TiltakskoordinatorDeltakerIListeResponse>(relaxed = true)
        val expectedResponse = PaginatedResult(
            totalCount = 1,
            pageSize = 50,
            data = listOf(deltakerResponse),
        )

        coEvery { tiltakskoordinatorResponseBuilder.buildResponse(request) } returns expectedResponse

        withTestApplicationContext { client ->
            client
                .post("$API_PATH/$gjennomforingId") {
                    postRequest(request)
                }.apply {
                    status shouldBe HttpStatusCode.OK
                    bodyAsText() shouldBe objectMapper.writeValueAsString(expectedResponse)
                }
        }

        coVerify(exactly = 1) { tiltakskoordinatorResponseBuilder.buildResponse(request) }
    }

    @Test
    fun `getDeltakereForGjennomforing - gjennomforingId i path og body matcher ikke - returnerer 400`() {
        val pathGjennomforingId = UUID.randomUUID()
        val request = TiltaksKoordinatorDeltakerlisteRequest(
            gjennomforingId = UUID.randomUUID(),
        )

        withTestApplicationContext { client ->
            client
                .post("$API_PATH/$pathGjennomforingId") {
                    postRequest(request)
                }.apply {
                    status shouldBe HttpStatusCode.BadRequest
                }
        }

        coVerify(exactly = 0) { tiltakskoordinatorResponseBuilder.buildResponse(any()) }
    }

    @Test
    fun `getDeltakereCountPerStatus - gyldig request - returnerer 200 med counts`() {
        val gjennomforingId = UUID.randomUUID()
        val request = TiltaksKoordinatorDeltakerlisteRequest(
            gjennomforingId = gjennomforingId,
            statuser = setOf(DeltakerStatus.Type.DELTAR),
        )
        val expectedResponse = DeltakerlisteFilterCountsResponse(
            statusCounts = mapOf(DeltakerStatus.Type.DELTAR to 1),
            handlingCounts = emptyMap(),
        )

        every { tiltakskoordinatorResponseBuilder.buildStatusCountsResponse(request) } returns expectedResponse

        withTestApplicationContext { client ->
            client
                .post("$API_PATH/$gjennomforingId/status-counts") {
                    postRequest(request)
                }.apply {
                    status shouldBe HttpStatusCode.OK
                    bodyAsText() shouldBe objectMapper.writeValueAsString(expectedResponse)
                }
        }

        verify(exactly = 1) { tiltakskoordinatorResponseBuilder.buildStatusCountsResponse(request) }
    }

    @Test
    fun `getDeltakereCountPerStatus - tomme statuser - returnerer 400`() {
        val gjennomforingId = UUID.randomUUID()
        val request = TiltaksKoordinatorDeltakerlisteRequest(gjennomforingId = gjennomforingId)

        withTestApplicationContext { client ->
            client
                .post("$API_PATH/$gjennomforingId/status-counts") {
                    postRequest(request)
                }.status shouldBe HttpStatusCode.BadRequest
        }

        verify(exactly = 0) { tiltakskoordinatorResponseBuilder.buildStatusCountsResponse(any()) }
    }

    @Test
    fun `getDeltakereCountPerStatus - gjennomforingId i path og body matcher ikke - returnerer 400`() {
        val pathGjennomforingId = UUID.randomUUID()
        val request = TiltaksKoordinatorDeltakerlisteRequest(
            gjennomforingId = UUID.randomUUID(),
            statuser = setOf(DeltakerStatus.Type.DELTAR),
        )

        withTestApplicationContext { client ->
            client
                .post("$API_PATH/$pathGjennomforingId/status-counts") {
                    postRequest(request)
                }.apply {
                    status shouldBe HttpStatusCode.BadRequest
                }
        }

        verify(exactly = 0) { tiltakskoordinatorResponseBuilder.buildStatusCountsResponse(any()) }
    }

    @Test
    fun `gi-avslag - har tilgang - returnerer 200 og mappet deltakeroppdatering`() {
        val request = GiAvslagRequest(
            gjennomforingId = deltakerInTest.gjennomforing.id,
            deltakerId = deltakerInTest.id,
            avslag = EndringFraTiltakskoordinator.Avslag(
                aarsak = EndringFraTiltakskoordinator.Avslag.Aarsak(
                    type = EndringFraTiltakskoordinator.Avslag.Aarsak.Type.KURS_FULLT,
                    beskrivelse = null,
                ),
                begrunnelse = null,
            ),
            endretAv = "Nav Veiledersen",
        )
        val deltakeroppdateringResult = DeltakerOppdateringResult(deltakerInTest.id, true, null)
        coEvery {
            tiltakskoordinatorService.giAvslag(request.gjennomforingId, request.deltakerId, request.avslag, request.endretAv)
        } returns deltakeroppdateringResult

        val expectedResponse = DeltakerOppdateringResponse(
            feilkode = null,
            deltaker = mockk(relaxed = true),
        )
        coEvery {
            tiltakskoordinatorResponseBuilder.buildResponse(
                gjennomforingId = request.gjennomforingId,
                deltakerId = request.deltakerId,
                any(),
            )
        } returns expectedResponse

        withTestApplicationContext { client ->
            client.post("$API_PATH/gi-avslag") { postRequest(request) }.apply {
                status shouldBe HttpStatusCode.OK
                bodyAsText() shouldBe objectMapper.writeValueAsString(expectedResponse)
            }
        }
    }

    @Test
    fun `del-med-arrangor - har tilgang - returnerer 200`() {
        coEvery { tiltakskoordinatorService.oppdaterDeltakere(any(), any(), any(), any()) } returns
            listOf(deltakerOppdateringResultInTest)

        val expectedResponse = listOf(
            DeltakerOppdateringResponse(
                feilkode = null,
                deltaker = mockk(relaxed = true),
            ),
        )
        coEvery {
            tiltakskoordinatorResponseBuilder.buildResponse(
                gjennomforingId = delMedArrangorRequest.gjennomforingId,
                deltakerIder = delMedArrangorRequest.deltakerIder,
                any(),
            )
        } returns expectedResponse

        withTestApplicationContext { client ->
            client.post("$API_PATH/del-med-arrangor") { postRequest(delMedArrangorRequest) }.apply {
                status shouldBe HttpStatusCode.OK
                bodyAsText() shouldBe objectMapper.writeValueAsString(expectedResponse)
            }
        }
    }

    @Test
    fun `sett-paa-venteliste - har tilgang - returnerer 200`() {
        coEvery { tiltakskoordinatorService.oppdaterDeltakere(any(), any(), any(), any()) } returns
            listOf(deltakerOppdateringResultInTest)

        val request = DeltakereRequest(
            gjennomforingId = deltakerInTest.gjennomforing.id,
            deltakere = listOf(deltakerInTest.id),
            endretAv = "Nav Veiledersen",
        )

        val expectedResponse = listOf(
            DeltakerOppdateringResponse(
                feilkode = null,
                deltaker = mockk(relaxed = true),
            ),
        )
        coEvery {
            tiltakskoordinatorResponseBuilder.buildResponse(
                gjennomforingId = request.gjennomforingId,
                deltakerIder = request.deltakere,
                any(),
            )
        } returns expectedResponse

        withTestApplicationContext { client ->
            client.post("$API_PATH/sett-paa-venteliste") { postRequest(request) }.apply {
                status shouldBe HttpStatusCode.OK
                bodyAsText() shouldBe objectMapper.writeValueAsString(expectedResponse)
            }
        }
    }

    @Test
    fun `tildel plass - har tilgang - returnerer 200`() {
        coEvery { tiltakskoordinatorService.oppdaterDeltakere(any(), any(), any(), any()) } returns
            listOf(deltakerOppdateringResultInTest)

        val request = DeltakereRequest(
            gjennomforingId = deltakerInTest.gjennomforing.id,
            deltakere = listOf(deltakerInTest.id),
            endretAv = "Nav Veiledersen",
        )

        val expectedResponse = listOf(
            DeltakerOppdateringResponse(
                feilkode = null,
                deltaker = mockk(relaxed = true),
            ),
        )
        coEvery {
            tiltakskoordinatorResponseBuilder.buildResponse(
                gjennomforingId = request.gjennomforingId,
                deltakerIder = request.deltakere,
                any(),
            )
        } returns expectedResponse

        withTestApplicationContext { client ->
            client.post("$API_PATH/tildel-plass") { postRequest(request) }.apply {
                status shouldBe HttpStatusCode.OK
                bodyAsText() shouldBe objectMapper.writeValueAsString(expectedResponse)
            }
        }
    }

    companion object {
        private const val API_PATH = "/tiltakskoordinator/deltakere"
        private val deltakerInTest = TestData.lagDeltaker()

        private val delMedArrangorRequest = DelMedArrangorRequest(
            gjennomforingId = deltakerInTest.gjennomforing.id,
            endretAv = "koordinator",
            deltakerIder = listOf(UUID.randomUUID()),
        )

        private val deltakerOppdateringResultInTest = DeltakerOppdateringResult(
            deltakerId = deltakerInTest.id,
            isSuccess = true,
            exception = null,
        )
    }
}
