package no.nav.amt.deltaker.kafka.dto

import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import no.nav.amt.deltaker.kafka.payload.DeltakerEksternV1Dto
import no.nav.amt.deltaker.kafka.payload.DeltakerKafkaPayloadBuilder
import no.nav.amt.deltaker.kafka.payload.DeltakerV1Dto
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattRepository
import no.nav.amt.deltaker.navenhet.NavEnhetRepository
import no.nav.amt.deltaker.navenhet.NavEnhetService
import no.nav.amt.deltaker.service.DeltakerHistorikkService
import no.nav.amt.deltaker.tiltaksarrangor.vurdering.VurderingRepository
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerEndring
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagTiltakstype
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Innhold
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltaker.Vedtak
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengder
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.models.kafka.SisteEndring
import no.nav.amt.lib.models.person.NavAnsatt
import no.nav.amt.lib.models.person.NavEnhet
import no.nav.amt.lib.testing.utils.TestData.lagImportertFraArena
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavBruker
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate

class DeltakerKafkaPayloadBuilderTest {
    val navAnsattRepository = mockk<NavAnsattRepository>()
    val navEnhetRepository = mockk<NavEnhetRepository>()
    val navEnhetService = mockk<NavEnhetService>()

    val deltakerHistorikkService = mockk<DeltakerHistorikkService>()
    val vurderingRepository = mockk<VurderingRepository>()
    val deltakerKafkaPayloadBuilder = DeltakerKafkaPayloadBuilder(
        navAnsattRepository = navAnsattRepository,
        navEnhetRepository = navEnhetRepository,
        deltakerHistorikkService = deltakerHistorikkService,
        vurderingRepository = vurderingRepository,
    )
    val navEnhet: NavEnhet = lagNavEnhet()
    val veileder: NavAnsatt = lagNavAnsatt(navEnhetId = navEnhet.id)

    var deltaker: Deltaker = lagDeltaker(
        status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
        startdato = LocalDate.now().minusMonths(1),
        sluttdato = LocalDate.now().plusMonths(3),
        gjennomforing = lagDeltakerliste(
            tiltakstype = lagTiltakstype(tiltakskode = Tiltakskode.ARBEIDSFORBEREDENDE_TRENING),
        ),
        navBruker = lagNavBruker(navVeilederId = veileder.id, navEnhetId = navEnhet.id),
    )
    var vedtak: Vedtak = lagVedtak(
        deltakerVedVedtak = deltaker,
        fattet = deltaker.sistEndret.minusMonths(3),
        opprettetAv = veileder,
        opprettetAvEnhet = navEnhet,
    )
    val historikk: MutableList<DeltakerHistorikk> = mutableListOf(DeltakerHistorikk.Vedtak(vedtak))

    @BeforeEach
    fun init() {
        every { deltakerHistorikkService.getForDeltaker(deltaker.id) } returns historikk
        every { navAnsattRepository.getOrThrow(veileder.id) } returns veileder
        every { navEnhetRepository.getOrThrow(navEnhet.id) } returns navEnhet
    }

    @Test
    fun `V1 og ekstern V1 bruker innholdsmapperne med ulik friteksthåndtering`() {
        // Arrange
        val innhold = Deltakelsesinnhold(
            "Ledetekst",
            listOf(
                Innhold("Ikke valgt", "ikke-valgt", false, null),
                Innhold.createFritekstInnhold("Valgt fritekst"),
                Innhold("Valgt", "valgt", true, null),
            ),
        )
        val deltakerMedInnhold = deltaker.copy(deltakelsesinnhold = innhold)

        // Act
        val v1 = deltakerKafkaPayloadBuilder.buildDeltakerV1Record(deltakerMedInnhold)
        val eksternV1 = deltakerKafkaPayloadBuilder.buildDeltakerEksternV1Record(deltakerMedInnhold)

        // Assert
        v1.innhold shouldBe DeltakerV1Dto.DeltakelsesinnholdDto(
            "Ledetekst",
            listOf(DeltakerV1Dto.InnholdDto("Annet", "annet"), DeltakerV1Dto.InnholdDto("Valgt", "valgt")),
        )
        eksternV1.innhold shouldBe DeltakerEksternV1Dto.DeltakelsesinnholdDto(
            "Ledetekst",
            listOf(DeltakerEksternV1Dto.InnholdDto("Valgt fritekst", "annet"), DeltakerEksternV1Dto.InnholdDto("Valgt", "valgt")),
        )
    }

    @Test
    fun `V1 og ekstern V1 bevarer manglende innhold som null`() {
        // Arrange
        val deltakerUtenInnhold = deltaker.copy(deltakelsesinnhold = null)

        // Act
        val v1 = deltakerKafkaPayloadBuilder.buildDeltakerV1Record(deltakerUtenInnhold)
        val eksternV1 = deltakerKafkaPayloadBuilder.buildDeltakerEksternV1Record(deltakerUtenInnhold)

        // Assert
        v1.innhold.shouldBeNull()
        eksternV1.innhold.shouldBeNull()
    }

    @Test
    fun `V1 og ekstern V1 bevarer tomt innhold og ledetekst`() {
        // Arrange
        val deltakerMedTomtInnhold = deltaker.copy(deltakelsesinnhold = Deltakelsesinnhold("Ledetekst", emptyList()))

        // Act
        val v1 = deltakerKafkaPayloadBuilder.buildDeltakerV1Record(deltakerMedTomtInnhold)
        val eksternV1 = deltakerKafkaPayloadBuilder.buildDeltakerEksternV1Record(deltakerMedTomtInnhold)

        // Assert
        v1.innhold shouldBe DeltakerV1Dto.DeltakelsesinnholdDto("Ledetekst", emptyList())
        eksternV1.innhold shouldBe DeltakerEksternV1Dto.DeltakelsesinnholdDto("Ledetekst", emptyList())
    }

    @Test
    fun `buildDeltakerV2Record - endringsmetadata brukes i både toppnivåfelter og sisteEndring`() {
        // Arrange
        every { vurderingRepository.getForDeltaker(deltaker.id) } returns emptyList()

        // Act
        val payload = deltakerKafkaPayloadBuilder.buildDeltakerV2Record(deltaker)

        // Assert
        payload.sistEndretAv shouldBe vedtak.sistEndretAv
        payload.sistEndretAvEnhet shouldBe vedtak.sistEndretAvEnhet
        payload.sisteEndring shouldBe SisteEndring(
            utfortAvNavAnsattId = vedtak.sistEndretAv,
            navEnhetId = vedtak.sistEndretAvEnhet,
            timestamp = deltaker.sistEndret,
        )
    }

    @Test
    fun `buildDeltakerV2Record - Arena-import uten vedtak eller deltakerendring gir null i alle metadatafelter`() {
        // Arrange
        every { vurderingRepository.getForDeltaker(deltaker.id) } returns emptyList()
        historikk.clear()
        historikk.add(DeltakerHistorikk.ImportertFraArena(lagImportertFraArena(deltakerId = deltaker.id)))

        // Act
        val payload = deltakerKafkaPayloadBuilder.buildDeltakerV2Record(deltaker.copy(kilde = Kilde.ARENA))

        // Assert
        payload.sistEndretAv.shouldBeNull()
        payload.sistEndretAvEnhet.shouldBeNull()
        payload.sisteEndring.shouldBeNull()
    }

    @Test
    fun `buildDeltakerV1Record - deltaker med deltakelsesmengder - v1 har deltakelsesmengder`() {
        deltakerKafkaPayloadBuilder
            .buildDeltakerV1Record(deltaker)
            .deltakelsesmengder shouldBe historikk.toDeltakelsesmengder().map {
            DeltakerV1Dto.DeltakelsesmengdeDto(
                it.deltakelsesprosent.shouldNotBeNull(),
                it.dagerPerUke,
                it.gyldigFra,
                it.opprettet,
            )
        }
    }

    @Test
    fun `buildDeltakerV1Record - fallback brukes før like perioder slås sammen`() {
        // Arrange
        val startdato = deltaker.startdato.shouldNotBeNull()
        val vedtakMedHundreProsent = lagVedtak(
            deltakerVedVedtak = deltaker.copy(deltakelsesprosent = 100F, dagerPerUke = 3F),
            fattet = startdato.atStartOfDay(),
        )
        val endring = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                deltakelsesprosent = null,
                dagerPerUke = 3F,
                gyldigFra = LocalDate.now().plusDays(1),
                begrunnelse = null,
            ),
        )
        historikk.clear()
        historikk.addAll(listOf(DeltakerHistorikk.Vedtak(vedtakMedHundreProsent), DeltakerHistorikk.Endring(endring)))

        // Act
        val mengder = deltakerKafkaPayloadBuilder.buildDeltakerV1Record(deltaker).deltakelsesmengder
        val mengderUtenFallback = historikk.toDeltakelsesmengder()

        // Assert
        mengder shouldBe listOf(
            DeltakerV1Dto.DeltakelsesmengdeDto(
                deltakelsesprosent = 100F,
                dagerPerUke = 3F,
                gyldigFra = startdato,
                opprettet = startdato.atStartOfDay(),
            ),
        )
        mengderUtenFallback.map { it.deltakelsesprosent } shouldBe listOf(100F, null)
    }

    @Test
    fun `buildDeltakerV1Record - tom endring publiseres fortsatt med hundre prosent`() {
        // Arrange
        val gyldigFra = LocalDate.now().plusDays(1)
        val endring = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                deltakelsesprosent = null,
                dagerPerUke = null,
                gyldigFra = gyldigFra,
                begrunnelse = null,
            ),
        )
        historikk.add(DeltakerHistorikk.Endring(endring))

        // Act
        val mengde = deltakerKafkaPayloadBuilder.buildDeltakerV1Record(deltaker).deltakelsesmengder.last()

        // Assert
        mengde.deltakelsesprosent shouldBe 100F
        mengde.dagerPerUke shouldBe null
        mengde.gyldigFra shouldBe gyldigFra
    }

    @Test
    fun `buildDeltakerV1Record - vedtak uten prosent gir fortsatt ingen periode`() {
        listOf(3F, null).forEach { dager ->
            // Arrange
            val vedtakUtenProsent = lagVedtak(
                deltakerVedVedtak = deltaker.copy(deltakelsesprosent = null, dagerPerUke = dager),
                fattet = vedtak.fattet,
            )
            historikk.clear()
            historikk.add(DeltakerHistorikk.Vedtak(vedtakUtenProsent))

            // Act
            val response = deltakerKafkaPayloadBuilder.buildDeltakerV1Record(deltaker)
            val mengderUtenFallback = historikk.toDeltakelsesmengder()

            // Assert
            response.deltakelsesmengder shouldBe emptyList()
            mengderUtenFallback.map { it.dagerPerUke } shouldBe listOfNotNull(dager)
        }
    }

    @Test
    fun `buildDeltakerV1Record - deltaker med på tiltak som ikke skal ha deltakelsesmengder - v1 har ikke deltakelsesmengder`(): Unit =
        Tiltakskode.entries
            .filter {
                it !in setOf(
                    Tiltakskode.VARIG_TILRETTELAGT_ARBEID_SKJERMET,
                    Tiltakskode.ARBEIDSFORBEREDENDE_TRENING,
                    Tiltakskode.ARBEIDSMARKEDSOPPLAERING,
                    Tiltakskode.NORSKOPPLAERING_GRUNNLEGGENDE_FERDIGHETER_FOV,
                    Tiltakskode.STUDIESPESIALISERING,
                    Tiltakskode.FAG_OG_YRKESOPPLAERING,
                    Tiltakskode.HOYERE_YRKESFAGLIG_UTDANNING,
                )
            }.forEach {
                val deltaker2 = deltaker.copy(
                    gjennomforing = lagDeltakerliste(tiltakstype = lagTiltakstype(tiltakskode = it)),
                )
                deltakerKafkaPayloadBuilder.buildDeltakerV1Record(deltaker2).deltakelsesmengder shouldBe emptyList()
            }

    @Test
    fun `buildDeltakerV1Record - deltakelsesmengde gyldig fra skal ikke være før startdato`() {
        val nyStartdato = deltaker.startdato!!.plusMonths(1)
        val deltakerMedStartDatoFrem = deltaker
            .copy(startdato = nyStartdato)

        val endring = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endring = DeltakerEndring.Endring.EndreStartdato(
                startdato = nyStartdato,
                sluttdato = deltaker.sluttdato,
                begrunnelse = null,
            ),
            endretAv = veileder.id,
            endretAvEnhet = navEnhet.id,
        )
        historikk.add(DeltakerHistorikk.Endring(endring))
        every { deltakerHistorikkService.getForDeltaker(deltaker.id) } returns historikk

        deltakerKafkaPayloadBuilder
            .buildDeltakerV1Record(deltakerMedStartDatoFrem)
            .deltakelsesmengder
            .first()
            .gyldigFra shouldBe nyStartdato
    }

    @Test
    fun `buildDeltakerEksternV1Record - deltaker med veileder - eksternv1 har veileder`() {
        deltakerKafkaPayloadBuilder
            .buildDeltakerEksternV1Record(deltaker)
            .navVeileder shouldBe DeltakerEksternV1Dto.NavVeilederDto(
            navEnhet.enhetsnummer,
            veileder.navIdent,
        )
    }

    @Test
    fun `buildDeltakerEksternV1Record - deltaker med deltakelsesmengder - eksternV1 har deltakelsesmengder`() {
        val deltakerEksternV1Dto = deltakerKafkaPayloadBuilder
            .buildDeltakerEksternV1Record(deltaker)

        deltakerEksternV1Dto.deltakelsesmengder shouldBe historikk.toDeltakelsesmengder().map {
            DeltakerEksternV1Dto.DeltakelsesmengdeDto(
                deltakelsesprosent = it.deltakelsesprosent,
                dagerPerUke = it.dagerPerUke,
                gyldigFraDato = it.gyldigFra,
                opprettetTidspunkt = it.opprettet,
            )
        }

        deltakerEksternV1Dto.dagerPerUke shouldBe 5.0f
        deltakerEksternV1Dto.deltakelsesprosent shouldBe 100.0f
    }

    @Test
    fun `buildDeltakerEksternV1Record - bevarer manglende deltakelsesprosent i deltakelsesmengde`() {
        // Arrange
        val eksplisittProsent = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                deltakelsesprosent = 50F,
                dagerPerUke = 3F,
                gyldigFra = deltaker.startdato,
                begrunnelse = null,
            ),
            endretAv = veileder.id,
            endretAvEnhet = navEnhet.id,
            endret = vedtak.sistEndret.plusDays(1),
        )

        val manglendeProsent = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                deltakelsesprosent = null,
                dagerPerUke = 2F,
                gyldigFra = deltaker.startdato?.plusDays(1),
                begrunnelse = null,
            ),
            endretAv = veileder.id,
            endretAvEnhet = navEnhet.id,
            endret = vedtak.sistEndret.plusDays(2),
        )
        historikk.addAll(
            listOf(
                DeltakerHistorikk.Endring(eksplisittProsent),
                DeltakerHistorikk.Endring(manglendeProsent),
            ),
        )

        // Act
        val deltakerEksternV1Dto = deltakerKafkaPayloadBuilder
            .buildDeltakerEksternV1Record(deltaker)

        // Assert
        deltakerEksternV1Dto.deltakelsesmengder.map { it.deltakelsesprosent } shouldBe listOf(50F, null)
        deltakerEksternV1Dto.deltakelsesprosent shouldBe 100.0f
        deltakerEksternV1Dto.dagerPerUke shouldBe 5.0f
    }

    @Test
    fun `buildDeltakerEksternV1Record - alle tiltakstyper - har deltakelsesmengder`() {
        Tiltakskode.entries.forEach {
            val deltaker2 = deltaker.copy(
                gjennomforing = lagDeltakerliste(tiltakstype = lagTiltakstype(tiltakskode = it)),
            )

            // Act
            val deltakerEksternV1Dto = deltakerKafkaPayloadBuilder
                .buildDeltakerEksternV1Record(deltaker2)

            // Assert
            deltakerEksternV1Dto.deltakelsesmengder.shouldNotBeEmpty()
            deltakerEksternV1Dto.dagerPerUke shouldBe 5.0f
            deltakerEksternV1Dto.deltakelsesprosent shouldBe 100.0f
        }
    }

    @Test
    fun `buildDeltakerEksternV1Record - har ikke deltakelsesprosent eller dagerPerUke`() {
        val deltakerInTest = deltaker.copy(
            deltakelsesprosent = null,
            dagerPerUke = null,
        )

        // Act
        val deltakerEksternV1Dto = deltakerKafkaPayloadBuilder
            .buildDeltakerEksternV1Record(deltakerInTest)

        // Assert
        deltakerEksternV1Dto.dagerPerUke.shouldBeNull()
        deltakerEksternV1Dto.deltakelsesprosent.shouldBeNull()
    }

    @Test
    fun `buildDeltakerEksternV1Record - deltakelsesmengde gyldig fra skal ikke være før startdato`() {
        val nyStartdato = deltaker.startdato!!.plusMonths(1)
        val deltakerMedStartDatoFrem = deltaker
            .copy(startdato = nyStartdato)

        val endring = lagDeltakerEndring(
            deltakerId = deltaker.id,
            endring = DeltakerEndring.Endring.EndreStartdato(
                startdato = nyStartdato,
                sluttdato = deltaker.sluttdato,
                begrunnelse = null,
            ),
            endretAv = veileder.id,
            endretAvEnhet = navEnhet.id,
        )
        historikk.add(DeltakerHistorikk.Endring(endring))
        every { deltakerHistorikkService.getForDeltaker(deltaker.id) } returns historikk

        deltakerKafkaPayloadBuilder
            .buildDeltakerEksternV1Record(deltakerMedStartDatoFrem)
            .deltakelsesmengder
            .first()
            .gyldigFraDato shouldBe nyStartdato
    }
}
