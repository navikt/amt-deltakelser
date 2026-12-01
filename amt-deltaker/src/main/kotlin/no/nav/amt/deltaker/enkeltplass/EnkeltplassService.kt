package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingDecoratedRequest
import no.nav.amt.internapi.enkeltplass.OppdaterEnkeltplassKladdRequest
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import java.util.UUID

/**
 * Felles inngang til opprettelse, oppdatering og påmelding til enkeltplass.
 *
 * @param enkeltplassKladdService oppretter eller gjenbruker kladd
 * @param enkeltplassOppdateringService oppdaterer kladd og utkast
 * @param enkeltplassPameldingService deler utkast og melder deltakeren direkte på
 */
class EnkeltplassService(
    private val enkeltplassKladdService: EnkeltplassKladdService,
    private val enkeltplassOppdateringService: EnkeltplassOppdateringService,
    private val enkeltplassPameldingService: EnkeltplassPameldingService,
) {
    /**
     * Delegerer opprettelse eller gjenbruk av enkeltplasskladd til [EnkeltplassKladdService].
     *
     * @param tiltakskode tiltaket kladden gjelder
     * @param personident innbyggeren kladden opprettes for
     * @return eksisterende eller ny deltakerkladd
     */
    suspend fun opprettKladd(
        tiltakskode: Tiltakskode,
        personident: String,
    ): Deltaker = enkeltplassKladdService.opprettKladd(tiltakskode, personident)

    /**
     * Delegerer oppdatering av kladd til [EnkeltplassOppdateringService].
     *
     * @param deltakerId deltakeren kladden gjelder
     * @param oppdaterKladdRequest feltene som skal oppdateres
     */
    suspend fun oppdaterKladd(
        deltakerId: UUID,
        oppdaterKladdRequest: OppdaterEnkeltplassKladdRequest,
    ) {
        enkeltplassOppdateringService.oppdaterKladd(deltakerId, oppdaterKladdRequest)
    }

    /**
     * Delegerer oppdatering av utkast til [EnkeltplassOppdateringService].
     *
     * @param deltakerId deltakeren utkastet gjelder
     * @param decoratedRequest påmeldingsdata og Nav-ansatt og Nav-enhet som utfører endringen
     * @return den oppdaterte deltakeren med vedtaksinformasjon
     */
    suspend fun oppdaterUtkast(
        deltakerId: UUID,
        decoratedRequest: EnkeltplassPameldingDecoratedRequest,
    ): Deltaker = enkeltplassOppdateringService.oppdaterUtkast(deltakerId, decoratedRequest)

    /**
     * Delegerer deling av utkast med innbygger til [EnkeltplassPameldingService].
     *
     * @param deltakerId deltakeren utkastet gjelder
     * @param decoratedRequest påmeldingsdata og Nav-ansatt og Nav-enhet som utfører endringen
     * @return den oppdaterte deltakeren med vedtaksinformasjon
     */
    suspend fun delUtkastMedInnbygger(
        deltakerId: UUID,
        decoratedRequest: EnkeltplassPameldingDecoratedRequest,
    ): Deltaker = enkeltplassPameldingService.delUtkastMedInnbygger(deltakerId, decoratedRequest)

    /**
     * Delegerer direkte påmelding til [EnkeltplassPameldingService].
     *
     * @param deltakerId deltakeren som skal meldes på
     * @param decoratedRequest påmeldingsdata og Nav-ansatt og Nav-enhet som utfører endringen
     */
    suspend fun meldPaaDirekte(
        deltakerId: UUID,
        decoratedRequest: EnkeltplassPameldingDecoratedRequest,
    ) {
        enkeltplassPameldingService.meldPaaDirekte(deltakerId, decoratedRequest)
    }
}
