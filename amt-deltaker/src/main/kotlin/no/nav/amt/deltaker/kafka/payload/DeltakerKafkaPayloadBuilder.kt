package no.nav.amt.deltaker.kafka.payload

import no.nav.amt.deltaker.extensions.getStatustekst
import no.nav.amt.deltaker.extensions.getVisningsnavn
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattRepository
import no.nav.amt.deltaker.navenhet.NavEnhetRepository
import no.nav.amt.deltaker.service.DeltakerHistorikkService
import no.nav.amt.deltaker.tiltaksarrangor.vurdering.VurderingRepository
import no.nav.amt.lib.models.arrangor.melding.Vurderingstype
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltaker.Vurdering
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.Deltakelsesmengde
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.Deltakelsesmengde.Companion.EMPTY_DELTAKELSESPROSENT
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengder
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengderMedFallback
import no.nav.amt.lib.models.deltaker.extensions.getInnsoktDato
import no.nav.amt.lib.models.deltaker.extensions.getInnsoktDatoFraImportertDeltaker
import no.nav.amt.lib.models.kafka.DeltakerKafkaPayload
import no.nav.amt.lib.models.kafka.DeltakerStatusPayload
import no.nav.amt.lib.models.kafka.DeltakerlistePayload
import no.nav.amt.lib.models.kafka.Kontaktinformasjon
import no.nav.amt.lib.models.kafka.Navn
import no.nav.amt.lib.models.kafka.Personalia
import no.nav.amt.lib.models.kafka.Tiltak
import java.time.LocalDate

/**
 * Bygger deltakerpayload for V1, ekstern V1 og V2.
 *
 * Henter historikk og nødvendige opplysninger om vurderinger, Nav-ansatt og Nav-enhet.
 * Klassen bygger payloadene, men publiserer dem ikke til Kafka.
 *
 * @param navAnsattRepository oppslag av deltakerens Nav-veileder
 * @param navEnhetRepository oppslag av oppfølgingsenhet og veilederens enhet
 * @param deltakerHistorikkService henting av historikk for datoer, mengder og endringsmetadata
 * @param vurderingRepository henting av arrangørvurderinger til V2
 */
class DeltakerKafkaPayloadBuilder(
    private val navAnsattRepository: NavAnsattRepository,
    private val navEnhetRepository: NavEnhetRepository,
    private val deltakerHistorikkService: DeltakerHistorikkService,
    private val vurderingRepository: VurderingRepository,
) {
    /**
     * Bygger intern V1-payload med registreringstidspunkt fra historikken.
     *
     * Deltakelsesmengder tas bare med for tiltakstyper som har mengder. Mengdeberegningen
     * bruker fallback til 100 prosent for endringer uten prosent og avgrenser mot deltakerens datoer.
     *
     * @param deltaker deltakeren som skal mappes
     * @return deltakerens interne V1-payload
     * @throws IllegalStateException hvis historikken mangler innsøkingstidspunkt
     */
    fun buildDeltakerV1Record(deltaker: Deltaker): DeltakerV1Dto {
        val deltakerhistorikk = deltakerHistorikkService.getForDeltaker(deltaker.id)
        val innsoktDato = deltakerhistorikk.getInnsoktDato()
            ?: throw IllegalStateException("Skal ikke produsere deltaker som mangler vedtak til topic")

        return DeltakerV1Dto(
            id = deltaker.id,
            gjennomforingId = deltaker.gjennomforing.id,
            personIdent = deltaker.navBruker.personident,
            startDato = deltaker.startdato,
            sluttDato = deltaker.sluttdato,
            status = DeltakerV1Dto.DeltakerStatusDto(
                type = deltaker.status.type,
                statusTekst = deltaker.status.type.getStatustekst(),
                aarsak = deltaker.status.aarsak?.type,
                aarsakTekst = deltaker.status.aarsak?.let {
                    DeltakerStatus
                        .Aarsak(type = it.type, beskrivelse = deltaker.status.aarsak?.beskrivelse)
                        .getVisningsnavn()
                },
                opprettetDato = deltaker.status.opprettet,
            ),
            registrertDato = innsoktDato,
            dagerPerUke = deltaker.dagerPerUke,
            prosentStilling = deltaker.deltakelsesprosent,
            endretDato = maxOf(deltaker.status.opprettet, deltaker.sistEndret),
            kilde = deltaker.kilde,
            innhold = deltaker.deltakelsesinnhold?.let(DeltakelsesinnholdKafkaMapper::buildV1),
            deltakelsesmengder = getDeltakelsesmengder(
                deltaker = deltaker,
                historikk = deltakerhistorikk,
            ).toDeltakelsesmengdeV1Dto(),
        )
    }

    /**
     * Bygger ekstern V1-payload med registreringstidspunkt fra historikken.
     *
     * Henter veileder og eventuell veilederenhet når deltakeren har veileder.
     * Mengder beregnes for alle tiltakstyper, uten prosentfallback, og avgrenses mot deltakerens datoer.
     *
     * @param deltaker deltakeren som skal mappes
     * @return deltakerens eksterne V1-payload
     * @throws IllegalStateException hvis historikken mangler innsøkingstidspunkt
     */
    fun buildDeltakerEksternV1Record(deltaker: Deltaker): DeltakerEksternV1Dto {
        val deltakerhistorikk = deltakerHistorikkService.getForDeltaker(deltaker.id)
        val innsoktDato = deltakerhistorikk.getInnsoktDato()
            ?: throw IllegalStateException("Skal ikke produsere deltaker som mangler vedtak til topic")

        return DeltakerEksternV1Dto(
            id = deltaker.id,
            gjennomforingId = deltaker.gjennomforing.id,
            personIdent = deltaker.navBruker.personident,
            navVeileder = deltaker.navBruker.navVeilederId?.let { navVeilederId ->
                val navVeileder = navAnsattRepository.getOrThrow(navVeilederId)
                // Usikker på hvorfor navEnhetId kan være null her.
                // Fant endel caser av at navEnhetId er null for aktive deltakelser i prod
                val enhetsnummer = navVeileder.navEnhetId
                    ?.let { navEnhetRepository.getOrThrow(it) }
                    ?.enhetsnummer

                DeltakerEksternV1Dto.NavVeilederDto(
                    enhetsnummer = enhetsnummer,
                    navIdent = navVeileder.navIdent,
                )
            },
            startDato = deltaker.startdato,
            sluttDato = deltaker.sluttdato,
            status = DeltakerEksternV1Dto.StatusDto(
                type = deltaker.status.type,
                tekst = deltaker.status.type.getStatustekst(),
                aarsak = DeltakerEksternV1Dto.AarsakDto(
                    type = deltaker.status.aarsak?.type,
                    beskrivelse = deltaker.status.aarsak?.let {
                        DeltakerStatus
                            .Aarsak(type = it.type, beskrivelse = deltaker.status.aarsak?.beskrivelse)
                            .getVisningsnavn()
                    },
                ),
                opprettetTidspunkt = deltaker.status.opprettet,
            ),
            registrertTidspunkt = innsoktDato,
            endretTidspunkt = maxOf(deltaker.status.opprettet, deltaker.sistEndret),
            kilde = deltaker.kilde,
            innhold = deltaker.deltakelsesinnhold?.let(DeltakelsesinnholdKafkaMapper::buildEksternV1),
            deltakelsesmengder = getDeltakelsesmengder(
                deltaker = deltaker,
                historikk = deltakerhistorikk,
                isForDeltakerExternalTopic = true,
            ).toDeltakelsesmengdeEksternV1Dto(),
            deltakelsesprosent = deltaker.deltakelsesprosent,
            dagerPerUke = deltaker.dagerPerUke,
        )
    }

    /**
     * Bygger V2-payload med full historikk, arrangørvurderinger og endringsmetadata.
     *
     * Henter eventuell oppfølgingsenhet og Nav-veileder. Endringsmetadata bygges av
     * [DeltakerSisteEndringMapper] og brukes både i toppnivåfeltene og i `sisteEndring`.
     *
     * @param deltaker deltakeren som skal mappes
     * @param forcedUpdate verdi som videresendes uendret i payloadens `forcedUpdate`-felt
     * @return deltakerens V2-payload
     * @throws IllegalStateException hvis historikken mangler innsøkingstidspunkt, eller hvis en
     * deltaker med kilde KOMET verken har vedtak eller innsøking på felles oppstart i historikken
     */
    fun buildDeltakerV2Record(
        deltaker: Deltaker,
        forcedUpdate: Boolean? = false,
    ): DeltakerKafkaPayload {
        val deltakerhistorikk = deltakerHistorikkService.getForDeltaker(deltaker.id)
        val vurderinger = vurderingRepository.getForDeltaker(deltaker.id)
        val innsoktDato = deltakerhistorikk.getInnsoktDato()
            ?: throw IllegalStateException("Kan ikke produsere deltaker ${deltaker.id} som mangler vedtak til topic")

        val navEnhet = deltaker.navBruker.navEnhetId?.let { navEnhetRepository.getOrThrow(it) }
        val navAnsatt = deltaker.navBruker.navVeilederId?.let { navAnsattRepository.getOrThrow(it) }

        if (deltaker.kilde == Kilde.KOMET &&
            deltakerhistorikk.filterIsInstance<DeltakerHistorikk.Vedtak>().isEmpty() &&
            deltakerhistorikk.filterIsInstance<DeltakerHistorikk.InnsokPaaFellesOppstart>().isEmpty()
        ) {
            throw IllegalStateException(
                "Deltaker ${deltaker.id} med kilde ${Kilde.KOMET} må ha minst ett vedtak eller være søkt inn for å produseres til topic",
            )
        }

        val sisteEndring = DeltakerSisteEndringMapper.build(deltakerhistorikk, deltaker.sistEndret)

        return DeltakerKafkaPayload(
            id = deltaker.id,
            deltakerlisteId = deltaker.gjennomforing.id,
            deltakerliste = DeltakerlistePayload(
                id = deltaker.gjennomforing.id,
                navn = deltaker.gjennomforing.navn,
                gjennomforingstype = deltaker.gjennomforing.gjennomforingstype,
                tiltak = Tiltak(
                    navn = deltaker.gjennomforing.tiltakstype.navn,
                    tiltakskode = deltaker.gjennomforing.tiltakstype.tiltakskode,
                ),
                startdato = deltaker.gjennomforing.startDato,
                sluttdato = deltaker.gjennomforing.sluttDato,
                oppstartstype = deltaker.gjennomforing.oppstart,
            ),
            personalia = Personalia(
                personId = deltaker.navBruker.personId,
                personident = deltaker.navBruker.personident,
                navn = Navn(
                    fornavn = deltaker.navBruker.fornavn,
                    mellomnavn = deltaker.navBruker.mellomnavn,
                    etternavn = deltaker.navBruker.etternavn,
                ),
                kontaktinformasjon = Kontaktinformasjon(
                    telefonnummer = deltaker.navBruker.telefon,
                    epost = deltaker.navBruker.epost,
                ),
                skjermet = deltaker.navBruker.erSkjermet,
                adresse = deltaker.navBruker.adresse,
                adressebeskyttelse = deltaker.navBruker.adressebeskyttelse,
            ),
            status = DeltakerStatusPayload(
                id = deltaker.status.id,
                type = deltaker.status.type,
                aarsak = deltaker.status.aarsak?.type,
                aarsaksbeskrivelse = deltaker.status.aarsak?.beskrivelse,
                gyldigFra = deltaker.status.gyldigFra,
                opprettetDato = deltaker.status.opprettet,
            ),
            dagerPerUke = deltaker.dagerPerUke,
            prosentStilling = deltaker.deltakelsesprosent?.toDouble(),
            oppstartsdato = deltaker.startdato,
            sluttdato = deltaker.sluttdato,
            innsoktDato = innsoktDato.toLocalDate(),
            forsteVedtakFattet = deltakerhistorikk.getForsteVedtakFattet(),
            bestillingTekst = deltaker.bakgrunnsinformasjon,
            navKontor = navEnhet?.navn,
            navVeileder = navAnsatt,
            deltarPaKurs = deltaker.deltarPaKurs(),
            kilde = deltaker.kilde,
            innhold = deltaker.deltakelsesinnhold,
            historikk = deltakerhistorikk,
            vurderingerFraArrangor = vurderinger.toDto(),
            sistEndret = deltaker.sistEndret,
            sistEndretAv = sisteEndring?.utfortAvNavAnsattId,
            sistEndretAvEnhet = sisteEndring?.navEnhetId,
            forcedUpdate = forcedUpdate,
            erManueltDeltMedArrangor = deltaker.erManueltDeltMedArrangor,
            oppfolgingsperioder = deltaker.navBruker.oppfolgingsperioder,
            sisteEndring = sisteEndring,
        )
    }

    private fun List<Vurdering>.toDto() = this.map {
        no.nav.amt.lib.models.arrangor.melding.Vurdering(
            id = it.id,
            deltakerId = it.deltakerId,
            opprettetAvArrangorAnsattId = it.opprettetAvArrangorAnsattId,
            opprettet = it.gyldigFra,
            vurderingstype = Vurderingstype.valueOf(it.vurderingstype.name),
            begrunnelse = it.begrunnelse,
        )
    }

    private fun Deltakelsesinnhold.toDeltakelsesinnholdDto() = DeltakerV1Dto.DeltakelsesinnholdDto(
        ledetekst = ledetekst,
        innhold = innhold.filter { it.valgt }.map {
            DeltakerV1Dto.InnholdDto(
                tekst = it.tekst,
                innholdskode = it.innholdskode,
            )
        },
    )

    private fun Deltakelsesinnhold.toDeltakelseEksternV1InnholdDto() = DeltakerEksternV1Dto.DeltakelsesinnholdDto(
        ledetekst = ledetekst,
        valgtInnhold = innhold.filter { it.valgt }.map {
            DeltakerEksternV1Dto.InnholdDto(
                tekst = if (it.erFritekstInnholdsElement) it.beskrivelse!! else it.tekst,
                innholdskode = it.innholdskode,
            )
        },
    )

    private fun List<DeltakerHistorikk>.getForsteVedtakFattet(): LocalDate? {
        getInnsoktDatoFraImportertDeltaker()?.let { return it }

        val vedtak = filterIsInstance<DeltakerHistorikk.Vedtak>().map { it.vedtak }
        val forsteVedtak = vedtak.minByOrNull { it.opprettet }

        return forsteVedtak?.fattet?.toLocalDate()
    }

    private fun getDeltakelsesmengder(
        deltaker: Deltaker,
        historikk: List<DeltakerHistorikk>,
        isForDeltakerExternalTopic: Boolean = false,
    ): List<Deltakelsesmengde> {
        val skalBeregneDeltakelsesmengder = isForDeltakerExternalTopic || deltaker.gjennomforing.tiltakstype.harDeltakelsesmengde

        if (!skalBeregneDeltakelsesmengder) return emptyList()

        val mengder = if (isForDeltakerExternalTopic) {
            historikk.toDeltakelsesmengder(isForDeltakerExternalTopic = true)
        } else {
            historikk.toDeltakelsesmengderMedFallback()
        }

        return deltaker.startdato
            ?.let {
                mengder.periode(
                    fraOgMed = deltaker.startdato,
                    tilOgMed = deltaker.sluttdato,
                )
            }
            ?: mengder
    }

    private fun List<Deltakelsesmengde>.toDeltakelsesmengdeV1Dto(): List<DeltakerV1Dto.DeltakelsesmengdeDto> = this.map {
        DeltakerV1Dto.DeltakelsesmengdeDto(
            // toDeltakelsesmengderMedFallback() setter 100 % for endringer uten prosent
            // og filtrerer bort vedtak/import uten prosent. Derfor er verdien ikke null her.
            deltakelsesprosent = requireNotNull(it.deltakelsesprosent),
            dagerPerUke = it.dagerPerUke,
            gyldigFra = it.gyldigFra,
            opprettet = it.opprettet,
        )
    }

    private fun List<Deltakelsesmengde>.toDeltakelsesmengdeEksternV1Dto(): List<DeltakerEksternV1Dto.DeltakelsesmengdeDto> = this.map {
        DeltakerEksternV1Dto.DeltakelsesmengdeDto(
            deltakelsesprosent = it.deltakelsesprosent?.takeIf { prosent -> prosent > EMPTY_DELTAKELSESPROSENT },
            dagerPerUke = it.dagerPerUke,
            gyldigFraDato = it.gyldigFra,
            opprettetTidspunkt = it.opprettet,
        )
    }
}
