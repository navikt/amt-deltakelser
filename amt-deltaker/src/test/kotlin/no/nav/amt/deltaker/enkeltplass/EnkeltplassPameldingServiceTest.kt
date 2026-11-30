package no.nav.amt.deltaker.enkeltplass

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.extensions.tilVedtaksInformasjon
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.navenhet.NavEnhetService
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorService
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagInnsok
import no.nav.amt.deltaker.utils.data.TestData.lagTiltakstype
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.deltaker.veileder.InnsokService
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingDecoratedRequest
import no.nav.amt.internapi.enkeltplass.EnkeltplassPameldingRequest
import no.nav.amt.internapi.enkeltplass.OpplaringKategoriseringResponse
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.internapi.hendelse.UtkastDto
import no.nav.amt.lib.ktor.clients.kodeverk.OpplaringKategoriseringClient
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Innhold
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Anskaffelse
import no.nav.amt.lib.models.deltakerliste.GjennomforingStatusType
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.testing.utils.TestData.lagArrangor
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import no.nav.amt.lib.utils.database.Database
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate

class EnkeltplassPameldingServiceTest {
    private val deltakerRepository = mockk<DeltakerRepository>()
    private val deltakerService = mockk<DeltakerService>()
    private val gjennomforingRepository = mockk<GjennomforingRepository>()
    private val navEnhetService = mockk<NavEnhetService>()
    private val navAnsattService = mockk<NavAnsattService>()
    private val lagringService = mockk<EnkeltplassLagringService>()
    private val arrangorService = mockk<ArrangorService>()
    private val kategoriseringClient = mockk<OpplaringKategoriseringClient>()
    private val deltakerProducerService = mockk<DeltakerProducerService>()
    private val innsokService = mockk<InnsokService>()
    private val distribuerEndringService = mockk<DistribuerEndringService>()
    private val gjennomforingProducerService = mockk<GjennomforingProducerService>()
    private val service = EnkeltplassPameldingService(
        deltakerRepository = deltakerRepository,
        deltakerService = deltakerService,
        gjennomforingRepository = gjennomforingRepository,
        navEnhetService = navEnhetService,
        navAnsattService = navAnsattService,
        enkeltplassLagringService = lagringService,
        arrangorService = arrangorService,
        opplaringKategoriseringClient = kategoriseringClient,
        deltakerProducerService = deltakerProducerService,
        innsokService = innsokService,
        distribuerEndringService = distribuerEndringService,
        gjennomforingProducerService = gjennomforingProducerService,
    )
    private val navEnhet = lagNavEnhet()
    private val navAnsatt = lagNavAnsatt(navEnhetId = navEnhet.id)
    private val arrangor = lagArrangor()
    private val request = EnkeltplassPameldingRequest(
        beskrivelse = "Deltakelse på enkeltplass",
        arrangorUnderenhet = arrangor.organisasjonsnummer,
        startdato = LocalDate.of(2027, 1, 1),
        sluttdato = LocalDate.of(2027, 6, 1),
        kodeverkValg = emptySet(),
        sertifiseringValg = emptySet(),
        prisinformasjon = Anskaffelse(1234),
        dagerPerUke = 3,
    )
    private val decoratedRequest = EnkeltplassPameldingDecoratedRequest(
        endretAv = navAnsatt.navIdent,
        endretAvEnhet = navEnhet.enhetsnummer,
        wrappedRequest = request,
    )
    private val deltaker = lagDeltaker(
        gjennomforing = lagDeltakerliste(
            gjennomforingstype = GjennomforingType.Enkeltplass,
            tiltakstype = lagTiltakstype(Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING),
            status = GjennomforingStatusType.KLADD,
        ),
        status = lagDeltakerStatus(DeltakerStatus.Type.KLADD),
        sluttdato = request.sluttdato,
    )
    private val kategorisering = OpplaringKategoriseringResponse(
        tiltakskode = deltaker.gjennomforing.tiltakstype.tiltakskode,
        alternativer = emptyList(),
    )
    private val hendelsebygger = slot<(UtkastDto) -> HendelseType>()
    private var iTransaksjon = false

    @BeforeEach
    fun setup() {
        mockkObject(Database)
        every { Database.transaction<Deltaker>(any()) } answers {
            iTransaksjon = true
            try {
                firstArg<() -> Deltaker>().invoke()
            } finally {
                iTransaksjon = false
            }
        }
        coEvery { arrangorService.hentArrangor(request.arrangorUnderenhet) } coAnswers {
            iTransaksjon shouldBe false
            arrangor
        }
        coEvery { navEnhetService.hentEllerOpprettNavEnhet(navEnhet.enhetsnummer) } coAnswers {
            iTransaksjon shouldBe false
            navEnhet
        }
        coEvery { navAnsattService.hentEllerOpprettNavAnsatt(navAnsatt.navIdent) } coAnswers {
            iTransaksjon shouldBe false
            navAnsatt
        }
        coEvery { kategoriseringClient.hentOpplaringKategorisering(kategorisering.tiltakskode) } coAnswers {
            iTransaksjon shouldBe false
            kategorisering
        }
        every { gjennomforingRepository.update(any()) } answers { iTransaksjon shouldBe true }
        every { deltakerService.lagreDeltakerStatus(any(), any(), any()) } answers {
            iTransaksjon shouldBe true
            secondArg<DeltakerStatus>()
        }
        every { deltakerRepository.updateEnkeltplass(any()) } answers { iTransaksjon shouldBe true }
        every { lagringService.lagreKategoriseringOgPrisinfo(any(), any(), any(), any(), any()) } answers {
            iTransaksjon shouldBe true
        }
        every { innsokService.nyttInnsokUtkastGodkjentAvNav(any(), any()) } answers {
            iTransaksjon shouldBe true
            lagInnsok(deltakerId = firstArg<Deltaker>().id)
        }
        every { gjennomforingProducerService.produserGjennomforingUpsert(any(), any(), any()) } answers {
            iTransaksjon shouldBe true
        }
        every { distribuerEndringService.produceHendelseForUtkast(any(), any(), any(), capture(hendelsebygger)) } answers {
            iTransaksjon shouldBe true
        }
        every { deltakerProducerService.produce(any(), any(), any(), any(), any()) } answers {
            iTransaksjon shouldBe true
        }
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(Database)
    }

    @Nested
    inner class DelUtkastMedInnbygger {
        @ParameterizedTest
        @EnumSource(value = DeltakerStatus.Type::class, names = ["KLADD", "UTKAST_TIL_PAMELDING"])
        fun `lagrer utkast og velger hendelse ut fra forrige status`(forrigeStatus: DeltakerStatus.Type) = runTest {
            // Arrange
            val opprinnelig = deltaker.copy(status = lagDeltakerStatus(forrigeStatus))
            val forventet = stubDeltakere(opprinnelig, DeltakerStatus.Type.UTKAST_TIL_PAMELDING)
            val utkast = mockk<UtkastDto>()

            // Act
            val resultat = service.delUtkastMedInnbygger(deltaker.id, decoratedRequest)

            // Assert
            resultat shouldBe forventet
            hendelsebygger.captured(utkast) shouldBe if (forrigeStatus == DeltakerStatus.Type.KLADD) {
                HendelseType.OpprettUtkast(utkast)
            } else {
                HendelseType.EndreUtkast(utkast)
            }
            verifiserRekkefolge(opprinnelig, forventet, DeltakerStatus.Type.UTKAST_TIL_PAMELDING)
            verify { innsokService wasNot Called }
        }

        @ParameterizedTest
        @ValueSource(booleans = [false, true])
        fun `publiserer eksternt bare når den oppdaterte gjennomføringen er delt med Valp`(erDeltMedValp: Boolean) = runTest {
            // Arrange
            val forventet = stubDeltakere(
                deltaker,
                DeltakerStatus.Type.UTKAST_TIL_PAMELDING,
                erDeltMedValp,
            )

            // Act
            service.delUtkastMedInnbygger(deltaker.id, decoratedRequest)

            // Assert
            verify(exactly = 1) {
                deltakerProducerService.produce(
                    deltaker = forventet,
                    forcedUpdate = false,
                    publiserTilDeltakerV1 = erDeltMedValp,
                    publiserTilDeltakerEksternV1 = erDeltMedValp,
                    publiserTilDeltakerV2 = true,
                )
            }
        }

        @Test
        fun `avviser gjennomføring som ikke er enkeltplass før eksterne oppslag`() = runTest {
            // Arrange
            val ugyldig = deltaker.copy(
                gjennomforing = deltaker.gjennomforing.copy(gjennomforingstype = GjennomforingType.Gruppe),
            )
            every { deltakerService.getOrThrow(deltaker.id) } returns ugyldig

            // Act
            val feil = shouldThrow<IllegalArgumentException> {
                service.delUtkastMedInnbygger(deltaker.id, decoratedRequest)
            }

            // Assert
            feil.message shouldBe "Kan ikke opprette gjennomforing hos Mulighetsrommet for " +
                "gjennomforingstype ${GjennomforingType.Gruppe} for deltaker ${deltaker.id}"
            verifiserIngenOppslagEllerLagring()
        }

        @ParameterizedTest
        @EnumSource(
            value = DeltakerStatus.Type::class,
            names = ["KLADD", "UTKAST_TIL_PAMELDING"],
            mode = EnumSource.Mode.EXCLUDE,
        )
        fun `avviser andre deltakerstatuser før eksterne oppslag`(status: DeltakerStatus.Type) = runTest {
            // Arrange
            every { deltakerService.getOrThrow(deltaker.id) } returns deltaker.copy(status = lagDeltakerStatus(status))

            // Act
            val feil = shouldThrow<IllegalArgumentException> {
                service.delUtkastMedInnbygger(deltaker.id, decoratedRequest)
            }

            // Assert
            feil.message shouldBe "Kan ikke opprette gjennomforing hos Mulighetsrommet fordi deltaker ${deltaker.id} i $status"
            verifiserIngenOppslagEllerLagring()
        }

        @Test
        fun `viderefører oppslagsfeil uten å starte transaksjon`() = runTest {
            // Arrange
            stubDeltakere(deltaker, DeltakerStatus.Type.UTKAST_TIL_PAMELDING)
            val feil = IllegalStateException("Arrangør kunne ikke hentes")
            coEvery { arrangorService.hentArrangor(request.arrangorUnderenhet) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                service.delUtkastMedInnbygger(deltaker.id, decoratedRequest)
            }

            // Assert
            kastetFeil shouldBe feil
            verify { listOf(Database, gjennomforingRepository, deltakerRepository, lagringService) wasNot Called }
        }
    }

    @Nested
    inner class MeldPaaDirekte {
        @ParameterizedTest
        @CsvSource("KLADD,false", "KLADD,true", "UTKAST_TIL_PAMELDING,false", "UTKAST_TIL_PAMELDING,true")
        fun `lagrer søkt inn og innsøk før gjennomføringsrequest og godkjenningshendelse`(
            forrigeStatus: DeltakerStatus.Type,
            erSluttdatoEndret: Boolean,
        ) = runTest {
            // Arrange
            val opprinnelig = deltaker.copy(
                status = lagDeltakerStatus(forrigeStatus),
                sluttdato = if (erSluttdatoEndret) request.sluttdato.minusDays(1) else request.sluttdato,
            )
            val forventet = stubDeltakere(opprinnelig, DeltakerStatus.Type.SOKT_INN)
            val utkast = mockk<UtkastDto>()

            // Act
            service.meldPaaDirekte(deltaker.id, decoratedRequest)

            // Assert
            hendelsebygger.captured(utkast) shouldBe HendelseType.NavGodkjennUtkast(utkast)
            verifiserRekkefolge(opprinnelig, forventet, DeltakerStatus.Type.SOKT_INN)
            verify(exactly = 1) { innsokService.nyttInnsokUtkastGodkjentAvNav(forventet, opprinnelig.status) }
        }

        @Test
        fun `viderefører lagringsfeil uten innsøk eller publisering`() = runTest {
            // Arrange
            stubDeltakere(deltaker, DeltakerStatus.Type.SOKT_INN)
            val feil = IllegalStateException("Kategorisering kunne ikke lagres")
            every { lagringService.lagreKategoriseringOgPrisinfo(any(), any(), any(), any(), any()) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                service.meldPaaDirekte(deltaker.id, decoratedRequest)
            }

            // Assert
            kastetFeil shouldBe feil
            iTransaksjon shouldBe false
            verify(exactly = 1) { deltakerService.getOrThrow(deltaker.id) }
            verify {
                listOf(innsokService, gjennomforingProducerService, distribuerEndringService, deltakerProducerService) wasNot Called
            }
        }

        @Test
        fun `feil ved gjennomføringsrequest stopper før hendelse og deltakerpublisering`() = runTest {
            // Arrange
            val forventet = stubDeltakere(deltaker, DeltakerStatus.Type.SOKT_INN)
            val feil = IllegalStateException("Gjennomføringsrequest kunne ikke publiseres")
            every { gjennomforingProducerService.produserGjennomforingUpsert(any(), any(), any()) } throws feil

            // Act
            val kastetFeil = shouldThrow<IllegalStateException> {
                service.meldPaaDirekte(deltaker.id, decoratedRequest)
            }

            // Assert
            kastetFeil shouldBe feil
            verify(exactly = 1) { innsokService.nyttInnsokUtkastGodkjentAvNav(forventet, deltaker.status) }
            verify { listOf(distribuerEndringService, deltakerProducerService) wasNot Called }
        }
    }

    private fun stubDeltakere(
        opprinnelig: Deltaker,
        nyStatus: DeltakerStatus.Type,
        erDeltMedValp: Boolean = false,
    ): Deltaker {
        val oppdatert = opprinnelig.copy(
            status = lagDeltakerStatus(nyStatus),
            gjennomforing = opprinnelig.gjennomforing.copy(
                status = if (erDeltMedValp) GjennomforingStatusType.GJENNOMFORES else GjennomforingStatusType.KLADD,
            ),
        )
        val medVedtak = oppdatert.copy(
            vedtaksinformasjon = lagVedtak(
                deltakerVedVedtak = oppdatert,
                opprettetAv = navAnsatt,
                opprettetAvEnhet = navEnhet,
            ).tilVedtaksInformasjon(),
        )
        every { deltakerService.getOrThrow(opprinnelig.id) } returnsMany listOf(opprinnelig, oppdatert)
        every { lagringService.lagreVedtakIkkeFattet(oppdatert, navAnsatt, navEnhet) } answers {
            iTransaksjon shouldBe true
            medVedtak
        }
        return medVedtak
    }

    private fun verifiserRekkefolge(
        opprinnelig: Deltaker,
        forventet: Deltaker,
        nyStatus: DeltakerStatus.Type,
    ) {
        coVerifyOrder {
            deltakerService.getOrThrow(opprinnelig.id)
            arrangorService.hentArrangor(request.arrangorUnderenhet)
            navEnhetService.hentEllerOpprettNavEnhet(navEnhet.enhetsnummer)
            navAnsattService.hentEllerOpprettNavAnsatt(navAnsatt.navIdent)
            kategoriseringClient.hentOpplaringKategorisering(kategorisering.tiltakskode)
            Database.transaction<Deltaker>(any())
            gjennomforingRepository.update(EnkeltplassGjennomforingUpdateDbo(opprinnelig.gjennomforing.id, arrangor.id))
            deltakerService.lagreDeltakerStatus(
                opprinnelig.id,
                match { it.type == nyStatus },
                opprinnelig.sluttdato != request.sluttdato,
            )
            deltakerRepository.updateEnkeltplass(
                EnkeltplassDeltakerUpdateDbo(
                    id = opprinnelig.id,
                    startdato = request.startdato,
                    sluttdato = request.sluttdato,
                    deltakelsesinnhold = Deltakelsesinnhold(
                        opprinnelig.gjennomforing.tiltakstype.innhold
                            ?.ledetekst,
                        listOf(Innhold.createFritekstInnhold(request.beskrivelse)),
                    ),
                    dagerPerUke = request.dagerPerUke?.toFloat(),
                ),
            )
            lagringService.lagreKategoriseringOgPrisinfo(
                opprinnelig.gjennomforing.id,
                request.kodeverkValg,
                request.sertifiseringValg,
                request.prisinformasjon,
                kategorisering,
            )
            deltakerService.getOrThrow(opprinnelig.id)
            lagringService.lagreVedtakIkkeFattet(any(), navAnsatt, navEnhet)
            if (nyStatus == DeltakerStatus.Type.SOKT_INN) {
                innsokService.nyttInnsokUtkastGodkjentAvNav(forventet, opprinnelig.status)
            }
            gjennomforingProducerService.produserGjennomforingUpsert(forventet, navAnsatt.navIdent, navEnhet.enhetsnummer)
            distribuerEndringService.produceHendelseForUtkast(forventet, navAnsatt, navEnhet, any())
            deltakerProducerService.produce(
                deltaker = forventet,
                forcedUpdate = false,
                publiserTilDeltakerV1 = false,
                publiserTilDeltakerEksternV1 = false,
                publiserTilDeltakerV2 = true,
            )
        }
        verify(exactly = 1) { Database.transaction<Deltaker>(any()) }
        verify(exactly = 2) { deltakerService.getOrThrow(opprinnelig.id) }
        iTransaksjon shouldBe false
    }

    private fun verifiserIngenOppslagEllerLagring() {
        verify(exactly = 1) { deltakerService.getOrThrow(deltaker.id) }
        verify(exactly = 0) { deltakerService.lagreDeltakerStatus(any(), any(), any()) }
        verify {
            listOf(
                Database,
                arrangorService,
                navEnhetService,
                navAnsattService,
                kategoriseringClient,
                gjennomforingRepository,
                deltakerRepository,
                lagringService,
                innsokService,
                gjennomforingProducerService,
                distribuerEndringService,
                deltakerProducerService,
            ) wasNot Called
        }
    }
}
