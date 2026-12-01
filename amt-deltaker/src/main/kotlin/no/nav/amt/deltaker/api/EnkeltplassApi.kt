package no.nav.amt.deltaker.api

import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Routing
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import no.nav.amt.deltaker.api.response.DeltakerResponseBuilder
import no.nav.amt.deltaker.enkeltplass.EnkeltplassKladdService
import no.nav.amt.deltaker.enkeltplass.EnkeltplassOppdateringService
import no.nav.amt.deltaker.enkeltplass.EnkeltplassPameldingService
import no.nav.amt.deltaker.enkeltplass.GjennomforingProducerService
import no.nav.amt.deltaker.extensions.getDeltakerId
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.internapi.DeltakerIdResponse
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingDecoratedRequest
import no.nav.amt.internapi.enkeltplass.EnkeltplassTilbakekallPrisinfoRequest
import no.nav.amt.internapi.enkeltplass.OppdaterEnkeltplassKladdRequest
import no.nav.amt.internapi.enkeltplass.OpprettKladdEnkeltplassRequest
import no.nav.amt.lib.utils.database.Database

fun Routing.registerEnkeltplassApi(
    enkeltplassKladdService: EnkeltplassKladdService,
    enkeltplassOppdateringService: EnkeltplassOppdateringService,
    enkeltplassPameldingService: EnkeltplassPameldingService,
    deltakerResponseBuilder: DeltakerResponseBuilder,
    gjennomforingProducerService: GjennomforingProducerService,
    distribuerEndringService: DistribuerEndringService,
    deltakerService: DeltakerService,
    navAnsattService: NavAnsattService,
) {
    authenticate("SYSTEM") {
        route("/enkeltplass") {
            post("/opprett-kladd") {
                val opprettKladdRequest = call.receive<OpprettKladdEnkeltplassRequest>()

                val deltaker = enkeltplassKladdService.opprettKladd(
                    tiltakskode = opprettKladdRequest.tiltakskode,
                    personident = opprettKladdRequest.personident,
                )

                call.respond(DeltakerIdResponse(deltakerId = deltaker.id))
            }

            post("/oppdater-kladd/{deltakerId}") {
                val deltakerId = call.getDeltakerId()
                val oppdaterKladdRequest = call.receive<OppdaterEnkeltplassKladdRequest>()

                enkeltplassOppdateringService.oppdaterKladd(
                    deltakerId = deltakerId,
                    oppdaterKladdRequest = oppdaterKladdRequest.sanitized(),
                )

                call.respond(HttpStatusCode.OK)
            }

            route("/utkast/{deltakerId}") {
                post {
                    val request: EnkeltplassPameldingDecoratedRequest = call.receive()

                    val oppdatertDeltaker = enkeltplassOppdateringService.oppdaterUtkast(
                        deltakerId = call.getDeltakerId(),
                        decoratedRequest = request,
                    )

                    val deltakerResponse = deltakerResponseBuilder.buildDeltakerResponse(
                        deltaker = oppdatertDeltaker,
                    )

                    call.respond(deltakerResponse)
                }

                /*
                    Del utkast med innbygger
                    Handling: Del utkast
                    Status: Kladd-> Utkast
                 */
                post("/del-med-innbygger") {
                    val request: EnkeltplassPameldingDecoratedRequest = call.receive()

                    val oppdatertDeltaker = enkeltplassPameldingService.delUtkastMedInnbygger(
                        deltakerId = call.getDeltakerId(),
                        decoratedRequest = request,
                    )

                    val deltakerResponse = deltakerResponseBuilder.buildDeltakerResponse(oppdatertDeltaker)

                    call.respond(deltakerResponse)
                }

                // Hvorfor har denne havnet her? har ikke nødvendigvis noe med utkast å gjøre
                post("/meld-paa-direkte") {
                    val request: EnkeltplassPameldingDecoratedRequest = call.receive()

                    enkeltplassPameldingService.meldPaaDirekte(
                        deltakerId = call.getDeltakerId(),
                        decoratedRequest = request,
                    )

                    call.respond(HttpStatusCode.OK)
                }
            }

            post("/tilbakekall-prisendring/{deltakerId}") {
                val deltakerId = call.getDeltakerId()
                val request: EnkeltplassTilbakekallPrisinfoRequest = call.receive()

                val deltaker = deltakerService.getOrThrow(deltakerId)

                val (navAnsatt, navEnhet) = navAnsattService.hentNavAnsattOgEnhet(request.endretAv)

                Database.transaction {
                    val prisinformasjonId = gjennomforingProducerService.produserTilbakekallPrisendring(
                        deltakerId = deltakerId,
                        endretAvNavIdent = request.endretAv,
                    )

                    distribuerEndringService.produserHendelseForTilbakekallPrisendring(
                        deltaker = deltaker,
                        navAnsatt = navAnsatt,
                        navEnhet = navEnhet,
                        prisinformasjonId = prisinformasjonId,
                    )
                }

                call.respond(HttpStatusCode.OK)
            }
        }
    }
}
