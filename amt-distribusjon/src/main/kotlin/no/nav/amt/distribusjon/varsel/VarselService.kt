package no.nav.amt.distribusjon.varsel

import kotlinx.coroutines.CancellationException
import no.nav.amt.distribusjon.digitalbruker.DigitalBrukerService
import no.nav.amt.distribusjon.hendelse.HendelseRepository
import no.nav.amt.distribusjon.hendelse.model.Hendelse
import no.nav.amt.distribusjon.varsel.model.Varsel
import no.nav.amt.internapi.hendelse.HendelseDeltaker
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.OpplaringKategoriseringType
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.utils.database.Database
import org.slf4j.LoggerFactory
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID

class VarselService(
    private val varselRepository: VarselRepository,
    private val hendelseRepository: HendelseRepository,
    private val outboxHandler: VarselOutboxHandler,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun handleHendelse(hendelse: Hendelse) {
        if (skalIkkeVarsles(hendelse)) return

        when (hendelse.payload) {
            is HendelseType.OpprettUtkast -> handleNyttVarsel(Varsel.nyOppgave(hendelse), true)

            is HendelseType.AvbrytUtkast -> inaktiverOppgave(hendelse.deltaker)

            is HendelseType.InnbyggerGodkjennUtkast -> utforOppgave(hendelse.deltaker)

            is HendelseType.ReaktiverDeltakelse,
            is HendelseType.NavGodkjennUtkast,
            is HendelseType.EnkeltplassOkonomiGodkjennUtkast,
            is HendelseType.EnkeltplassTilbakekallPrisendring,
            is HendelseType.EnkeltplassGodkjennPrisendring,
            -> {
                inaktiverOppgave(hendelse.deltaker)
                val beskjed = slaSammenMedVentendeVarsel(Varsel.nyBeskjed(hendelse))
                handleNyttVarsel(beskjed, true)
            }

            is HendelseType.EnkeltplassEndrePrisinfo -> {
                // Varsle innbygger kun når endringen er automatisk iverksatt (krever ikke godkjenning).
                // Når endringen krever godkjenning varsles innbygger først ved EnkeltplassGodkjennPrisendring.
                if (!hendelse.payload.kreverGodkjenning) {
                    inaktiverOppgave(hendelse.deltaker)
                    val beskjed = slaSammenMedVentendeVarsel(Varsel.nyBeskjed(hendelse))
                    handleNyttVarsel(beskjed, true)
                }
            }

            is HendelseType.EndreBakgrunnsinformasjon,
            is HendelseType.EndreDeltakelsesmengde,
            is HendelseType.EndreInnhold,
            is HendelseType.EndreStartdato,
            is HendelseType.EndreSluttdato,
            is HendelseType.ForlengDeltakelse,
            is HendelseType.AvsluttDeltakelse,
            is HendelseType.EndreAvslutning,
            is HendelseType.AvbrytDeltakelse,
            is HendelseType.IkkeAktuell,
            is HendelseType.LeggTilOppstartsdato,
            is HendelseType.FjernOppstartsdato,
            is HendelseType.EnkeltplassEndreOpplaringKategorisering,
            -> handleNyttVarsel(slaSammenMedVentendeVarsel(Varsel.nyBeskjed(hendelse)))

            is HendelseType.EndreUtkast,
            -> oppdaterOppgave(hendelse)

            is HendelseType.EndreSluttarsak,
            -> log.info("Oppretter ikke varsel for hendelse ${hendelse.payload::class} for deltaker ${hendelse.deltaker.id}")

            is HendelseType.DeltakerSistBesokt -> utforBeskjed(hendelse.deltaker, hendelse.payload.sistBesokt)

            is HendelseType.Avslag,
            is HendelseType.SettPaaVenteliste,
            is HendelseType.TildelPlass,
            -> handleNyttVarsel(slaSammenMedVentendeVarsel(Varsel.nyBeskjed(hendelse)), true)
        }
    }

    private fun skalIkkeVarsles(hendelse: Hendelse): Boolean {
        val alleredeVarslet = varselRepository.existsByHendelseId(hendelse.id)

        return if (alleredeVarslet) {
            log.info("Varsel for hendelse ${hendelse.id} er allerede opprettet. Oppretter ikke nytt varsel.")
            true
        } else {
            !DigitalBrukerService.skalDistribueresDigitalt(
                distribusjonskanal = hendelse.distribusjonskanal,
                erUnderManuellOppfolging = hendelse.manuellOppfolging,
            )
        }
    }

    private fun slaSammenMedVentendeVarsel(nyttVarsel: Varsel): Varsel = varselRepository
        .getVentendeVarsel(nyttVarsel.deltakerId)
        ?.merge(nyttVarsel)
        ?: nyttVarsel

    private fun handleNyttVarsel(
        varsel: Varsel,
        sendUmiddelbart: Boolean = false,
    ) {
        if (varsel.kanRevarsles || varsel.erRevarsel) {
            varselRepository.stoppRevarsler(varsel.deltakerId)
        }

        if (sendUmiddelbart) {
            sendVarsel(varsel)
        } else {
            varselRepository.upsert(varsel)
            log.info("Legger varsel ${varsel.id} klar til utsending ${varsel.aktivFra}")
        }
    }

    private fun sendVarsel(varsel: Varsel) {
        inaktiverTidligereBeskjed(varsel.deltakerId)

        val oppdatertVarsel = varsel.copy(aktivFra = nowUTC(), status = Varsel.Status.AKTIV)
        varselRepository.upsert(oppdatertVarsel)

        when (varsel.type) {
            Varsel.Type.BESKJED -> outboxHandler.opprettBeskjed(
                varsel = oppdatertVarsel,
                visEndringsmodal = skalViseHistorikkModal(oppdatertVarsel.hendelser),
            )

            Varsel.Type.OPPGAVE -> outboxHandler.opprettOppgave(oppdatertVarsel)
        }

        log.info("Sendte varsel ${varsel.id} for deltaker ${varsel.deltakerId}")
    }

    private fun ferdigstillSendtVarsel(
        varsel: Varsel,
        nyStatus: Varsel.Status,
    ) {
        if (varsel.erAktiv) {
            val revarsles = if (nyStatus == Varsel.Status.UTFORT) null else varsel.revarsles

            varselRepository.upsert(varsel.copy(aktivTil = nowUTC(), status = nyStatus, revarsles = revarsles))
            outboxHandler.inaktiver(varsel)
            log.info("Endret status på varsel ${varsel.id} til $nyStatus for deltaker ${varsel.deltakerId}")
        }
    }

    private fun inaktiverTidligereBeskjed(deltakerId: UUID) {
        val varsel = varselRepository.getAktivt(deltakerId)

        require(varsel?.type != Varsel.Type.OPPGAVE) {
            "deltaker-id $deltakerId: Kan ikke inaktivere oppgave ${varsel?.id} som om den var en beskjed"
        }

        if (varsel?.erAktiv == true) {
            ferdigstillSendtVarsel(varsel, Varsel.Status.INAKTIVERT)
        }
    }

    private fun inaktiverOppgave(deltaker: HendelseDeltaker) {
        val varsel = varselRepository.getSisteVarsel(deltaker.id, Varsel.Type.OPPGAVE) ?: return
        ferdigstillSendtVarsel(varsel, Varsel.Status.INAKTIVERT)
    }

    /**
     * Inaktiverer aktiv oppgave og oppretter en ny dersom endringen påvirker oppgaveteksten.
     * Oppgaven må fornyes ved endret arrangør fordi varselet ikke kan redigeres.
     */
    private fun oppdaterOppgave(hendelse: Hendelse) {
        val varsel = varselRepository.getSisteVarsel(
            deltakerId = hendelse.deltaker.id,
            type = Varsel.Type.OPPGAVE,
        ) ?: return

        if (!varsel.erAktiv) return

        val nyOppgave = Varsel.nyOppgave(hendelse)

        if (varsel.tekst == nyOppgave.tekst) return

        val arrangorErEndret = erEndringsvarsel(
            varsel = varsel,
            hendelse = hendelse,
        )

        val oppdatertOppgave = if (arrangorErEndret) {
            // skru av varsling for endring av arrangør på utkast
            nyOppgave.copy(erEksterntVarsel = false)
        } else {
            nyOppgave
        }

        ferdigstillSendtVarsel(
            varsel = varsel,
            nyStatus = Varsel.Status.INAKTIVERT,
        )

        // som ved første deling opprettes oppgaven med en gang, slik at brukeren raskt ser riktig arrangør.
        handleNyttVarsel(
            varsel = oppdatertOppgave,
            sendUmiddelbart = true,
        )
    }

    /**
     * Returnerer true når arrangøren eller kurstypen for FOV er endret siden forrige hendelse.
     */
    private fun erEndringsvarsel(
        varsel: Varsel,
        hendelse: Hendelse,
    ): Boolean {
        val forrigeHendelse = hendelseRepository
            .getHendelser(varsel.hendelser)
            .firstOrNull()
            ?: return false

        val arrangorErEndret = forrigeHendelse.deltaker.deltakerliste.arrangor.id !=
            hendelse.deltaker.deltakerliste.arrangor.id

        val kurstypeErEndret = hendelse.deltaker.deltakerliste.tiltak.tiltakskode ==
            Tiltakskode.NORSKOPPLAERING_GRUNNLEGGENDE_FERDIGHETER_FOV &&
            forrigeHendelse.kurstype() != hendelse.kurstype()

        return arrangorErEndret || kurstypeErEndret
    }

    /**
     * Henter valgt kurstype for FOV, eller null hvis tiltakskoden er en annen eller kurstype mangler.
     */
    private fun Hendelse.kurstype(): String? {
        val deltakerliste = deltaker.deltakerliste

        if (deltakerliste.tiltak.tiltakskode != Tiltakskode.NORSKOPPLAERING_GRUNNLEGGENDE_FERDIGHETER_FOV) {
            return null
        }

        return deltakerliste.opplaringKategoriseringValg
            ?.hentVerdier(
                representerer = OpplaringKategoriseringType.KURSTYPE_ID,
                throwIfEmpty = false,
            )?.minOrNull()
    }

    private fun utforOppgave(deltaker: HendelseDeltaker) {
        val varsel = varselRepository.getSisteVarsel(deltaker.id, Varsel.Type.OPPGAVE) ?: return
        ferdigstillSendtVarsel(varsel, Varsel.Status.UTFORT)
    }

    private fun utforBeskjed(
        deltaker: HendelseDeltaker,
        sistBesokt: ZonedDateTime,
    ) {
        val beskjeder = varselRepository.getAktiveEllerVentendeBeskjeder(deltaker.id)
        if (beskjeder.isEmpty()) {
            return
        }

        beskjeder.forEach {
            if (erBesokTidligereEnnBeskjed(sistBesokt, it)) {
                return
            }
            when (it.status) {
                Varsel.Status.VENTER_PA_UTSENDELSE -> {
                    val now = nowUTC()
                    varselRepository.upsert(
                        it.copy(
                            aktivFra = now,
                            aktivTil = now,
                            status = Varsel.Status.UTFORT,
                            revarsles = null,
                        ),
                    )
                }

                Varsel.Status.AKTIV -> ferdigstillSendtVarsel(it, Varsel.Status.UTFORT)
                else -> Unit
            }
        }

        varselRepository.stoppRevarsler(deltaker.id)
    }

    fun utlopBeskjed(varsel: Varsel) {
        require(varsel.type == Varsel.Type.BESKJED && varsel.erAktiv) {
            "Varsel må være en aktiv beskjed for å kunne utløpe. Varsel: ${varsel.id}"
        }

        require(varsel.aktivTil != null && varsel.aktivTil <= nowUTC()) {
            "Beskjed sin aktivTil må være passert for å kunne utløpe, Varsel: ${varsel.id}"
        }

        varselRepository.upsert(varsel.copy(status = Varsel.Status.UTLOPT))

        log.info("Varsel ${varsel.id} sin aktiv periode er utløpt")
    }

    private fun erBesokTidligereEnnBeskjed(
        sistBesokt: ZonedDateTime,
        sisteBeskjed: Varsel,
    ): Boolean {
        val besokForSendt = sistBesokt.withZoneSameInstant(ZoneOffset.UTC) < sisteBeskjed.aktivFra && sisteBeskjed.erAktiv
        val besokForIkkeSendt = sistBesokt.withZoneSameInstant(
            ZoneId.of("Z"),
        ) < sisteBeskjed.aktivFra.minusMinutes(Varsel.BESKJED_FORSINKELSE_MINUTTER) &&
            sisteBeskjed.venterPaUsendelse

        return besokForSendt || besokForIkkeSendt
    }

    fun sendVentendeVarsler() {
        val varsler = varselRepository.getVarslerSomSkalSendes()
        require(varsler.size == varsler.distinctBy { it.deltakerId }.size) {
            "Det finnes flere enn et ventende varsel for en eller flere deltakere"
        }

        varsler.forEach { varsel ->
            try {
                Database.transaction { sendVarsel(varsel) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("Kunne ikke sende varsel ${varsel.id} for deltaker ${varsel.deltakerId}. Forsøker igjen ved neste kjøring.", e)
            }
        }
    }

    fun sendRevarsler() {
        val varsler = varselRepository.getVarslerSomSkalRevarsles()
        val revarsler = varsler.map { slaSammenMedVentendeVarsel(Varsel.revarsel(it)) }

        Database.transaction {
            revarsler.forEach { handleNyttVarsel(it, true) }
        }
    }

    private fun skalViseHistorikkModal(hendelseIder: List<UUID>): Boolean {
        val hendelser = hendelseRepository.getHendelser(hendelseIder)
        return hendelser.firstOrNull { it.payload !is HendelseType.NavGodkjennUtkast && it.payload !is HendelseType.TildelPlass } != null
    }
}

fun nowUTC(): ZonedDateTime = ZonedDateTime.now(ZoneId.of("Z"))

fun Hendelse.skalVarslesEksternt() = when (payload) {
    is HendelseType.AvbrytUtkast,
    is HendelseType.EndreBakgrunnsinformasjon,
    is HendelseType.EndreDeltakelsesmengde,
    is HendelseType.EndreInnhold,
    is HendelseType.EnkeltplassEndreOpplaringKategorisering,
    is HendelseType.EndreSluttarsak,
    is HendelseType.EndreStartdato,
    is HendelseType.EndreUtkast,
    is HendelseType.EndreAvslutning,
    is HendelseType.ForlengDeltakelse,
    is HendelseType.InnbyggerGodkjennUtkast,
    is HendelseType.DeltakerSistBesokt,
    is HendelseType.LeggTilOppstartsdato,
    is HendelseType.FjernOppstartsdato,
    -> false

    is HendelseType.EndreSluttdato,
    is HendelseType.IkkeAktuell,
    is HendelseType.NavGodkjennUtkast,
    is HendelseType.EnkeltplassOkonomiGodkjennUtkast,
    is HendelseType.EnkeltplassEndrePrisinfo,
    is HendelseType.EnkeltplassTilbakekallPrisendring,
    is HendelseType.EnkeltplassGodkjennPrisendring,
    is HendelseType.OpprettUtkast,
    is HendelseType.AvsluttDeltakelse,
    is HendelseType.AvbrytDeltakelse,
    is HendelseType.ReaktiverDeltakelse,
    is HendelseType.SettPaaVenteliste,
    is HendelseType.TildelPlass,
    is HendelseType.Avslag,
    -> true
}
