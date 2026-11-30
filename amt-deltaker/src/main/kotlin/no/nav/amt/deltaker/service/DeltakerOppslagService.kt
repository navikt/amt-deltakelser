package no.nav.amt.deltaker.service

import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorService
import java.util.UUID

/**
 * Henter deltakere med arrangøropplysninger tilpasset brev, varsler og visning.
 *
 * @param deltakerRepository henter de lagrede deltakerne
 * @param arrangorService finner funksjonell arrangør og visningsnavn for gjennomføringen
 */
class DeltakerOppslagService(
    private val deltakerRepository: DeltakerRepository,
    private val arrangorService: ArrangorService,
) {
    /**
     * Henter én deltaker og tilpasser arrangøropplysningene.
     *
     * @param deltakerId ID-en til deltakeren som skal hentes
     * @return deltakeren med arrangøropplysninger tilpasset brev, varsler og visning
     * @throws NoSuchElementException hvis deltakeren ikke finnes
     */
    fun getOrThrow(deltakerId: UUID): Deltaker {
        val deltaker = deltakerRepository.get(deltakerId)
            ?: throw NoSuchElementException("Fant ikke deltaker med id $deltakerId")

        return medTilpassetArrangornavn(deltaker)
    }

    /**
     * Henter personens deltakere og tilpasser arrangøropplysningene for hver deltaker.
     *
     * @param personIdent personidenten deltakerne tilhører
     * @return deltakere i samme rekkefølge som fra repositoryet, eller en tom liste
     */
    fun getFlereForPerson(personIdent: String): List<Deltaker> {
        val deltakere = deltakerRepository.getFlereForPerson(personIdent)
        return deltakere.map { medTilpassetArrangornavn(it) }
    }

    /**
     * Kombinerer navnet fra funksjonell arrangør med eventuell lagret arrangøridentitet.
     *
     * Mangler lagret arrangør, brukes den funksjonelle arrangøren som helhet.
     * Mangler funksjonell arrangør, settes arrangøren til null.
     *
     * @param deltaker deltakeren som skal få tilpassede arrangøropplysninger
     * @return en kopi av deltakeren med tilpassede arrangøropplysninger
     */
    private fun medTilpassetArrangornavn(deltaker: Deltaker): Deltaker {
        val arrangor = arrangorService.getFunksjonellArrangorForGjennomforing(
            gjennomforing = deltaker.gjennomforing,
        )

        return deltaker.copy(
            gjennomforing = deltaker.gjennomforing.copy(
                arrangor = arrangor?.let { deltaker.gjennomforing.arrangor?.copy(navn = arrangor.navn) ?: arrangor },
            ),
        )
    }
}
