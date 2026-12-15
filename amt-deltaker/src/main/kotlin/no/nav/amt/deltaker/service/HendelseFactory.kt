package no.nav.amt.deltaker.service

import no.nav.amt.deltaker.innbygger.toHendelseDeltaker
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.repository.OpplaringKategoriseringRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.internapi.hendelse.Hendelse
import no.nav.amt.internapi.hendelse.HendelseAnsvarlig
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.person.NavAnsatt
import no.nav.amt.lib.models.person.NavEnhet
import java.time.LocalDateTime
import java.util.UUID

class HendelseFactory(
    private val deltakerHistorikkService: DeltakerHistorikkService,
) {
    /**
     * Bygger en hendelse med [navAnsatt] som ansvarlig veileder ved [navEnhet].
     * Henter deltakergrunnlaget gjennom [nyHendelse].
     */
    fun nyHendelseFraNavAnsatt(
        deltaker: Deltaker,
        navAnsatt: NavAnsatt,
        navEnhet: NavEnhet,
        endring: HendelseType,
    ): Hendelse {
        val ansvarlig = HendelseAnsvarlig.NavVeileder(
            id = navAnsatt.id,
            navIdent = navAnsatt.navIdent,
            navn = navAnsatt.navn,
            enhet = HendelseAnsvarlig.NavVeileder.Enhet(
                id = navEnhet.id,
                enhetsnummer = navEnhet.enhetsnummer,
            ),
        )

        return nyHendelse(
            deltaker = deltaker,
            ansvarlig = ansvarlig,
            endring = endring,
        )
    }

    /**
     * Bygger en veilederhendelse uten oppslag av vedtaksdato, prisinformasjon eller opplæringsvalg.
     * Disse feltene settes til null, også for enkeltplassopplæring.
     */
    fun nyMinimalHendelseFraNavAnsatt(
        deltaker: Deltaker,
        navAnsatt: NavAnsatt,
        navEnhet: NavEnhet,
        endring: HendelseType,
    ) = Hendelse(
        id = UUID.randomUUID(),
        opprettet = LocalDateTime.now(),
        deltaker = deltaker.toHendelseDeltaker(
            forsteVedtakFattet = null,
            opplaringKategoriseringValg = null,
            prisinformasjon = null,
        ),
        ansvarlig = HendelseAnsvarlig.NavVeileder(
            id = navAnsatt.id,
            navIdent = navAnsatt.navIdent,
            navn = navAnsatt.navn,
            enhet = HendelseAnsvarlig.NavVeileder.Enhet(
                id = navEnhet.id,
                enhetsnummer = navEnhet.enhetsnummer,
            ),
        ),
        payload = endring,
    )

    /**
     * Bygger en hendelse med [navAnsatt] som ansvarlig tiltakskoordinator, inkludert navnet på [navEnhet].
     * Henter deltakergrunnlaget gjennom [nyHendelse].
     */
    fun nyHendelseFraKoordinator(
        deltaker: Deltaker,
        navAnsatt: NavAnsatt,
        navEnhet: NavEnhet,
        endring: HendelseType,
    ): Hendelse {
        val ansvarlig = HendelseAnsvarlig.NavTiltakskoordinator(
            id = navAnsatt.id,
            navIdent = navAnsatt.navIdent,
            navn = navAnsatt.navn,
            enhet = HendelseAnsvarlig.NavTiltakskoordinator.Enhet(
                navn = navEnhet.navn,
                id = navEnhet.id,
                enhetsnummer = navEnhet.enhetsnummer,
            ),
        )

        return nyHendelse(
            deltaker = deltaker,
            ansvarlig = ansvarlig,
            endring = endring,
        )
    }

    /**
     * Bygger en arrangørhendelse med [navEnhet] som avsenderenhet.
     * Henter deltakergrunnlaget gjennom [nyHendelse].
     */
    fun nyHendelseForEndringFraArrangor(
        deltaker: Deltaker,
        navEnhet: NavEnhet,
        endring: HendelseType,
    ): Hendelse {
        val ansvarlig = HendelseAnsvarlig.Arrangor(
            enhet = HendelseAnsvarlig.Arrangor.Enhet(
                id = navEnhet.id,
                enhetsnummer = navEnhet.enhetsnummer,
            ),
        )

        return nyHendelse(
            deltaker = deltaker,
            ansvarlig = ansvarlig,
            endring = endring,
        )
    }

    /**
     * Bygger en hendelse med systemet som ansvarlig for en endring systemet har lov til å opprette.
     * Henter deltakergrunnlaget gjennom [nyHendelse].
     */
    fun nyHendelseFraSystem(
        deltaker: Deltaker,
        endring: HendelseType.HendelseSystemKanOpprette,
    ): Hendelse = nyHendelse(
        deltaker = deltaker,
        ansvarlig = HendelseAnsvarlig.System,
        endring = endring,
    )

    /**
     * Bygger en hendelse med ny ID og gjeldende tidspunkt, uten å publisere den.
     *
     * Henter første vedtaksdato og, for enkeltplassopplæring, prisinformasjon og opplæringsvalg.
     * Feil fra oppslagene videreføres til kalleren.
     */
    fun nyHendelse(
        deltaker: Deltaker,
        ansvarlig: HendelseAnsvarlig,
        endring: HendelseType,
    ): Hendelse {
        val forsteVedtakFattet = deltakerHistorikkService.getForsteVedtakFattet(deltaker.id)

        // for endringsvedtak er dette overflødig, men kalltreet er foreløpig for dypt til å skru dette av/på
        // bør refaktureres
        val (prisinformasjon, opplaringKategoriseringValg) = if (deltaker.gjennomforing.erEnkeltplassOpplaring) {
            Pair(
                PrisinfoRepoAdapter.hentPrisinfo(deltaker.gjennomforing.id),
                OpplaringKategoriseringRepoAdapter.hentOpplaringKategoriseringValg(deltaker.gjennomforing.id),
            )
        } else {
            Pair(null, null)
        }

        return Hendelse(
            id = UUID.randomUUID(),
            opprettet = LocalDateTime.now(),
            deltaker = deltaker.toHendelseDeltaker(
                forsteVedtakFattet = forsteVedtakFattet,
                opplaringKategoriseringValg = opplaringKategoriseringValg,
                prisinformasjon = prisinformasjon,
            ),
            ansvarlig = ansvarlig,
            payload = endring,
        )
    }
}
