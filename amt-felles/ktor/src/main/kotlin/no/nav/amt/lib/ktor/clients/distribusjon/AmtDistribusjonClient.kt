package no.nav.amt.lib.ktor.clients.distribusjon

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import no.nav.amt.internapi.distribusjon.DigitalBrukerResponse
import no.nav.amt.lib.ktor.auth.AzureAdTokenClient
import no.nav.amt.lib.ktor.clients.ApiClientBase
import no.nav.amt.lib.ktor.clients.failIfNotSuccess

class AmtDistribusjonClient(
    baseUrl: String,
    scope: String,
    httpClient: HttpClient,
    azureAdTokenClient: AzureAdTokenClient,
) : ApiClientBase(
        baseUrl = baseUrl,
        scope = scope,
        httpClient = httpClient,
        azureAdTokenClient = azureAdTokenClient,
    ) {
    suspend fun digitalBruker(personIdent: String): Boolean = performPost(
        urlSubPath = "digital",
        requestBody = DigitalBrukerRequest(personIdent),
    ).failIfNotSuccess("Kunne ikke hente om bruker er digital fra amt-distribusjon.")
        .body<DigitalBrukerResponse>()
        .erDigital
}
