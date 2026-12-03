package no.nav.amt.deltaker.api

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.api.response.TiltakskoordinatorResponseBuilder
import no.nav.amt.deltaker.digitalbruker.DigitalBrukerService
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.repository.TiltakskoordinatorDeltakerRow
import no.nav.amt.deltaker.repository.TiltakskoordinatorViewRepository
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.veileder.DeltakerLaaseService
import no.nav.amt.internapi.tiltakskoordinator.request.TiltaksKoordinatorDeltakerlisteRequest
import no.nav.amt.internapi.tiltakskoordinator.response.DeltakerOppdateringFeilkode
import no.nav.amt.lib.models.arrangor.melding.Vurderingstype
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltakerliste.GjennomforingPameldingType
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class TiltakskoordinatorResponseBuilderTest {
    private val viewRepository: TiltakskoordinatorViewRepository = mockk()
    private val gjennomforingRepository: GjennomforingRepository = mockk()
    private val digitalBrukerService: DigitalBrukerService = mockk()
    private val deltakerLaaseService: DeltakerLaaseService = mockk()

    private val builder = TiltakskoordinatorResponseBuilder(
        viewRepository = viewRepository,
        gjennomforingRepository = gjennomforingRepository,
        digitalBrukerService = digitalBrukerService,
        deltakerLaaseService = deltakerLaaseService,
    )

    private val gjennomforingId = UUID.randomUUID()
    private val defaultDeltakerliste = lagDeltakerliste()

    private fun mockGjennomforing(paameldingstype: GjennomforingPameldingType) {
        every {
            gjennomforingRepository.get(gjennomforingId)
        } returns defaultDeltakerliste.copy(pameldingstype = paameldingstype)
    }

    private fun mockDeltakere(rows: List<TiltakskoordinatorDeltakerRow>) {
        every { viewRepository.getDeltakere(any<TiltaksKoordinatorDeltakerlisteRequest>()) } returns rows
    }

    @BeforeEach
    fun setup() {
        clearAllMocks()
    }

    @Test
    fun `buildResponse - deltakeroppdateringer mapper rader og beholder feilkoder`() = runTest {
        // Arrange
        val rad1 = lagRow(erDigitalCached = true)
        val rad2 = lagRow(erDigitalCached = null, harAdresse = false)
        val deltakerIder = listOf(rad1.id, rad2.id)
        every { viewRepository.getDeltakere(deltakerIder) } returns listOf(rad1, rad2)
        every {
            deltakerLaaseService.erLaastForEndringerForDeltakere(
                deltakerIdToPersonIdentMap = mapOf(rad1.id to rad1.personident, rad2.id to rad2.personident),
                gjennomforingId = gjennomforingId,
            )
        } returns mapOf(rad1.id to true, rad2.id to false)
        coEvery {
            digitalBrukerService.hentErDigitalForPersonidenter(setOf(rad2.personident))
        } returns mapOf(rad2.personident to false)

        // Act
        val respons = builder.buildResponse(
            gjennomforingId = gjennomforingId,
            deltakerIder = deltakerIder,
            feilkoder = mapOf(rad1.id to IllegalArgumentException("Ugyldig endring"), rad2.id to null),
        )

        // Assert
        respons.map { it.deltaker.id } shouldBe deltakerIder
        assertSoftly(respons.first()) {
            feilkode shouldBe DeltakerOppdateringFeilkode.UGYLDIG_STATE
            deltaker.kanEndres shouldBe false
            deltaker.navBruker.ikkeDigitalOgManglerAdresse shouldBe false
        }
        assertSoftly(respons.last()) {
            feilkode shouldBe null
            deltaker.kanEndres shouldBe true
            deltaker.navBruker.ikkeDigitalOgManglerAdresse shouldBe true
        }
        verify(exactly = 1) { viewRepository.getDeltakere(deltakerIder) }
        verify(exactly = 1) {
            deltakerLaaseService.erLaastForEndringerForDeltakere(
                deltakerIdToPersonIdentMap = mapOf(rad1.id to rad1.personident, rad2.id to rad2.personident),
                gjennomforingId = gjennomforingId,
            )
        }
        coVerify(exactly = 1) { digitalBrukerService.hentErDigitalForPersonidenter(setOf(rad2.personident)) }
    }

    @Test
    fun `buildResponse - gjennomføring finnes ikke - returnerer tom respons`() = runTest {
        // Arrange
        every {
            gjennomforingRepository.get(gjennomforingId)
        } returns null

        // Act
        val response = builder.buildResponse(TiltaksKoordinatorDeltakerlisteRequest(gjennomforingId = gjennomforingId))

        // Assert
        response.data shouldBe emptyList()
        coVerify(exactly = 0) { digitalBrukerService.hentErDigitalForPersonidenter(any()) }
    }

    @Test
    fun `buildResponse - feil ved henting av gjennomføring kastes videre`() = runTest {
        // Arrange
        val databaseFeil = IllegalStateException("Database er utilgjengelig")
        every {
            gjennomforingRepository.get(gjennomforingId)
        } throws databaseFeil

        // Act
        val kastetFeil = shouldThrow<IllegalStateException> {
            builder.buildResponse(TiltaksKoordinatorDeltakerlisteRequest(gjennomforingId = gjennomforingId))
        }

        // Assert
        kastetFeil.message shouldBe databaseFeil.message
        verify(exactly = 0) { viewRepository.getDeltakere(any<TiltaksKoordinatorDeltakerlisteRequest>()) }
    }

    @Test
    fun `buildResponse - flere deltakere med fersk cache - ingen HTTP-fallback`() = runTest {
        // Arrange
        mockGjennomforing(GjennomforingPameldingType.TRENGER_GODKJENNING)
        val row1 = lagRow(
            erDigitalCached = true,
            navEnhetNavn = "NAV Enhet",
        )
        val row2 = lagRow(
            erDigitalCached = true,
            navEnhetNavn = "NAV Enhet",
        )

        mockDeltakere(listOf(row1, row2))

        every {
            deltakerLaaseService.erLaastForEndringerForDeltakere(
                deltakerIdToPersonIdentMap = mapOf(
                    row1.id to row1.personident,
                    row2.id to row2.personident,
                ),
                gjennomforingId = gjennomforingId,
            )
        } returns mapOf(row1.id to false, row2.id to false)

        // Act
        val response = builder.buildResponse(
            TiltaksKoordinatorDeltakerlisteRequest(gjennomforingId = gjennomforingId),
        )

        // Assert
        response.data.size shouldBe 2
        coVerify(exactly = 0) { digitalBrukerService.hentErDigitalForPersonidenter(any()) }
    }

    @Test
    fun `buildResponse - mapper deltakerfelter korrekt`() = runTest {
        // Arrange
        mockGjennomforing(GjennomforingPameldingType.TRENGER_GODKJENNING)
        val soktInn = LocalDate.now().minusMonths(1)
        val row = lagRow(
            startdato = LocalDate.now(),
            sluttdato = LocalDate.now().plusDays(1),
            erManueltDeltMedArrangor = true,
            soktInnDato = soktInn,
            harAktivtForslag = true,
            sisteVurderingstype = Vurderingstype.OPPFYLLER_KRAVENE,
            erDigitalCached = true,
            navEnhetNavn = "NAV Enhet",
        )

        mockDeltakere(listOf(row))

        every {
            deltakerLaaseService.erLaastForEndringerForDeltakere(
                deltakerIdToPersonIdentMap = mapOf(row.id to row.personident),
                gjennomforingId = gjennomforingId,
            )
        } returns mapOf(row.id to false)

        // Act
        val response = builder.buildResponse(
            TiltaksKoordinatorDeltakerlisteRequest(gjennomforingId = gjennomforingId),
        )

        // Assert
        val deltakerResponse = response.data.single()

        assertSoftly(deltakerResponse) {
            id shouldBe row.id
            startdato shouldBe row.startdato.shouldNotBeNull()
            sluttdato shouldBe row.sluttdato.shouldNotBeNull()
            erManueltDeltMedArrangor shouldBe true
            soktInnDato shouldBe soktInn
            harAktivtForslag shouldBe true
            sisteVurderingstype shouldBe Vurderingstype.OPPFYLLER_KRAVENE
            navBruker.ikkeDigitalOgManglerAdresse shouldBe false
            navBruker.navEnhet shouldBe "NAV Enhet"
            kanEndres shouldBe true
        }
    }

    @Test
    fun `buildResponse - manglende digital cache trenger ikke HTTP-fallback`() = runTest {
        // Arrange
        mockGjennomforing(GjennomforingPameldingType.DIREKTE_VEDTAK)
        val row = lagRow(erDigitalCached = null)

        mockDeltakere(listOf(row))
        coEvery { digitalBrukerService.hentErDigitalForPersonidenter(setOf(row.personident)) } returns mapOf(
            row.personident to true,
        )

        every {
            deltakerLaaseService.erLaastForEndringerForDeltakere(
                deltakerIdToPersonIdentMap = mapOf(row.id to row.personident),
                gjennomforingId = gjennomforingId,
            )
        } returns mapOf(row.id to false)

        // Act
        val response = builder.buildResponse(
            TiltaksKoordinatorDeltakerlisteRequest(gjennomforingId = gjennomforingId),
        )

        // Assert
        response.data
            .single()
            .navBruker.ikkeDigitalOgManglerAdresse shouldBe false

        coVerify(exactly = 0) {
            digitalBrukerService.hentErDigitalForPersonidenter(setOf(row.personident))
        }
    }

    @Test
    fun `buildResponse - manglende digital cache gir HTTP-fallback`() = runTest {
        // Arrange
        mockGjennomforing(GjennomforingPameldingType.TRENGER_GODKJENNING)
        val row = lagRow(erDigitalCached = null, harAdresse = false)

        mockDeltakere(listOf(row))
        coEvery {
            digitalBrukerService.hentErDigitalForPersonidenter(setOf(row.personident))
        } returns mapOf(row.personident to false)

        every {
            deltakerLaaseService.erLaastForEndringerForDeltakere(
                deltakerIdToPersonIdentMap = mapOf(row.id to row.personident),
                gjennomforingId = gjennomforingId,
            )
        } returns mapOf(row.id to false)

        // Act
        val response = builder.buildResponse(
            TiltaksKoordinatorDeltakerlisteRequest(gjennomforingId = gjennomforingId),
        )

        // Assert
        response.data
            .single()
            .navBruker.ikkeDigitalOgManglerAdresse shouldBe true

        coVerify(exactly = 1) { digitalBrukerService.hentErDigitalForPersonidenter(setOf(row.personident)) }
    }

    @Test
    fun `buildResponse - forslag og vurdering fra SQL uten ekstra spørringer`() = runTest {
        // Arrange
        mockGjennomforing(GjennomforingPameldingType.TRENGER_GODKJENNING)
        val row1 = lagRow(harAktivtForslag = true, sisteVurderingstype = Vurderingstype.OPPFYLLER_KRAVENE, erDigitalCached = true)
        val row2 = lagRow(harAktivtForslag = false, sisteVurderingstype = null, erDigitalCached = true)

        mockDeltakere(listOf(row1, row2))

        every {
            deltakerLaaseService.erLaastForEndringerForDeltakere(
                deltakerIdToPersonIdentMap = any<Map<UUID, String>>(),
                gjennomforingId = gjennomforingId,
            )
        } returns mapOf(
            row1.id to false,
            row2.id to true,
        )

        // Act
        val response = builder.buildResponse(
            TiltaksKoordinatorDeltakerlisteRequest(gjennomforingId = gjennomforingId),
        )

        // Assert
        assertSoftly(response.data.first()) {
            harAktivtForslag shouldBe true
            sisteVurderingstype shouldBe Vurderingstype.OPPFYLLER_KRAVENE
        }

        assertSoftly(response.data.last()) {
            harAktivtForslag shouldBe false
            sisteVurderingstype shouldBe null
        }

        coVerify(exactly = 0) { digitalBrukerService.hentErDigitalForPersonidenter(any()) }
    }

    @Test
    fun `buildResponse - setter totalCount og pageSize fra antall returnerte rader`() = runTest {
        // Arrange
        val builder = TiltakskoordinatorResponseBuilder(
            viewRepository = viewRepository,
            gjennomforingRepository = gjennomforingRepository,
            digitalBrukerService = digitalBrukerService,
            deltakerLaaseService = deltakerLaaseService,
        )

        mockGjennomforing(GjennomforingPameldingType.TRENGER_GODKJENNING)
        val request = TiltaksKoordinatorDeltakerlisteRequest(
            gjennomforingId = gjennomforingId,
        )
        val row = lagRow(erDigitalCached = true)

        every { viewRepository.getDeltakere(request) } returns listOf(row)

        every {
            deltakerLaaseService.erLaastForEndringerForDeltakere(
                deltakerIdToPersonIdentMap = mapOf(row.id to row.personident),
                gjennomforingId = gjennomforingId,
            )
        } returns mapOf(row.id to false)

        // Act
        val response = builder.buildResponse(request)

        // Assert
        assertSoftly(response) {
            totalCount shouldBe 1
            pageSize shouldBe 1
            data.size shouldBe 1
        }
    }

    @Test
    fun `buildResponse - ulike filterkombinasjoner gir separate kall og ulike resultater`() = runTest {
        // Arrange
        val builder = TiltakskoordinatorResponseBuilder(
            viewRepository = viewRepository,
            gjennomforingRepository = gjennomforingRepository,
            digitalBrukerService = digitalBrukerService,
            deltakerLaaseService = deltakerLaaseService,
        )

        mockGjennomforing(GjennomforingPameldingType.TRENGER_GODKJENNING)
        val deltarRequest = TiltaksKoordinatorDeltakerlisteRequest(
            gjennomforingId = gjennomforingId,
            statuser = setOf(DeltakerStatus.Type.DELTAR),
        )

        val venterPaOppstartRequest = deltarRequest.copy(
            statuser = setOf(DeltakerStatus.Type.VENTER_PA_OPPSTART),
        )

        val deltarRow = lagRow(
            statusType = DeltakerStatus.Type.DELTAR,
            erDigitalCached = true,
        )

        val venterPaOppstartRow = lagRow(
            statusType = DeltakerStatus.Type.VENTER_PA_OPPSTART,
            erDigitalCached = true,
        )

        every { viewRepository.getDeltakere(deltarRequest) } returns listOf(deltarRow)
        every {
            viewRepository.getDeltakere(
                venterPaOppstartRequest,
            )
        } returns listOf(venterPaOppstartRow)

        every {
            deltakerLaaseService.erLaastForEndringerForDeltakere(
                deltakerIdToPersonIdentMap = mapOf(deltarRow.id to deltarRow.personident),
                gjennomforingId = gjennomforingId,
            )
        } returns mapOf(deltarRow.id to false)

        every {
            deltakerLaaseService.erLaastForEndringerForDeltakere(
                deltakerIdToPersonIdentMap = mapOf(venterPaOppstartRow.id to venterPaOppstartRow.personident),
                gjennomforingId = gjennomforingId,
            )
        } returns mapOf(venterPaOppstartRow.id to false)

        // Act
        val deltarResponse = builder.buildResponse(deltarRequest)
        val venterPaOppstartResponse = builder.buildResponse(venterPaOppstartRequest)

        // Assert
        assertSoftly(deltarResponse) {
            totalCount shouldBe 1
            pageSize shouldBe 1
            data.single().id shouldBe deltarRow.id
            data.single().status.type shouldBe DeltakerStatus.Type.DELTAR
        }

        assertSoftly(venterPaOppstartResponse) {
            totalCount shouldBe 1
            pageSize shouldBe 1
            data.single().id shouldBe venterPaOppstartRow.id
            data.single().status.type shouldBe DeltakerStatus.Type.VENTER_PA_OPPSTART
        }

        verify(exactly = 1) { viewRepository.getDeltakere(deltarRequest) }
        verify(exactly = 1) { viewRepository.getDeltakere(venterPaOppstartRequest) }
    }

    private var personidentCounter = 0

    private fun lagRow(
        personident: String = "1234567${"%04d".format(++personidentCounter)}",
        statusType: DeltakerStatus.Type = DeltakerStatus.Type.DELTAR,
        statusGyldigFra: LocalDateTime = LocalDateTime.now(),
        vedtakFattet: LocalDateTime? = null,
        innsoektDatoArena: LocalDate? = null,
        navEnhetNavn: String? = null,
        startdato: LocalDate? = null,
        sluttdato: LocalDate? = null,
        erManueltDeltMedArrangor: Boolean = false,
        soktInnDato: LocalDate? = null,
        harAktivtForslag: Boolean = false,
        sisteVurderingstype: Vurderingstype? = null,
        erDigitalCached: Boolean? = false,
        harAdresse: Boolean = true,
    ) = TiltakskoordinatorDeltakerRow(
        id = UUID.randomUUID(),
        personident = personident,
        startdato = startdato,
        sluttdato = sluttdato,
        erManueltDeltMedArrangor = erManueltDeltMedArrangor,
        status = DeltakerStatus(
            id = UUID.randomUUID(),
            type = statusType,
            aarsak = null,
            gyldigFra = statusGyldigFra,
            gyldigTil = null,
            opprettet = LocalDateTime.now(),
        ),
        fornavn = "Fornavn",
        mellomnavn = null,
        etternavn = "Etternavn",
        erSkjermet = false,
        harAdresse = harAdresse,
        adressebeskyttelse = null,
        navEnhetNavn = navEnhetNavn,
        soktInnDato = soktInnDato,
        harAktivtForslag = harAktivtForslag,
        sisteVurderingstype = sisteVurderingstype,
        erDigitalCached = erDigitalCached,
        vedtakFattet = vedtakFattet,
        innsoektDatoArena = innsoektDatoArena,
    )
}
