package no.nav.amt.deltaker.tiltaksarrangor.forslag

import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.navenhet.NavEnhetService
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorMeldingProducer
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.amt.lib.utils.database.Database
import org.slf4j.LoggerFactory
import java.time.LocalDateTime
import java.util.UUID

class ForslagService(
    private val forslagRepository: ForslagRepository,
    private val arrangorMeldingProducer: ArrangorMeldingProducer,
    private val deltakerService: DeltakerService,
    private val deltakerProducerService: DeltakerProducerService,
    private val navAnsattService: NavAnsattService,
    private val navEnhetService: NavEnhetService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun upsertAndProduce(forslag: ForslagFraTiltaksarrangor) {
        val erOppdatert = forslagRepository.upsert(forslag)

        if (!erOppdatert) {
            log.info("Oppdaterte ikke forslag ${forslag.id} med status VenterPaSvar")
            return
        }

        when (forslag.status) {
            is ForslagFraTiltaksarrangor.Status.Godkjent,
            ForslagFraTiltaksarrangor.Status.VenterPaSvar,
            -> Unit

            is ForslagFraTiltaksarrangor.Status.Avvist,
            is ForslagFraTiltaksarrangor.Status.Erstattet,
            is ForslagFraTiltaksarrangor.Status.Tilbakekalt,
            -> {
                val deltaker = deltakerService.getOrThrow(forslag.deltakerId)
                deltakerProducerService.produce(deltaker, publiserTilDeltakerV1 = false, publiserTilDeltakerEksternV1 = false)
            }
        }
        log.info("Lagret forslag ${forslag.id}")
    }

    suspend fun avvisForslag(
        forslagId: UUID,
        begrunnelse: String,
        avvistAvAnsattIdent: String,
        avvistAvEnhet: String,
    ) {
        val navAnsatt = navAnsattService.hentEllerOpprettNavAnsatt(avvistAvAnsattIdent)
        val navEnhet = navEnhetService.hentEllerOpprettNavEnhet(avvistAvEnhet)
        val opprinneligForslag = forslagRepository.getOrThrow(forslagId)

        val avvistForslag = opprinneligForslag.copy(
            status = ForslagFraTiltaksarrangor.Status.Avvist(
                avvistAv = ForslagFraTiltaksarrangor.NavAnsatt(
                    id = navAnsatt.id,
                    enhetId = navEnhet.id,
                ),
                avvist = LocalDateTime.now(),
                begrunnelseFraNav = begrunnelse,
            ),
        )
        Database.transaction {
            upsertAndProduce(avvistForslag)
            arrangorMeldingProducer.produce(avvistForslag)
        }

        log.info("Avvist forslag for deltaker ${opprinneligForslag.deltakerId}")
    }

    fun godkjennForslag(
        forslagId: UUID,
        godkjentAvAnsattId: UUID,
        godkjentAvEnhetId: UUID,
    ): ForslagFraTiltaksarrangor {
        val opprinneligForslag = forslagRepository.getOrThrow(forslagId)
        val godkjentForslag = opprinneligForslag.copy(
            status = ForslagFraTiltaksarrangor.Status.Godkjent(
                godkjentAv = ForslagFraTiltaksarrangor.NavAnsatt(
                    id = godkjentAvAnsattId,
                    enhetId = godkjentAvEnhetId,
                ),
                godkjent = LocalDateTime.now(),
            ),
        )
        upsertAndProduce(godkjentForslag)
        arrangorMeldingProducer.produce(godkjentForslag)

        log.info("Godkjent forslag for deltaker ${opprinneligForslag.deltakerId}")
        return godkjentForslag
    }
}
