package no.nav.amt.deltaker.bff.veileder.api

import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Routing
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import no.nav.amt.deltaker.bff.application.plugins.AuthLevel
import no.nav.amt.deltaker.bff.clients.arrangorsok.ArrangorsokClient
import no.nav.amt.deltaker.bff.extensions.getTerm

private const val MAX_SEARCH_TERM_LEN = 50

fun Routing.registerArrangorsokApi(arrangorsokClient: ArrangorsokClient) {
    route("/arrangor") {
        authenticate(AuthLevel.VEILEDER.name) {
            get("/underenhet/sok/{term}") {
                val enheter = arrangorsokClient.underenhetSok(call.getTerm().take(MAX_SEARCH_TERM_LEN))
                call.respond(enheter)
            }
        }
    }
}
