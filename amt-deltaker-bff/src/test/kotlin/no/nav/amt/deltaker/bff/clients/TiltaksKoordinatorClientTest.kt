package no.nav.amt.deltaker.bff.clients

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.bff.navtiltakskoordinator.TiltakskoordinatorClient
import no.nav.amt.deltaker.bff.navtiltakskoordinator.api.AvslagRequest
import no.nav.amt.deltaker.bff.navtiltakskoordinator.ulestdeltakerhendelse.model.UlestHendelse
import no.nav.amt.deltaker.bff.navtiltakskoordinator.ulestdeltakerhendelse.model.UlestHendelseFlags
import no.nav.amt.deltaker.bff.navtiltakskoordinator.ulestdeltakerhendelse.model.UlestHendelseType
import no.nav.amt.deltaker.bff.utils.TestData.lagDeltakerOld
import no.nav.amt.deltaker.bff.utils.TestData.lagTiltakskoordinatorDeltakerResponse
import no.nav.amt.internapi.deltaker.response.PaginatedResult
import no.nav.amt.internapi.tiltakskoordinator.request.TiltaksKoordinatorDeltakerlisteRequest
import no.nav.amt.internapi.tiltakskoordinator.response.DeltakerOppdateringResponse
import no.nav.amt.internapi.tiltakskoordinator.response.DeltakerlisteFilterCountsResponse
import no.nav.amt.internapi.tiltakskoordinator.response.TiltakskoordinatorDeltakerIListeResponse
import no.nav.amt.lib.models.tiltakskoordinator.EndringFraTiltakskoordinator
import no.nav.amt.lib.testing.utils.ClientTestUtils.createMockHttpClient
import no.nav.amt.lib.testing.utils.ClientTestUtils.mockAzureAdClient
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.time.LocalDateTime
import java.util.UUID
import kotlin.reflect.KClass

class TiltaksKoordinatorClientTest {
    @Nested
    inner class GetGjennomforing {
        val expectedUrl = "$CLIENT_BASE_URL/gjennomforing/$gjennomforingId"
        val expectedErrorMessage = "Fant ikke gjennomforing $gjennomforingId i amt-deltaker."
        val getGjennomforingLambda: suspend (TiltakskoordinatorClient) -> Any =
            { client -> client.getGjennomforing(gjennomforingId) }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(
                exceptionType = expectedExceptionType,
                statusCode = statusCode,
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = getGjennomforingLambda,
                expectedMethod = HttpMethod.Get,
            )
        }
    }

    @Nested
    inner class TildelPlass {
        val expectedUrl = "$CLIENT_BASE_URL/tiltakskoordinator/deltakere/tildel-plass"
        val expectedErrorMessage = "Kunne ikke tildele plass i amt-deltaker."
        val tildelPlassLambda: suspend (TiltakskoordinatorClient) -> List<DeltakerOppdateringResponse> =
            { client ->
                client.tildelPlass(
                    gjennomforingId = deltakerInTest.gjennomforing.id,
                    deltakerIder = listOf(deltakerInTest.id),
                    endretAv = "~endretAv~",
                )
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
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = tildelPlassLambda,
            )
        }

        @Test
        fun `skal returnere liste med TiltakskoordinatorDeltakerResponse`() {
            runHappyPathTest(
                expectedUrl,
                listOf(
                    DeltakerOppdateringResponse(deltaker = lagTiltakskoordinatorDeltakerResponse(id = deltakerInTest.id), feilkode = null),
                ),
                tildelPlassLambda,
            )
        }
    }

    @Nested
    inner class SettPaaVenteliste {
        val expectedUrl = "$CLIENT_BASE_URL/tiltakskoordinator/deltakere/sett-paa-venteliste"
        val expectedErrorMessage = "Kunne ikke sette på venteliste i amt-deltaker."
        val settPaaVentelisteLambda: suspend (TiltakskoordinatorClient) -> List<DeltakerOppdateringResponse> =
            { client ->
                client.settPaaVenteliste(
                    gjennomforingId = deltakerInTest.gjennomforing.id,
                    deltakerIder = listOf(deltakerInTest.id),
                    endretAv = "~endretAv~",
                )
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
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = settPaaVentelisteLambda,
            )
        }

        @Test
        fun `skal returnere liste med TiltakskoordinatorDeltakerResponse`() {
            runHappyPathTest(
                expectedUrl,
                listOf(
                    DeltakerOppdateringResponse(deltaker = lagTiltakskoordinatorDeltakerResponse(id = deltakerInTest.id), feilkode = null),
                ),
                settPaaVentelisteLambda,
            )
        }
    }

    @Nested
    inner class GetDeltakereForGjennomforing {
        val expectedUrl = "$CLIENT_BASE_URL/tiltakskoordinator/deltakere/$gjennomforingId"
        val expectedErrorMessage = "Fant ikke gjennomforing $gjennomforingId i amt-deltaker."
        val getDeltakereForGjennomforingLambda: suspend (
            TiltakskoordinatorClient,
        ) -> PaginatedResult<TiltakskoordinatorDeltakerIListeResponse> =
            { client -> client.getDeltakereForGjennomforing(deltakereRequest) }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(
                exceptionType = expectedExceptionType,
                statusCode = statusCode,
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = getDeltakereForGjennomforingLambda,
                expectedMethod = HttpMethod.Post,
            )
        }

        @Nested
        inner class GetDeltakereCountPerStatus {
            val expectedUrl = "$CLIENT_BASE_URL/tiltakskoordinator/deltakere/$gjennomforingId/status-counts"
            val expectedErrorMessage = "Kunne ikke hente deltakerantall per status i amt-deltaker."
            val getDeltakereCountPerStatusLambda: suspend (TiltakskoordinatorClient) -> DeltakerlisteFilterCountsResponse =
                { client -> client.getDeltakereCountPerStatus(deltakereRequest) }

            @ParameterizedTest
            @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
            fun `skal kaste riktig exception ved feilrespons`(
                statusCode: HttpStatusCode,
                expectedExceptionType: KClass<out Throwable>,
            ) {
                runFailureTest(
                    exceptionType = expectedExceptionType,
                    statusCode = statusCode,
                    expectedUrl = expectedUrl,
                    expectedError = expectedErrorMessage,
                    block = getDeltakereCountPerStatusLambda,
                    expectedMethod = HttpMethod.Post,
                )
            }

            @Test
            fun `skal returnere status counts`() {
                runHappyPathTest(
                    expectedUrl,
                    DeltakerlisteFilterCountsResponse(statusCounts = emptyMap(), handlingCounts = emptyMap()),
                    getDeltakereCountPerStatusLambda,
                    expectedMethod = HttpMethod.Post,
                )
            }
        }

        @Test
        fun `skal returnere deltakere for gjennomføring`() {
            runHappyPathTest(
                expectedUrl,
                lagPaginatedTiltakskoordinatorDeltakere(),
                getDeltakereForGjennomforingLambda,
                expectedMethod = HttpMethod.Post,
            )
        }
    }

    @Nested
    inner class DelMedArrangor {
        val expectedUrl = "$CLIENT_BASE_URL/tiltakskoordinator/deltakere/del-med-arrangor"
        val expectedErrorMessage = "Kunne ikke dele-med-arrangor i amt-deltaker."
        val delMedArrangorLambda: suspend (TiltakskoordinatorClient) -> List<DeltakerOppdateringResponse> =
            { client ->
                client.delMedArrangor(
                    gjennomforingId = deltakerInTest.gjennomforing.id,
                    deltakerIder = listOf(deltakerInTest.id),
                    endretAv = "~endretAv~",
                )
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
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = delMedArrangorLambda,
            )
        }

        @Test
        fun `skal returnere liste med TiltakskoordinatorDeltakerResponse`() {
            runHappyPathTest(
                expectedUrl,
                listOf(
                    DeltakerOppdateringResponse(deltaker = lagTiltakskoordinatorDeltakerResponse(id = deltakerInTest.id), feilkode = null),
                ),
                delMedArrangorLambda,
            )
        }
    }

    @Nested
    inner class GiAvslag {
        val expectedUrl = "$CLIENT_BASE_URL/tiltakskoordinator/deltakere/gi-avslag"
        val expectedErrorMessage = "Kunne ikke gi avslag i amt-deltaker."
        val avslagRequest = AvslagRequest(
            deltakerId = deltakerInTest.id,
            aarsak = EndringFraTiltakskoordinator.Avslag.Aarsak(EndringFraTiltakskoordinator.Avslag.Aarsak.Type.ANNET, null),
            begrunnelse = null,
        )
        val giAvslagLambda: suspend (TiltakskoordinatorClient) -> DeltakerOppdateringResponse =
            { client ->
                client.giAvslag(
                    gjennomforingId = deltakerInTest.gjennomforing.id,
                    avslagRequest = avslagRequest,
                    endretAv = "~endretAv~",
                )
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
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = giAvslagLambda,
            )
        }

        @Test
        fun `skal returnere TiltakskoordinatorDeltakerResponse`() {
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = DeltakerOppdateringResponse(
                    deltaker = lagTiltakskoordinatorDeltakerResponse(id = deltakerInTest.id),
                    feilkode = null,
                ),
                block = giAvslagLambda,
            )
        }
    }

    @Nested
    inner class SlettUlestHendelse {
        private val ulestHendelseId = UUID.randomUUID()
        private val expectedUrl = "$CLIENT_BASE_URL/tiltakskoordinator/ulest-hendelse/$ulestHendelseId"
        private val expectedErrorMessage = "Kunne ikke slette ulest hendelse $ulestHendelseId i amt-deltaker."
        private val slettUlestHendelseLambda: suspend (TiltakskoordinatorClient) -> Any =
            { client -> client.slettUlestHendelse(ulestHendelseId) }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(
                exceptionType = expectedExceptionType,
                statusCode = statusCode,
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = slettUlestHendelseLambda,
                expectedMethod = HttpMethod.Delete,
            )
        }

        @Test
        fun `skal slette ulest hendelse`() {
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = Unit,
                block = { client -> client.slettUlestHendelse(ulestHendelseId) },
                expectedMethod = HttpMethod.Delete,
            )
        }
    }

    @Nested
    inner class GetUlesteHendelserForDeltaker {
        private val deltakerId = UUID.randomUUID()
        private val expectedUrl = "$CLIENT_BASE_URL/tiltakskoordinator/ulest-hendelse/$deltakerId"
        private val expectedErrorMessage = "Fant ikke uleste hendelser for deltaker $deltakerId i amt-deltaker."
        private val getUlesteHendelserForDeltakerLambda: suspend (TiltakskoordinatorClient) -> List<UlestHendelse> =
            { client -> client.getUlesteHendelserForDeltaker(deltakerId) }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(
                exceptionType = expectedExceptionType,
                statusCode = statusCode,
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = getUlesteHendelserForDeltakerLambda,
                expectedMethod = HttpMethod.Get,
            )
        }

        @Test
        fun `skal returnere liste med uleste hendelser`() {
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = lagUlesteHendelser(),
                block = getUlesteHendelserForDeltakerLambda,
                expectedMethod = HttpMethod.Get,
            )
        }
    }

    @Nested
    inner class GetUlesteHendelserForDeltakere {
        private val deltakerIder = setOf(UUID.randomUUID(), UUID.randomUUID())
        private val expectedUrl = "$CLIENT_BASE_URL/tiltakskoordinator/ulest-hendelse/deltakere"
        private val expectedErrorMessage = "Fant ikke uleste hendelser for deltakere i amt-deltaker."
        private val getUlesteHendelserForDeltakereLambda: suspend (TiltakskoordinatorClient) -> Map<UUID, UlestHendelseFlags> =
            { client -> client.getUlesteHendelserForDeltakere(deltakerIder) }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(
                exceptionType = expectedExceptionType,
                statusCode = statusCode,
                expectedUrl = expectedUrl,
                expectedError = expectedErrorMessage,
                block = getUlesteHendelserForDeltakereLambda,
                expectedMethod = HttpMethod.Post,
            )
        }

        @Test
        fun `skal returnere kart med uleste hendelse flags`() {
            val expectedResponse = deltakerIder.associateWith { UlestHendelseFlags(erNyDeltaker = true, harOppdateringFraNav = false) }
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = expectedResponse,
                block = getUlesteHendelserForDeltakereLambda,
                expectedMethod = HttpMethod.Post,
            )
        }

        @Test
        fun `skal returnere tomt kart når deltakerIder er tomt`() = runTest {
            val client = createTiltaksKoordinatorClient(
                expectedUrl = expectedUrl,
                statusCode = HttpStatusCode.OK,
            )
            client.getUlesteHendelserForDeltakere(emptySet()) shouldBe emptyMap()
        }
    }

    private companion object {
        const val CLIENT_BASE_URL = "http://amt-tiltakskoordinator"
        val gjennomforingId = UUID.randomUUID()
        val deltakereRequest = TiltaksKoordinatorDeltakerlisteRequest(
            gjennomforingId = gjennomforingId,
        )
        val deltakerInTest = lagDeltakerOld()

        fun lagPaginatedTiltakskoordinatorDeltakere() = PaginatedResult(
            totalCount = 1,
            pageSize = 50,
            data = listOf(lagTiltakskoordinatorDeltakerResponse()),
        )

        fun lagUlesteHendelser() = listOf(
            UlestHendelse(
                id = UUID.randomUUID(),
                opprettet = LocalDateTime.now(),
                deltakerId = UUID.randomUUID(),
                ansvarlig = null,
                hendelse = UlestHendelseType.NavGodkjennUtkast,
            ),
            UlestHendelse(
                id = UUID.randomUUID(),
                opprettet = LocalDateTime.now(),
                deltakerId = UUID.randomUUID(),
                ansvarlig = null,
                hendelse = UlestHendelseType.InnbyggerGodkjennUtkast,
            ),
        )

        fun runFailureTest(
            exceptionType: KClass<out Throwable>,
            statusCode: HttpStatusCode,
            expectedUrl: String,
            expectedError: String,
            block: suspend (TiltakskoordinatorClient) -> Any,
            expectedMethod: HttpMethod? = null,
        ) = runTest {
            // Arrange
            val tiltakskoordinatorClient = createTiltaksKoordinatorClient(expectedUrl, statusCode, expectedMethod = expectedMethod)

            // Act
            val thrown = shouldThrow<Throwable> {
                block(tiltakskoordinatorClient)
            }

            // Assert
            thrown shouldBeInstanceOf exceptionType
            thrown.message shouldStartWith expectedError
        }

        fun <T> runHappyPathTest(
            expectedUrl: String,
            expectedResponse: T,
            block: suspend (TiltakskoordinatorClient) -> T,
            expectedMethod: HttpMethod? = null,
        ) = runTest {
            // Arrange
            val deltakerClient = createTiltaksKoordinatorClient(expectedUrl, HttpStatusCode.OK, expectedResponse, expectedMethod)

            // Act
            val response = block(deltakerClient)

            // Assert
            if (expectedResponse != null) {
                response shouldBe expectedResponse
            }
        }

        fun createTiltaksKoordinatorClient(
            expectedUrl: String,
            statusCode: HttpStatusCode = HttpStatusCode.OK,
            responseBody: Any? = null,
            expectedMethod: HttpMethod? = null,
        ) = TiltakskoordinatorClient(
            baseUrl = CLIENT_BASE_URL,
            scope = "scope",
            httpClient = createMockHttpClient(expectedUrl, responseBody, statusCode, expectedMethod = expectedMethod),
            azureAdTokenClient = mockAzureAdClient(),
        )
    }
}
