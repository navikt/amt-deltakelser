package no.nav.amt.deltaker.veileder.endring

import no.nav.amt.deltaker.extensions.getForslagId
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattRepository
import no.nav.amt.deltaker.navenhet.NavEnhetRepository
import no.nav.amt.deltaker.repository.OpplaringKategoriseringRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.service.DeltakerHistorikkService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.tiltaksarrangor.forslag.ForslagService
import no.nav.amt.internapi.deltaker.request.EndretOpplaringKategoriseringRequest
import no.nav.amt.internapi.deltaker.request.EndringRequest
import no.nav.amt.internapi.deltaker.request.EndringRequestMapper
import no.nav.amt.internapi.deltaker.request.TilbakekaltPrisendringRequest
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltaker.DeltakerEndring.Endring.EndrePrisinfo.Status
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengde
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengder
import no.nav.amt.lib.models.person.NavAnsatt
import no.nav.amt.lib.utils.database.Database
import org.slf4j.LoggerFactory
import java.time.LocalDateTime
import java.util.UUID

/*
    Service for håndtering av faktiske iverksatte endringer på deltaker
    (i motsetning til forslag som skal godkjennes før de trer i kraft, et forslag
    kan godkjennes og blir da en DeltakerEndring)
 */
class DeltakerEndringService(
    private val deltakerEndringRepository: DeltakerEndringRepository,
    private val navAnsattRepository: NavAnsattRepository,
    private val navEnhetRepository: NavEnhetRepository,
    private val distribuerEndringService: DistribuerEndringService,
    private val forslagService: ForslagService,
    private val deltakerHistorikkService: DeltakerHistorikkService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun godkjennForslagForUendretDeltaker(endringRequest: EndringRequest) {
        endringRequest.getForslagId()?.let { forslagId ->
            val ansatt = navAnsattRepository.getOrThrow(endringRequest.endretAv)
            val enhet = navEnhetRepository.getOrThrow(endringRequest.endretAvEnhet)

            Database.transaction {
                forslagService.godkjennForslag(
                    forslagId = forslagId,
                    godkjentAvAnsattId = ansatt.id,
                    godkjentAvEnhetId = enhet.id,
                )
            }
        }
    }

    fun upsertEndring(
        endringRequest: EndringRequest,
        endringResultat: VellykketEndring,
        endretAvNavAnsatt: NavAnsatt,
        prisinformasjonId: UUID? = null,
    ): DeltakerEndring {
        val navEnhet = navEnhetRepository.getOrThrow(endringRequest.endretAvEnhet)

        // Når nav veileder godkjenner et Forslag så kommer requesten med en forslagId
        // Dette er forskjellig fra når forslag avvises
        val godkjentForslag = endringRequest.getForslagId()?.let { forslagId ->
            forslagService.godkjennForslag(
                forslagId = forslagId,
                godkjentAvAnsattId = endretAvNavAnsatt.id,
                godkjentAvEnhetId = navEnhet.id,
            )
        }

        val endring = opprettModellFraRequest(endringRequest, endringResultat.deltaker, prisinformasjonId)

        val deltakerEndring = DeltakerEndring(
            id = UUID.randomUUID(),
            deltakerId = endringResultat.deltaker.id,
            endring = endring,
            endretAv = endretAvNavAnsatt.id,
            endretAvEnhet = navEnhet.id,
            endret = LocalDateTime.now(),
            forslag = godkjentForslag,
        )

        val behandletTidspunkt = if (endringResultat.erFremtidigEndring) null else LocalDateTime.now()

        // Av en eller annen grunn så upserter vi også enkeltplass endringforslag til denne
        // tabellen selv om den ellers bare skal omfatte faktiske, godkjente endringer eller
        // endringer som ikke må godkjennes
        deltakerEndringRepository.upsert(
            deltakerEndring = deltakerEndring,
            behandletTidspunkt = behandletTidspunkt,
        )

        distribuerEndringService.hendelseForDeltakerEndring(
            deltakerEndring = deltakerEndring,
            deltaker = endringResultat.deltaker,
            navAnsatt = endretAvNavAnsatt,
            navEnhet = navEnhet,
        )

        return deltakerEndring
    }

    fun opprettModellFraRequest(
        endringRequest: EndringRequest,
        deltaker: Deltaker,
        prisinformasjonId: UUID? = null,
    ): DeltakerEndring.Endring {
        val opplaringKategoriseringValg = if (endringRequest is EndretOpplaringKategoriseringRequest) {
            OpplaringKategoriseringRepoAdapter.hentOpplaringKategoriseringValg(deltaker.gjennomforing.id)
        } else {
            null
        }
        val prisinfoSomSkalTilbakekalles = if (endringRequest is TilbakekaltPrisendringRequest) {
            prisinformasjonId?.let { PrisinfoRepoAdapter.hentPrisinfoById(it) }
                ?: throw IllegalArgumentException("Fant ingen matchende prisinformasjon: $prisinformasjonId")
        } else {
            null
        }

        // Før vedtaket er fattet, inngår prisendringen i den opprinnelige godkjenningen av deltakelsen.
        // Etter at vedtaket er fattet, må endringen godkjennes separat.
        // Arena-deltakelser har ikke fattet vedtak, men skal behandles likt som de med fattet vedtak.
        val prisinfoStatus = if (deltaker.vedtaksinformasjon?.fattet != null || deltaker.kilde == Kilde.ARENA) {
            Status.SENDT_TIL_GODKJENNING
        } else {
            Status.ENDRET_DIREKTE
        }

        return EndringRequestMapper.toDeltakerEndring(
            request = endringRequest,
            tiltakstype = deltaker.gjennomforing.tiltakstype,
            opplaringKategoriseringValg = opplaringKategoriseringValg,
            prisinfoSomSkalTilbakekalles = prisinfoSomSkalTilbakekalles,
            prisinfoStatus = prisinfoStatus,
            prisinformasjonId = prisinformasjonId,
        )
    }

    fun behandleLagretDeltakelsesmengde(
        deltakerEndring: DeltakerEndring,
        deltaker: Deltaker,
    ): Result<VellykketEndring> {
        val deltakelsesmengde = deltakerEndring.toDeltakelsesmengde()
            ?: throw IllegalStateException("Endring ${deltakerEndring.id} er ikke en EndreDeltakelsesmengde")

        val gyldigeDeltakelsesmengder = deltakerHistorikkService.getForDeltaker(deltaker.id).toDeltakelsesmengder()

        val endringenErIkkeUtfort = deltaker.deltakelsesprosent != deltakelsesmengde.deltakelsesprosent ||
            deltaker.dagerPerUke != deltakelsesmengde.dagerPerUke

        val logMessage = "Behandler endring: ${deltakerEndring.id}, deltaker: ${deltaker.id}"

        val utfall = if (deltakelsesmengde == gyldigeDeltakelsesmengder.gjeldende && endringenErIkkeUtfort) {
            log.info("$logMessage, utfall: Vellykket")
            Result.success(
                VellykketEndring(
                    deltaker.copy(
                        deltakelsesprosent = deltakelsesmengde.deltakelsesprosent,
                        dagerPerUke = deltakelsesmengde.dagerPerUke,
                    ),
                ),
            )
        } else {
            log.info("$logMessage, utfall: Ikke vellykket")
            Result.failure(IllegalStateException("Endringen er ikke lenger gyldig"))
        }

        deltakerEndringRepository.upsert(deltakerEndring, LocalDateTime.now())

        return utfall
    }
}
