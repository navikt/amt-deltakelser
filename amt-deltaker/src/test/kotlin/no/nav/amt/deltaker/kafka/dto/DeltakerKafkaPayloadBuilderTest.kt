package no.nav.amt.deltaker.kafka.dto

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import no.nav.amt.deltaker.kafka.payload.DeltakerEksternV1Dto
import no.nav.amt.deltaker.kafka.payload.DeltakerKafkaPayloadBuilder
import no.nav.amt.deltaker.kafka.payload.DeltakerV1Dto
import no.nav.amt.deltaker.navansatt.NavAnsattRepository
import no.nav.amt.deltaker.navenhet.NavEnhetRepository
import no.nav.amt.deltaker.service.DeltakerHistorikkService
import no.nav.amt.deltaker.tiltaksarrangor.vurdering.VurderingRepository
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagTiltakstype
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengder
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavBruker
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate

class DeltakerKafkaPayloadBuilderTest {
    private val navAnsattRepository = mockk<NavAnsattRepository>()
    private val navEnhetRepository = mockk<NavEnhetRepository>()
    private val deltakerHistorikkService = mockk<DeltakerHistorikkService>()
    private val vurderingRepository = mockk<VurderingRepository>()
    private val deltakerKafkaPayloadBuilder = DeltakerKafkaPayloadBuilder(
        navAnsattRepository = navAnsattRepository,
        navEnhetRepository = navEnhetRepository,
        deltakerHistorikkService = deltakerHistorikkService,
        vurderingRepository = vurderingRepository,
    )
    private val navEnhet = lagNavEnhet()
    private val veileder = lagNavAnsatt(navEnhetId = navEnhet.id)
    private val deltaker = lagDeltaker(
        status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
        startdato = LocalDate.now().minusMonths(1),
        sluttdato = LocalDate.now().plusMonths(3),
        gjennomforing = lagDeltakerliste(
            tiltakstype = lagTiltakstype(tiltakskode = Tiltakskode.ARBEIDSFORBEREDENDE_TRENING),
        ),
        navBruker = lagNavBruker(navVeilederId = veileder.id, navEnhetId = navEnhet.id),
    )
    private val vedtak = lagVedtak(
        deltakerVedVedtak = deltaker,
        fattet = deltaker.sistEndret.minusMonths(3),
        opprettetAv = veileder,
        opprettetAvEnhet = navEnhet,
    )
    private val historikk = listOf(DeltakerHistorikk.Vedtak(vedtak))

    @BeforeEach
    fun init() {
        every { deltakerHistorikkService.getForDeltaker(deltaker.id) } returns historikk
        every { navAnsattRepository.getOrThrow(veileder.id) } returns veileder
        every { navEnhetRepository.getOrThrow(navEnhet.id) } returns navEnhet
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
}
