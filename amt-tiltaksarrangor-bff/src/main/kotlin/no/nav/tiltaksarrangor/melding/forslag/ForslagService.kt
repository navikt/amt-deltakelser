package no.nav.tiltaksarrangor.melding.forslag

import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.tiltaksarrangor.melding.MeldingProducer
import no.nav.tiltaksarrangor.melding.forslag.request.AvsluttDeltakelseRequest
import no.nav.tiltaksarrangor.melding.forslag.request.DeltakelsesmengdeRequest
import no.nav.tiltaksarrangor.melding.forslag.request.EndreAvslutningRequest
import no.nav.tiltaksarrangor.melding.forslag.request.FjernOppstartsdatoRequest
import no.nav.tiltaksarrangor.melding.forslag.request.ForlengDeltakelseRequest
import no.nav.tiltaksarrangor.melding.forslag.request.ForslagRequest
import no.nav.tiltaksarrangor.melding.forslag.request.IkkeAktuellRequest
import no.nav.tiltaksarrangor.melding.forslag.request.SluttarsakRequest
import no.nav.tiltaksarrangor.melding.forslag.request.SluttdatoRequest
import no.nav.tiltaksarrangor.melding.forslag.request.StartdatoRequest
import no.nav.tiltaksarrangor.repositories.model.AnsattDbo
import no.nav.tiltaksarrangor.repositories.model.DeltakerDbo
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime
import java.util.UUID

@Service
class ForslagService(
    private val repository: ForslagRepository,
    private val meldingProducer: MeldingProducer,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun opprettForslag(
        request: ForslagRequest,
        ansatt: AnsattDbo,
        deltaker: DeltakerDbo,
    ): ForslagFraTiltaksarrangor {
        val endring = when (request) {
            is ForlengDeltakelseRequest -> ForslagFraTiltaksarrangor.ForlengDeltakelse(request.sluttdato)
            is AvsluttDeltakelseRequest -> ForslagFraTiltaksarrangor.AvsluttDeltakelse(
                request.sluttdato,
                request.aarsak,
                request.harDeltatt,
                request.harFullfort,
            )

            is IkkeAktuellRequest -> ForslagFraTiltaksarrangor.IkkeAktuell(request.aarsak)
            is DeltakelsesmengdeRequest -> ForslagFraTiltaksarrangor.Deltakelsesmengde(
                request.deltakelsesprosent,
                request.dagerPerUke,
                request.gyldigFra,
            )
            is SluttdatoRequest -> ForslagFraTiltaksarrangor.Sluttdato(request.sluttdato)
            is SluttarsakRequest -> ForslagFraTiltaksarrangor.Sluttarsak(request.aarsak)
            is StartdatoRequest -> ForslagFraTiltaksarrangor.Startdato(request.startdato, request.sluttdato)
            is FjernOppstartsdatoRequest -> ForslagFraTiltaksarrangor.FjernOppstartsdato
            is EndreAvslutningRequest -> ForslagFraTiltaksarrangor.EndreAvslutning(
                request.aarsak,
                request.harDeltatt,
                request.harFullfort,
                request.sluttdato,
            )
        }

        val forslag = ForslagFraTiltaksarrangor(
            id = UUID.randomUUID(),
            deltakerId = deltaker.id,
            opprettetAvArrangorAnsattId = ansatt.id,
            opprettet = LocalDateTime.now(),
            begrunnelse = request.begrunnelse,
            endring = endring,
            status = ForslagFraTiltaksarrangor.Status.VenterPaSvar,
        )

        erstattVentendeForslagAvSammeType(forslag)

        repository.upsert(forslag)
        meldingProducer.produce(forslag)

        log.info("Opprettet nytt forslag ${forslag.id} for deltaker ${deltaker.id}")

        return forslag
    }

    private fun erstattVentendeForslagAvSammeType(forslag: ForslagFraTiltaksarrangor) {
        val ventende = repository.getVentende(forslag) ?: return

        val erstattet = ventende.copy(
            status = ForslagFraTiltaksarrangor.Status.Erstattet(
                erstattetMedForslagId = forslag.id,
                erstattet = forslag.opprettet,
            ),
        )
        repository.delete(erstattet.id)
        meldingProducer.produce(erstattet)

        log.info("Forslag ${erstattet.id} ble erstattet av ${forslag.id}")
    }

    fun get(id: UUID) = repository.get(id)

    fun getAktiveForslag(deltakerId: UUID) = repository
        .getForDeltaker(deltakerId)
        .filter { it.status is ForslagFraTiltaksarrangor.Status.VenterPaSvar }

    fun delete(id: UUID) {
        val slettedeRader = repository.delete(id)
        if (slettedeRader > 0) {
            log.info("Slettet forslag $id")
        }
    }

    @Transactional
    fun tilbakekall(
        id: UUID,
        ansatt: AnsattDbo,
    ) {
        val opprinneligForslag = repository.get(id).getOrThrow()

        require(opprinneligForslag.status is ForslagFraTiltaksarrangor.Status.VenterPaSvar) {
            "Kan ikke tilbakekalle forslag $id med status ${opprinneligForslag.status.javaClass.simpleName}"
        }

        val tilbakekaltForslag = opprinneligForslag.copy(
            status = ForslagFraTiltaksarrangor.Status.Tilbakekalt(
                tilbakekaltAvArrangorAnsattId = ansatt.id,
                tilbakekalt = LocalDateTime.now(),
            ),
        )

        repository.delete(id)
        meldingProducer.produce(tilbakekaltForslag)

        log.info("Tilbakekalte forslag $id")
    }

    @Transactional
    fun republiserForslag(forslag: ForslagFraTiltaksarrangor) {
        meldingProducer.produce(forslag)
    }
}
