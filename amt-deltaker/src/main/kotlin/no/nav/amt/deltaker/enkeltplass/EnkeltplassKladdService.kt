package no.nav.amt.deltaker.enkeltplass

import no.nav.amt.deltaker.innbygger.NavBrukerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.DeltakerStatusRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.repository.dbo.DeltakerKladdUpsertDbo
import no.nav.amt.deltaker.repository.dbo.GjennomforingInsertDbo
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.tiltak.TiltakRepository
import no.nav.amt.deltaker.utils.DeltakerUtils.nyDeltakerStatus
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltakerliste.GjennomforingPameldingType
import no.nav.amt.lib.models.deltakerliste.GjennomforingStatusType
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.Oppstartstype
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakstype
import no.nav.amt.lib.utils.database.Database
import java.util.UUID

class EnkeltplassKladdService(
    private val deltakerRepository: DeltakerRepository,
    private val deltakerService: DeltakerService,
    private val gjennomforingRepository: GjennomforingRepository,
    private val navBrukerService: NavBrukerService,
    private val tiltakRepository: TiltakRepository,
) {
    /**
     * Returnerer innbyggerens eksisterende kladd for enkeltplass med den angitte tiltakskoden.
     * Finnes ingen slik kladd, opprettes en ny gjennomføring og deltaker med status KLADD.
     *
     * Henter Nav-bruker og tiltakstype før gjennomføring, deltakerkladd og KLADD-status lagres
     * i én transaksjon. Den nye deltakeren hentes gjennom [DeltakerService] etter transaksjonen.
     * Feil fra oppslag eller lagring videreføres til kalleren.
     *
     * @throws NoSuchElementException hvis tiltakstypen ikke finnes
     */
    suspend fun opprettKladd(
        tiltakskode: Tiltakskode,
        personident: String,
    ): Deltaker {
        val eksisterendeKladd = deltakerRepository.getKladd(
            personident = personident,
            tiltakskode = tiltakskode,
        )

        eksisterendeKladd
            ?.takeIf { it.erEnkeltplass }
            ?.let { return it }

        val navBruker = navBrukerService.get(personident).getOrThrow()
        val tiltakstype = tiltakRepository.get(tiltakskode)
            ?: throw NoSuchElementException("Fant ikke tiltakstype ${tiltakskode.name}")

        val gjennomforing = lagGjennomforing(tiltakstype)
        val kladdDbo = lagDeltakerKladd(
            navBrukerId = navBruker.personId,
            gjennomforingId = gjennomforing.id,
            ledetekst = tiltakstype.innhold?.ledetekst,
        )

        lagreKladd(gjennomforing, kladdDbo)

        return deltakerService.getOrThrow(kladdDbo.id)
    }

    /** Bygger en ny gjennomføring for enkeltplass med kladdstatus. */
    private fun lagGjennomforing(tiltakstype: Tiltakstype): GjennomforingInsertDbo = GjennomforingInsertDbo(
        id = UUID.randomUUID(),
        type = GjennomforingType.Enkeltplass,
        tiltakId = tiltakstype.id,
        navn = tiltakstype.navn,
        status = GjennomforingStatusType.KLADD,
        apentForPamelding = false,
        oppstart = Oppstartstype.ENKELTPLASS,
        pameldingstype = GjennomforingPameldingType.TRENGER_GODKJENNING,
    )

    /** Bygger en deltakerkladd med tomt deltakelsesinnhold for den nye gjennomføringen. */
    private fun lagDeltakerKladd(
        navBrukerId: UUID,
        gjennomforingId: UUID,
        ledetekst: String?,
    ): DeltakerKladdUpsertDbo = DeltakerKladdUpsertDbo(
        id = UUID.randomUUID(),
        navBrukerId = navBrukerId,
        gjennomforingId = gjennomforingId,
        bakgrunnsinformasjon = null,
        deltakelsesinnhold = Deltakelsesinnhold(ledetekst, emptyList()),
        kilde = Kilde.KOMET,
        erManueltDeltMedArrangor = false,
    )

    /** Lagrer gjennomføring, deltakerkladd og KLADD-status i samme transaksjon. */
    private fun lagreKladd(
        gjennomforing: GjennomforingInsertDbo,
        kladdDbo: DeltakerKladdUpsertDbo,
    ) {
        Database.transaction {
            gjennomforingRepository.upsert(gjennomforing)
            deltakerRepository.upsertKladd(kladdDbo)
            DeltakerStatusRepository.lagreStatus(
                deltakerId = kladdDbo.id,
                deltakerStatus = nyDeltakerStatus(DeltakerStatus.Type.KLADD),
            )
        }
    }
}
