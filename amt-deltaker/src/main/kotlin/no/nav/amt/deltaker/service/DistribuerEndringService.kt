package no.nav.amt.deltaker.service

import no.nav.amt.deltaker.innbygger.DistribuerEndringProducer
import no.nav.amt.deltaker.innbygger.toUtkastDto
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattRepository
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.navenhet.NavEnhetRepository
import no.nav.amt.deltaker.navenhet.NavEnhetService
import no.nav.amt.deltaker.tiltaksarrangor.vurdering.VurderingService
import no.nav.amt.internapi.hendelse.HendelseAnsvarlig
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.internapi.hendelse.UtkastDto
import no.nav.amt.internapi.hendelse.toHendelseEndring
import no.nav.amt.lib.models.arrangor.melding.EndringFraArrangor
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.person.NavAnsatt
import no.nav.amt.lib.models.person.NavEnhet
import no.nav.amt.lib.models.tiltakskoordinator.EndringFraTiltakskoordinator
import no.nav.amt.lib.utils.unleash.CommonUnleashToggle
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.time.ZonedDateTime
import java.util.UUID

class DistribuerEndringService(
    private val hendelseProducer: DistribuerEndringProducer,
    private val navAnsattRepository: NavAnsattRepository,
    private val navAnsattService: NavAnsattService,
    private val navEnhetRepository: NavEnhetRepository,
    private val navEnhetService: NavEnhetService,
    private val hendelseFactory: HendelseFactory,
    private val vurderingService: VurderingService,
    private val unleashToggle: CommonUnleashToggle,
) {
    val log: Logger = LoggerFactory.getLogger(javaClass)

    suspend fun produserHendelseFraTiltaksansvarlig(
        deltaker: Deltaker,
        endring: EndringFraTiltakskoordinator,
    ) {
        val navAnsatt = navAnsattService.hentEllerOpprettNavAnsatt(endring.endretAv)
        val navEnhet = navEnhetService.hentEllerOpprettNavEnhet(endring.endretAvEnhet)

        produserHendelseFraTiltaksansvarlig(
            deltaker = deltaker,
            navAnsatt = navAnsatt,
            navEnhet = navEnhet,
            endringsType = endring.endring,
        )
    }

    /**
     * Oversetter koordinatorendringen og publiserer hendelsen med oppgitt ansatt og enhet som ansvarlig.
     * Avslag inkluderer siste arrangørvurdering. Deling med arrangør gir ingen hendelse.
     */
    fun produserHendelseFraTiltaksansvarlig(
        deltaker: Deltaker,
        navAnsatt: NavAnsatt,
        navEnhet: NavEnhet,
        endringsType: EndringFraTiltakskoordinator.Endring,
    ) {
        val hendelseType = when (endringsType) {
            EndringFraTiltakskoordinator.SettPaaVenteliste -> HendelseType.SettPaaVenteliste

            EndringFraTiltakskoordinator.TildelPlass -> HendelseType.TildelPlass

            is EndringFraTiltakskoordinator.Avslag -> HendelseType.Avslag(
                aarsak = endringsType.aarsak,
                begrunnelseFraNav = endringsType.begrunnelse,
                vurderingFraArrangor = vurderingService.getSisteForDeltaker(deltaker.id)?.let {
                    HendelseType.Avslag.Vurdering(
                        vurderingstype = it.vurderingstype,
                        begrunnelse = it.begrunnelse,
                    )
                },
            )

            EndringFraTiltakskoordinator.DelMedArrangor -> return
        }

        hendelseProducer.produce(
            hendelse = hendelseFactory.nyHendelseFraKoordinator(
                deltaker = deltaker,
                navAnsatt = navAnsatt,
                navEnhet = navEnhet,
                endring = hendelseType,
            ),
        )
    }

    /**
     * Publiserer en deltakerendring med veilederen som ansvarlig.
     * Ved reaktivering inkluderes deltakerens nåværende utkast i hendelsesinnholdet.
     */
    fun hendelseForDeltakerEndring(
        deltakerEndring: DeltakerEndring,
        deltaker: Deltaker,
        navAnsatt: NavAnsatt,
        navEnhet: NavEnhet,
    ) {
        val endring: HendelseType = if (deltakerEndring.endring is DeltakerEndring.Endring.ReaktiverDeltakelse) {
            deltakerEndring.toHendelseEndring(
                utkast = deltaker.toUtkastDto(),
                deltakerStatus = deltaker.status.type,
            )
        } else {
            deltakerEndring.toHendelseEndring(deltakerStatus = deltaker.status.type)
        }

        hendelseProducer.produce(
            hendelseFactory.nyHendelseFraNavAnsatt(
                deltaker = deltaker,
                navAnsatt = navAnsatt,
                navEnhet = navEnhet,
                endring = endring,
            ),
        )
    }

    /**
     * Publiserer en arrangørendring med enheten fra siste vedtaksendring som avsender.
     * Bruker oppfølgingsenheten dersom vedtaksinformasjon mangler, og feiler hvis begge mangler.
     */
    fun hendelseForEndringFraArrangor(
        endringFraArrangor: EndringFraArrangor,
        deltaker: Deltaker,
    ) {
        val navEnhet = getNavEnhet(deltaker)
        val endring = endringFraArrangor.toHendelseEndring()

        hendelseProducer.produce(
            hendelseFactory.nyHendelseForEndringFraArrangor(
                deltaker = deltaker,
                navEnhet = navEnhet,
                endring = endring,
            ),
        )
    }

    private fun getNavEnhet(deltaker: Deltaker): NavEnhet {
        val navEnhetId: UUID? = deltaker.navBruker.navEnhetId

        return when {
            deltaker.vedtaksinformasjon != null ->
                navEnhetRepository.getOrThrow(deltaker.vedtaksinformasjon.sistEndretAvEnhet)

            navEnhetId != null -> {
                log.info("Deltaker mangler vedtaksinformasjon, bruker oppfølgingsenhet som avsender")
                navEnhetRepository.getOrThrow(navEnhetId)
            }

            else ->
                throw IllegalStateException(
                    "Kan ikke produsere hendelse for endring fra arrangør for deltaker uten vedtak og uten oppfølgingsenhet, id ${deltaker.id}",
                )
        }
    }

    fun hendelseForUtkastGodkjentAvInnbygger(deltaker: Deltaker) {
        val vedtak = deltaker.vedtaksinformasjon ?: throw IllegalStateException(
            "Kan ikke produsere hendelse for utkast godkjent av innbygger for deltaker ${deltaker.id} uten vedtak",
        )

        val navAnsatt = navAnsattRepository.getOrThrow(vedtak.sistEndretAv)
        val navEnhet = navEnhetRepository.getOrThrow(vedtak.sistEndretAvEnhet)

        produceHendelseForUtkast(
            deltaker = deltaker,
            navAnsatt = navAnsatt,
            enhet = navEnhet,
        ) { utkastDto -> HendelseType.InnbyggerGodkjennUtkast(utkastDto) }
    }

    /**
     * Bygger og publiserer [endring] med [navAnsatt] som ansvarlig veileder ved [enhet].
     * Hendelsen får deltakergrunnlag fra [HendelseFactory.nyHendelseFraNavAnsatt].
     */
    fun produceHendelse(
        deltaker: Deltaker,
        navAnsatt: NavAnsatt,
        enhet: NavEnhet,
        endring: HendelseType,
    ) {
        hendelseProducer.produce(
            hendelseFactory.nyHendelseFraNavAnsatt(
                deltaker = deltaker,
                navAnsatt = navAnsatt,
                navEnhet = enhet,
                endring = endring,
            ),
        )
    }

    /**
     * Publiserer tilbakekall av [prisinformasjonId] med veilederen som ansvarlig.
     * Henter ikke vedtaksdato, prisinformasjon eller opplæringsvalg.
     */
    fun produserHendelseForTilbakekallPrisendring(
        deltaker: Deltaker,
        navAnsatt: NavAnsatt,
        navEnhet: NavEnhet,
        prisinformasjonId: UUID,
    ) {
        hendelseProducer.produce(
            hendelseFactory.nyMinimalHendelseFraNavAnsatt(
                deltaker = deltaker,
                navAnsatt = navAnsatt,
                navEnhet = navEnhet,
                endring = HendelseType.EnkeltplassTilbakekallPrisendring(prisinformasjonId),
            ),
        )
    }

    /**
     * Lager hendelsesinnhold fra deltakerens nåværende utkast med [block].
     * Publiserer hendelsen med [navAnsatt] som ansvarlig veileder ved [enhet].
     */
    fun produceHendelseForUtkast(
        deltaker: Deltaker,
        navAnsatt: NavAnsatt,
        enhet: NavEnhet,
        block: (it: UtkastDto) -> HendelseType,
    ) {
        val endring = block(deltaker.toUtkastDto())
        hendelseProducer.produce(
            hendelseFactory.nyHendelseFraNavAnsatt(
                deltaker = deltaker,
                navAnsatt = navAnsatt,
                navEnhet = enhet,
                endring = endring,
            ),
        )
    }

    /**
     * Lager hendelsesinnhold fra deltakerens nåværende utkast med [block].
     * Publiserer hendelsen med systemet som ansvarlig.
     */
    fun hendelseFraSystem(
        deltaker: Deltaker,
        block: (it: UtkastDto) -> HendelseType.HendelseSystemKanOpprette,
    ) {
        val endring = block(deltaker.toUtkastDto())
        hendelseProducer.produce(
            hendelseFactory.nyHendelseFraSystem(
                deltaker = deltaker,
                endring = endring,
            ),
        )
    }

    /**
     * Publiserer [sistBesokt] med deltakeren som ansvarlig når Komet er master for tiltakstypen.
     * Tillater publisering utenfor en transaksjon uten transaksjonsvarsel.
     */
    fun hendelseForSistBesokt(
        deltaker: Deltaker,
        sistBesokt: ZonedDateTime,
    ) {
        // hvis ikke Komet er master for tiltakskode
        if (!unleashToggle.erKometMasterForTiltakstype(deltaker.gjennomforing.tiltakstype.tiltakskode)) return

        val ansvarlig = HendelseAnsvarlig.Deltaker(
            id = deltaker.id,
            navn = deltaker.navBruker.fulltNavn,
        )

        val hendelse = hendelseFactory.nyHendelse(
            deltaker = deltaker,
            ansvarlig = ansvarlig,
            endring = HendelseType.DeltakerSistBesokt(sistBesokt),
        )

        hendelseProducer.produce(
            hendelse = hendelse,
            suppressOutsideTxWarning = true, // OK at denne kalles utenfor transaksjon
        )
    }
}
