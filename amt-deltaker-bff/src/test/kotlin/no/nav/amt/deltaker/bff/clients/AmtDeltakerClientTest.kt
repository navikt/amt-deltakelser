package no.nav.amt.deltaker.bff.clients

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.bff.utils.TestData
import no.nav.amt.deltaker.bff.utils.TestData.lagDeltakerModel
import no.nav.amt.deltaker.bff.utils.TestData.lagDeltakerResponse
import no.nav.amt.internapi.PersonIdentResponse
import no.nav.amt.internapi.deltaker.request.AvbrytDeltakelseRequest
import no.nav.amt.internapi.deltaker.request.AvsluttDeltakelseRequest
import no.nav.amt.internapi.deltaker.request.BakgrunnsinformasjonRequest
import no.nav.amt.internapi.deltaker.request.DeltakelsesmengdeRequest
import no.nav.amt.internapi.deltaker.request.EndretInnholdRequest
import no.nav.amt.internapi.deltaker.request.EndringRequest
import no.nav.amt.internapi.deltaker.request.FjernOppstartsdatoRequest
import no.nav.amt.internapi.deltaker.request.ForlengDeltakelseRequest
import no.nav.amt.internapi.deltaker.request.IkkeAktuellRequest
import no.nav.amt.internapi.deltaker.request.ReaktiverDeltakelseRequest
import no.nav.amt.internapi.deltaker.request.SluttarsakRequest
import no.nav.amt.internapi.deltaker.request.SluttdatoRequest
import no.nav.amt.internapi.deltaker.request.StartdatoRequest
import no.nav.amt.internapi.deltaker.request.TilbakekaltPrisendringRequest
import no.nav.amt.internapi.deltaker.response.DeltakerHistorikkDataResponse
import no.nav.amt.internapi.deltaker.response.DeltakerResponse
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltakerliste.Oppstartstype
import no.nav.amt.lib.testing.utils.ClientTestUtils.createMockHttpClient
import no.nav.amt.lib.testing.utils.ClientTestUtils.mockAzureAdClient
import no.nav.amt.lib.testing.utils.CountingCache
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import no.nav.amt.lib.testing.utils.withLogCapture
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.UUID
import kotlin.reflect.KClass

class AmtDeltakerClientTest {
    @Nested
    inner class GetPersonidentForDeltaker {
        val expectedUrl = "$DELTAKER_BASE_URL/personident/deltaker/${deltakerInTest.id}"
        val expectedErrorMessage = "Fant ikke personident for deltaker ${deltakerInTest.id} i amt-deltaker."
        val getPersonidentLambda: suspend (AmtDeltakerClient) -> String =
            { client -> client.getPersonidentForDeltaker(deltakerInTest.id) }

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
                expectedErrorMessage = expectedErrorMessage,
                block = getPersonidentLambda,
            )
        }

        @Test
        fun `skal returnere personident`() = runTest {
            val client = createDeltakerClient(
                expectedUrl = expectedUrl,
                statusCode = HttpStatusCode.OK,
                responseBody = PersonIdentResponse("12345678901"),
            )

            client.getPersonidentForDeltaker(deltakerInTest.id) shouldBe "12345678901"
        }

        @Test
        fun `skal bruke deltaker cache ved gjentatt kall for samme deltaker`() = runTest {
            val countingCache = CountingCache<UUID, String>()
            val client = createDeltakerClient(
                expectedUrl = expectedUrl,
                statusCode = HttpStatusCode.OK,
                responseBody = PersonIdentResponse("12345678901"),
                personIdentCache = countingCache,
            )

            val first = client.getPersonidentForDeltaker(deltakerInTest.id)
            val second = client.getPersonidentForDeltaker(deltakerInTest.id)

            first shouldBe "12345678901"
            second shouldBe "12345678901"
            countingCache.putCount shouldBe 1
        }
    }

    @Nested
    inner class GetPersonindentForForslag {
        val expectedUrl = "$DELTAKER_BASE_URL/personident/forslag/${deltakerInTest.id}"

        @Test
        fun `skal bruke cache ved gjentatt kall for samme forslag`() = runTest {
            val cache = CountingCache<UUID, String>()
            val personIdent = PersonIdentResponse("12345678901")
            val client = createDeltakerClient(
                expectedUrl = expectedUrl,
                statusCode = HttpStatusCode.OK,
                responseBody = personIdent,
                personIdentForslagCache = cache,
            )

            val first = client.getPersonidentForForslag(deltakerInTest.id)
            val second = client.getPersonidentForForslag(deltakerInTest.id)

            first shouldBe personIdent.personident
            second shouldBe personIdent.personident
            cache.putCount shouldBe 1
        }
    }

    @Nested
    inner class GetDeltaker {
        val expectedUrl = "$DELTAKER_BASE_URL/deltaker/${deltakerInTest.id}"
        val expectedErrorMessage = "Fant ikke deltaker ${deltakerInTest.id} i amt-deltaker."
        val getDeltakerLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client -> client.getDeltaker(deltakerInTest.id) }

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) {
            runFailureTest(expectedExceptionType, statusCode, expectedUrl, expectedErrorMessage, getDeltakerLambda)
        }

        @Test
        fun `skal returnere DeltakerResponse`() {
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = lagDeltakerResponse(deltakerInTest.id),
                block = getDeltakerLambda,
            )
        }
    }

    @Nested
    inner class EndreBakgrunnsinformasjon {
        val endreBakgrunnsinformasjonLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    requestBody = BakgrunnsinformasjonRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                        bakgrunnsinformasjon = "~bakgrunnsinformasjon~",
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<BakgrunnsinformasjonRequest>(),
                block = endreBakgrunnsinformasjonLambda,
            )
        }

        @Test
        fun `skal returnere Deltakeroppdatering`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = endreBakgrunnsinformasjonLambda,
            )
        }
    }

    @Nested
    inner class EndreInnhold {
        val innhold = Deltakelsesinnhold(null, emptyList())
        val endreInnholdLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    requestBody = EndretInnholdRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                        innholdselementer = emptyList(),
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<EndretInnholdRequest>(),
                block = endreInnholdLambda,
            )
        }

        @Test
        fun `skal returnere Deltakeroppdatering`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = endreInnholdLambda,
            )
        }
    }

    @Nested
    inner class EndreDeltakelsesmengde {
        val endreDeltakelsesmengdeLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    requestBody = DeltakelsesmengdeRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                        deltakelsesprosent = null,
                        dagerPerUke = null,
                        gyldigFra = null,
                        begrunnelse = null,
                        pavirkerPris = false,
                        forslagId = null,
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<DeltakelsesmengdeRequest>(),
                block = endreDeltakelsesmengdeLambda,
            )
        }

        @Test
        fun `skal returnere Deltakeroppdatering`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = endreDeltakelsesmengdeLambda,
            )
        }
    }

    @Nested
    inner class EndreStartdato {
        val endreStartdatoLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    requestBody = StartdatoRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                        startdato = null,
                        sluttdato = null,
                        begrunnelse = null,
                        pavirkerPris = false,
                        forslagId = null,
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<StartdatoRequest>(),
                block = endreStartdatoLambda,
            )
        }

        @Test
        fun `skal returnere Deltakeroppdatering`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = endreStartdatoLambda,
            )
        }
    }

    @Nested
    inner class EndreSluttdato {
        val endreSluttdatoLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    requestBody = SluttdatoRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                        sluttdato = LocalDate.now(),
                        begrunnelse = null,
                        forslagId = null,
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<SluttdatoRequest>(),
                block = endreSluttdatoLambda,
            )
        }

        @Test
        fun `skal returnere Deltakeroppdatering`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = endreSluttdatoLambda,
            )
        }
    }

    @Nested
    inner class EndreSluttaarsak {
        val endreSluttaarsakLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    requestBody = SluttarsakRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                        aarsak = DeltakerEndring.Aarsak(
                            type = DeltakerEndring.Aarsak.Type.ANNET,
                            beskrivelse = "~beskrivelse~",
                        ),
                        begrunnelse = null,
                        forslagId = null,
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<SluttarsakRequest>(),
                block = endreSluttaarsakLambda,
            )
        }

        @Test
        fun `skal returnere Deltakeroppdatering`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = endreSluttaarsakLambda,
            )
        }
    }

    @Nested
    inner class ForlengDeltakelse {
        val forlengDeltakelseLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    requestBody = ForlengDeltakelseRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                        sluttdato = LocalDate.now(),
                        begrunnelse = null,
                        pavirkerPris = false,
                        forslagId = null,
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<ForlengDeltakelseRequest>(),
                block = forlengDeltakelseLambda,
            )
        }

        @Test
        fun `skal returnere Deltakeroppdatering`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = forlengDeltakelseLambda,
            )
        }
    }

    @Nested
    inner class IkkeAktuell {
        val ikkeAktuellLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    requestBody = IkkeAktuellRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                        aarsak = DeltakerEndring.Aarsak(
                            type = DeltakerEndring.Aarsak.Type.ANNET,
                            beskrivelse = "~beskrivelse~",
                        ),
                        begrunnelse = null,
                        forslagId = null,
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<IkkeAktuellRequest>(),
                block = ikkeAktuellLambda,
            )
        }

        @Test
        fun `skal returnere Deltakeroppdatering`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = ikkeAktuellLambda,
            )
        }
    }

    @Nested
    inner class ReaktiverDeltakelse {
        val reaktiverDeltakelseLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    requestBody = ReaktiverDeltakelseRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                        begrunnelse = "~begrunnelse~",
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<ReaktiverDeltakelseRequest>(),
                block = reaktiverDeltakelseLambda,
            )
        }

        @Test
        fun `skal returnere Deltakeroppdatering`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = reaktiverDeltakelseLambda,
            )
        }
    }

    @Nested
    inner class AvsluttDeltakelse {
        val avsluttDeltakelseLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    requestBody = AvsluttDeltakelseRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                        sluttdato = LocalDate.now(),
                        aarsak = DeltakerEndring.Aarsak(
                            type = DeltakerEndring.Aarsak.Type.ANNET,
                            beskrivelse = "~beskrivelse~",
                        ),
                        begrunnelse = null,
                        forslagId = null,
                        harFullfort = null,
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<AvsluttDeltakelseRequest>(),
                block = avsluttDeltakelseLambda,
            )
        }

        @Test
        fun `skal returnere Deltakeroppdatering`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = avsluttDeltakelseLambda,
            )
        }
    }

    @Nested
    inner class AvbrytDeltakelse {
        val avbrytDeltakelseLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    AvbrytDeltakelseRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                        sluttdato = LocalDate.now(),
                        aarsak = DeltakerEndring.Aarsak(
                            type = DeltakerEndring.Aarsak.Type.ANNET,
                            beskrivelse = "~beskrivelse~",
                        ),
                        begrunnelse = null,
                        forslagId = null,
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<AvbrytDeltakelseRequest>(),
                block = avbrytDeltakelseLambda,
            )
        }

        @Test
        fun `skal returnere Deltakeroppdatering`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = avbrytDeltakelseLambda,
            )
        }
    }

    @Nested
    inner class FjernOppstartsdato {
        val fjernOppstartsdatoLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    requestBody = FjernOppstartsdatoRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                        begrunnelse = null,
                        forslagId = null,
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<FjernOppstartsdatoRequest>(),
                block = fjernOppstartsdatoLambda,
            )
        }

        @Test
        fun `skal returnere Deltakeroppdatering`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = fjernOppstartsdatoLambda,
            )
        }
    }

    @Nested
    inner class TilbakekallPrisendring {
        val tilbakekallPrisendringLambda: suspend (AmtDeltakerClient) -> DeltakerResponse =
            { client ->
                client.postEndreDeltaker(
                    deltakerId = deltakerInTest.id,
                    requestBody = TilbakekaltPrisendringRequest(
                        endretAv = "~endretAv~",
                        endretAvEnhet = "~endretAvEnhet~",
                    ),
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
                expectedUrl = expectedEndreDeltakerUrl,
                expectedErrorMessage = createExpectedErrorMessage<TilbakekaltPrisendringRequest>(),
                block = tilbakekallPrisendringLambda,
            )
        }

        @Test
        fun `skal sende tilbakekalling til endre-deltaker`() {
            runHappyPathTest(
                expectedUrl = expectedEndreDeltakerUrl,
                expectedResponse = deltakerEndringResponseInTest,
                block = tilbakekallPrisendringLambda,
            )
        }
    }

    @Nested
    inner class SistBesokt {
        val expectedUrl = "$DELTAKER_BASE_URL/deltaker/${deltakerInTest.id}/sist-besokt"

        @Test
        fun `skal logge warning ved feil`() = runTest {
            val deltakerClient = createDeltakerClient(expectedUrl, HttpStatusCode.Unauthorized)

            withLogCapture("no.nav.amt.deltaker.bff.clients.AmtDeltakerClient") { logEvents ->
                deltakerClient.sistBesokt(deltakerInTest.id, ZonedDateTime.now())

                val logEntry = logEvents.find { it.level.levelStr == "WARN" }
                logEntry.shouldNotBeNull()
                logEntry.message shouldStartWith "Kunne ikke endre sist-besokt i amt-deltaker"
            }
        }

        @Test
        fun `skal ikke kaste feil når sistBesokt kalles`() {
            runHappyPathTest(
                expectedUrl = expectedUrl,
                expectedResponse = null,
            ) { deltakerClient ->
                deltakerClient.sistBesokt(
                    deltakerId = deltakerInTest.id,
                    sistBesokt = ZonedDateTime.now(),
                )
            }
        }
    }

    @Nested
    inner class Historikk {
        val expectedUrl = "$DELTAKER_BASE_URL/deltaker/${deltakerInTest.id}/historikk"
        val expectedErrorMessage = "Fant ikke historikkdata for ${deltakerInTest.id} i amt-deltaker."
        val historikk = TestData.leggTilHistorikk(deltakerInTest, 2, 2, 1)

        @ParameterizedTest
        @MethodSource("no.nav.amt.lib.testing.utils.ClientTestUtils#failureCases")
        fun `skal kaste riktig exception ved feilrespons`(
            statusCode: HttpStatusCode,
            expectedExceptionType: KClass<out Throwable>,
        ) = runTest {
            // Arrange
            val deltakerClient = createDeltakerClient(
                expectedUrl = expectedUrl,
                statusCode = statusCode,
                responseBody = "feil",
            )

            // Act
            val thrown = shouldThrow<Throwable> {
                deltakerClient.getDeltakerHistorikkData(deltakerInTest.id)
            }

            // Assert
            thrown shouldBeInstanceOf expectedExceptionType
            thrown.message shouldStartWith expectedErrorMessage
        }

        @Test
        fun `skal returnere DeltakerHistorikkData`() {
            val navAnsatt = lagNavAnsatt()
            val navEnhet = lagNavEnhet()
            val response = DeltakerHistorikkDataResponse(
                historikk = historikk,
                arrangornavn = "Test Arrangør",
                oppstartstype = Oppstartstype.LOPENDE,
                ansatte = mapOf(navAnsatt.id to navAnsatt),
                enheter = mapOf(navEnhet.id to navEnhet),
                pameldingstype = null,
            )

            val amtDeltakerClient = createDeltakerClient(
                expectedUrl = expectedUrl,
                responseBody = response,
            )

            runTest {
                val result = amtDeltakerClient.getDeltakerHistorikkData(deltakerInTest.id)
                result.historikk shouldBe historikk
                result.arrangornavn shouldBe response.arrangornavn
                result.oppstartstype shouldBe response.oppstartstype
                result.ansatte shouldBe mapOf(navAnsatt.id to navAnsatt)
                result.enheter shouldBe mapOf(navEnhet.id to navEnhet)
            }
        }
    }

    private companion object {
        const val DELTAKER_BASE_URL = "http://amt-deltaker"
        val deltakerInTest = lagDeltakerModel()
        val deltakerEndringResponseInTest = lagDeltakerResponse(deltakerInTest)
        val expectedEndreDeltakerUrl = "$DELTAKER_BASE_URL/deltaker/${deltakerInTest.id}/endre-deltaker"

        inline fun <reified T : EndringRequest> createExpectedErrorMessage() =
            "Kunne ikke oppdatere deltaker ${deltakerInTest.id} med ${T::class.simpleName} i amt-deltaker"

        fun runFailureTest(
            exceptionType: KClass<out Throwable>,
            statusCode: HttpStatusCode,
            expectedUrl: String,
            expectedErrorMessage: String,
            block: suspend (AmtDeltakerClient) -> Any,
        ) = runTest {
            // Arrange
            val deltakerClient = createDeltakerClient(
                expectedUrl = expectedUrl,
                statusCode = statusCode,
            )

            // Act
            val thrown = shouldThrow<Throwable> {
                block(deltakerClient)
            }

            // Assert
            thrown shouldBeInstanceOf exceptionType
            thrown.message shouldStartWith expectedErrorMessage
        }

        fun <T> runHappyPathTest(
            expectedUrl: String,
            expectedResponse: T,
            block: suspend (AmtDeltakerClient) -> T,
        ) = runTest {
            // Arrange
            val deltakerClient = createDeltakerClient(
                expectedUrl = expectedUrl,
                statusCode = HttpStatusCode.OK,
                responseBody = expectedResponse,
            )

            // Act
            val response = block(deltakerClient)

            // Assert
            if (expectedResponse != null) {
                response shouldBe expectedResponse
            }
        }

        fun createDeltakerClient(
            expectedUrl: String,
            statusCode: HttpStatusCode = HttpStatusCode.OK,
            responseBody: Any? = null,
            personIdentCache: CountingCache<UUID, String>? = null,
            personIdentForslagCache: CountingCache<UUID, String>? = null,
        ) = AmtDeltakerClient(
            baseUrl = DELTAKER_BASE_URL,
            scope = "scope",
            httpClient = createMockHttpClient(
                expectedUrl = expectedUrl,
                responseBody = responseBody,
                statusCode = statusCode,
            ),
            azureAdTokenClient = mockAzureAdClient(),
            personIdentDeltakerCache = personIdentCache ?: CountingCache(),
            personIdentForslagCache = personIdentForslagCache ?: CountingCache(),
        )
    }
}
