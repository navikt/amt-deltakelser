package no.nav.amt.distribusjon.tiltakshendelse

import no.nav.amt.distribusjon.amtdeltaker.AmtDeltakerClient
import no.nav.amt.distribusjon.hendelse.model.Hendelse
import no.nav.amt.distribusjon.tiltakshendelse.model.Tiltakshendelse
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.utils.database.Database
import org.slf4j.LoggerFactory
import java.util.UUID

class TiltakshendelseService(
    private val tiltakshendelseRepository: TiltakshendelseRepository,
    private val amtDeltakerClient: AmtDeltakerClient,
    private val tiltakshendelseProducer: TiltakshendelseProducer,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        const val UTKAST_TIL_PAMELDING_TEKST = "Utkast til påmelding"
        const val PRISINFO_TIL_GODKJENNING_TEKST = "Prisendring til godkjenning"
    }

    fun handleHendelse(hendelse: Hendelse) {
        val alleredeHandtert = tiltakshendelseRepository.getByHendelseId(hendelse.id) != null

        if (alleredeHandtert) {
            log.info("Tiltakshendelse for hendelse ${hendelse.id} er allerede håndtert.")
            return
        }

        log.info("Håndterer ${hendelse.payload.javaClass} hendelse ${hendelse.id} for deltaker ${hendelse.deltaker.id}.")

        when (hendelse.payload) {
            is HendelseType.OpprettUtkast -> opprettUtkastStartHendelse(
                hendelse = hendelse,
            )

            is HendelseType.EnkeltplassEndrePrisinfo -> {
                if (hendelse.payload.kreverGodkjenning) {
                    opprettEllerOppdaterPrisendringStartHendelse(
                        hendelse = hendelse,
                    )
                }
            }

            is HendelseType.AvbrytUtkast,
            is HendelseType.InnbyggerGodkjennUtkast,
            is HendelseType.NavGodkjennUtkast,
            -> stoppHendelse(
                hendelse = hendelse,
                hendelseType = Tiltakshendelse.Type.UTKAST,
            )

            is HendelseType.EnkeltplassGodkjennPrisendring,
            is HendelseType.EnkeltplassTilbakekallPrisendring,
            -> stoppHendelse(
                hendelse = hendelse,
                hendelseType = Tiltakshendelse.Type.PRISENDRING,
            )

            else -> Unit
        }
    }

    suspend fun handleForslag(forslag: ForslagFraTiltaksarrangor) {
        when (forslag.status) {
            is ForslagFraTiltaksarrangor.Status.VenterPaSvar -> {
                val finnesAllerede = tiltakshendelseRepository.getForslagHendelse(forslag.id) != null

                if (finnesAllerede) {
                    log.info("Tiltakshendelse for forslag ${forslag.id} finnes allerede. Ignorerer duplikat VenterPaSvar.")
                    return
                }

                opprettStartHendelse(forslag)
            }

            is ForslagFraTiltaksarrangor.Status.Godkjent,
            is ForslagFraTiltaksarrangor.Status.Avvist,
            is ForslagFraTiltaksarrangor.Status.Tilbakekalt,
            is ForslagFraTiltaksarrangor.Status.Erstattet,
            -> stoppForslagHendelse(forslag.id)
        }
    }

    fun stoppForslagHendelse(forslagId: UUID) {
        val forslagHendelse = tiltakshendelseRepository.getForslagHendelse(forslagId) ?: return

        val inaktivertHendelse = forslagHendelse.copy(
            aktiv = false,
        )

        Database.transaction {
            lagreOgDistribuer(inaktivertHendelse)
        }
    }

    fun reproduser(id: UUID) {
        val tiltakshendelse = tiltakshendelseRepository.getOrThrow(id)
        tiltakshendelseProducer.produce(tiltakshendelse)
        log.info("Reproduserte tiltakshendelse $id")
    }

    fun reproduserOgSettAktivFalse(id: UUID) {
        val tiltakshendelse = tiltakshendelseRepository.getOrThrow(id)
        tiltakshendelseProducer.produce(tiltakshendelse.copy(aktiv = false))
        log.info("Reproduserte tiltakshendelse med $id og aktiv=false for deltakerId ${tiltakshendelse.deltakerId}")
    }

    private fun opprettUtkastStartHendelse(hendelse: Hendelse) {
        lagreOgDistribuer(
            hendelse.toTiltakshendelse(
                type = Tiltakshendelse.Type.UTKAST,
                tekst = UTKAST_TIL_PAMELDING_TEKST,
            ),
        )
    }

    private fun opprettEllerOppdaterPrisendringStartHendelse(hendelse: Hendelse) {
        val aktivHendelse = tiltakshendelseRepository.getAktivHendelse(
            deltakerId = hendelse.deltaker.id,
            hendelseType = Tiltakshendelse.Type.PRISENDRING,
        )

        val tiltakshendelse = aktivHendelse
            ?.copy(hendelser = aktivHendelse.hendelser.plus(hendelse.id))
            ?: hendelse.toTiltakshendelse(
                type = Tiltakshendelse.Type.PRISENDRING,
                tekst = PRISINFO_TIL_GODKJENNING_TEKST,
            )

        lagreOgDistribuer(tiltakshendelse)
    }

    private suspend fun opprettStartHendelse(forslag: ForslagFraTiltaksarrangor) {
        val deltaker = amtDeltakerClient.getDeltaker(forslag.deltakerId)

        Database.transaction {
            lagreOgDistribuer(
                forslag.toHendelse(
                    personIdent = deltaker.navBruker.personident,
                    tiltakskode = deltaker.gjennomforing.tiltakstype.tiltakskode,
                    aktiv = true,
                ),
            )
        }
    }

    private fun stoppHendelse(
        hendelse: Hendelse,
        hendelseType: Tiltakshendelse.Type,
    ) {
        val aktivHendelse = tiltakshendelseRepository.getAktivHendelse(
            deltakerId = hendelse.deltaker.id,
            hendelseType = hendelseType,
        ) ?: return

        val inaktivertHendelse = aktivHendelse.copy(
            aktiv = false,
            hendelser = aktivHendelse.hendelser.plus(hendelse.id),
        )
        lagreOgDistribuer(inaktivertHendelse)
    }

    private fun lagreOgDistribuer(tiltakshendelse: Tiltakshendelse) {
        val lagretTiltakshendelse = tiltakshendelseRepository.upsert(tiltakshendelse)
        tiltakshendelseProducer.produce(lagretTiltakshendelse)
        log.info("Upsertet tiltakshendelse ${lagretTiltakshendelse.id} for deltaker ${tiltakshendelse.deltakerId}")
    }
}

fun ForslagFraTiltaksarrangor.toHendelse(
    personIdent: String,
    tiltakskode: Tiltakskode,
    aktiv: Boolean,
) = Tiltakshendelse(
    id = UUID.randomUUID(),
    type = Tiltakshendelse.Type.FORSLAG,
    deltakerId = deltakerId,
    forslagId = id,
    hendelser = emptyList(),
    personident = personIdent,
    aktiv = aktiv,
    tekst = getForslagHendelseTekst(this),
    tiltakskode = tiltakskode,
    opprettet = opprettet,
)

fun Hendelse.toTiltakshendelse(
    type: Tiltakshendelse.Type,
    tekst: String,
): Tiltakshendelse = Tiltakshendelse(
    id = UUID.randomUUID(),
    type = type,
    deltakerId = this.deltaker.id,
    forslagId = null,
    hendelser = listOf(this.id),
    personident = this.deltaker.personident,
    aktiv = true,
    tekst = tekst,
    tiltakskode = this.deltaker.deltakerliste.tiltak.tiltakskode,
    opprettet = this.opprettet,
)

fun getForslagHendelseTekst(forslag: ForslagFraTiltaksarrangor): String {
    val forslagtekst = "Forslag:"
    return when (forslag.endring) {
        is ForslagFraTiltaksarrangor.ForlengDeltakelse -> "$forslagtekst Forleng deltakelse"
        is ForslagFraTiltaksarrangor.AvsluttDeltakelse -> "$forslagtekst Avslutt deltakelse"
        is ForslagFraTiltaksarrangor.IkkeAktuell -> "$forslagtekst Er ikke aktuell"
        is ForslagFraTiltaksarrangor.Deltakelsesmengde -> "$forslagtekst Deltakelsesmengde"
        is ForslagFraTiltaksarrangor.Startdato -> "$forslagtekst Oppstartsdato"
        is ForslagFraTiltaksarrangor.Sluttdato -> "$forslagtekst Sluttdato"
        is ForslagFraTiltaksarrangor.Sluttarsak -> "$forslagtekst Sluttårsak"
        is ForslagFraTiltaksarrangor.FjernOppstartsdato -> "$forslagtekst Fjern oppstartsdato"
        is ForslagFraTiltaksarrangor.EndreAvslutning -> "$forslagtekst Endre avslutning"
    }
}
