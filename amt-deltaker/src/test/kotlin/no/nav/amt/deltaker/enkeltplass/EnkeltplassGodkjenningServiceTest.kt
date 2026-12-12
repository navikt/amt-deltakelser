package no.nav.amt.deltaker.enkeltplass

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelseV1
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.Prisinformasjon
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter.PrisgodkjenningResultat
import no.nav.amt.deltaker.repository.PrisinfoRepository
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringRepository
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Tilskudd.Tilskuddstype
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
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

class EnkeltplassGodkjenningServiceTest {
    private val deltakerService = mockk<DeltakerService>()
    private val vedtakService = mockk<VedtakService>(relaxed = true)
    private val distribuerEndringService = mockk<DistribuerEndringService>(relaxed = true)
    private val navAnsattService = mockk<NavAnsattService>()
    private val deltakerEndringRepository = mockk<DeltakerEndringRepository>(relaxed = true)
    private val hovedvedtak = lagVedtak(fattet = LocalDateTime.of(2026, 11, 30, 12, 0))
    private val hendelseTidspunkt = Instant.parse("2026-11-30T12:00:00Z")
    private val forventetEndret = hendelseTidspunkt.atZone(ZoneId.systemDefault()).toLocalDateTime()
    private val service = EnkeltplassGodkjenningService(
        deltakerService = deltakerService,
        vedtakService = vedtakService,
        distribuerEndringService = distribuerEndringService,
        navAnsattService = navAnsattService,
        deltakerEndringRepository = deltakerEndringRepository,
    )
    private val gjennomforingId = UUID.randomUUID()
    private val prisinfoId = UUID.randomUUID()
    private val behandlerEnhet = lagNavEnhet()
    private val behandler = lagNavAnsatt(navIdent = "Z123456", navEnhetId = behandlerEnhet.id)
    private val godkjennerEnhet = lagNavEnhet()
    private val godkjenner = lagNavAnsatt(navIdent = "Z654321", navEnhetId = godkjennerEnhet.id)
    private var deltaker = lagDeltaker(
        gjennomforing = lagDeltakerliste(id = gjennomforingId),
        status = lagDeltakerStatus(statusType = DeltakerStatus.Type.DELTAR),
    )
    private var oppdatertDeltaker: Deltaker? = null

    @BeforeEach
    fun setup() {
        mockkObject(Database, PrisinfoRepoAdapter, PrisinfoRepository)
        every { Database.transaction<Any?>(block = any()) } answers { firstArg<() -> Any?>().invoke() }
        every {
            vedtakService.godkjentOkonomiFattVedtak(
                deltaker = any(),
                sistEndretAv = any(),
                sistEndretAvEnhet = any(),
            )
        } returns hovedvedtak
        every {
            PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                deltaker = any(),
                prisinformasjonId = any(),
                prisinformasjon = any(),
                begrunnelse = any(),
                godkjentAv = any(),
                godkjentAvEnhet = any(),
            )
        } returns PrisgodkjenningResultat.GJELDENDE_PRIS_GODKJENT
        every { PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) } returns null
        coEvery { navAnsattService.hentNavAnsattOgEnhet(navIdent = behandler.navIdent) } returns (behandler to behandlerEnhet)
        coEvery { navAnsattService.hentNavAnsattOgEnhet(navIdent = godkjenner.navIdent) } returns (godkjenner to godkjennerEnhet)
        every {
            deltakerService.upsertAndProduceDeltakerConditionally(deltaker = any(), beforeUpsert = any(), afterUpsert = any())
        } answers {
            val resultat = secondArg<(Deltaker) -> Deltaker?>().invoke(firstArg())
            oppdatertDeltaker = resultat
            resultat?.also { thirdArg<(Deltaker) -> Unit>().invoke(it) }
        }
    }

    @AfterEach
    fun ryddOpp() {
        unmockkObject(Database, PrisinfoRepoAdapter, PrisinfoRepository)
    }

    @Nested
    inner class GodkjennPrisinformasjon {
        @Test
        fun `førstegangsgodkjenning av ikke aktuell deltaker lagrer prisendring`() = runTest {
            // Arrange
            deltaker = deltaker.copy(
                kilde = Kilde.KOMET,
                status = lagDeltakerStatus(statusType = DeltakerStatus.Type.IKKE_AKTUELL),
                vedtaksinformasjon = null,
                startdato = null,
                sluttdato = null,
            )
            val innkommende = payload()

            // Act
            service.godkjennPrisinformasjon(deltaker = deltaker, payload = innkommende)

            // Assert
            coVerify(exactly = 1) { navAnsattService.hentNavAnsattOgEnhet(navIdent = behandler.navIdent) }
            coVerify(exactly = 1) { navAnsattService.hentNavAnsattOgEnhet(navIdent = godkjenner.navIdent) }
            verify(exactly = 1) {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = deltaker,
                    prisinformasjonId = prisinfoId,
                    prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Endret pris"),
                    begrunnelse = "Endret pris",
                    godkjentAv = godkjenner.id,
                    godkjentAvEnhet = godkjennerEnhet.id,
                )
            }
            verify {
                distribuerEndringService.produceHendelse(
                    deltaker = deltaker,
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    endring = any(),
                )
            }
        }

        @ParameterizedTest
        @ValueSource(strings = ["DELTAR", "VENTER_PA_OPPSTART", "FULLFORT", "IKKE_AKTUELL"])
        fun `Arena-godkjenning gir bare prisendringshendelse`(status: DeltakerStatus.Type) = runTest {
            // Arrange
            deltaker = deltaker.copy(
                kilde = Kilde.ARENA,
                status = lagDeltakerStatus(statusType = status),
                startdato = null,
                sluttdato = null,
            )

            // Act
            service.godkjennPrisinformasjon(deltaker = deltaker, payload = payload())

            // Assert
            oppdatertDeltaker shouldBe null
            verify(exactly = 0) {
                vedtakService.godkjentOkonomiFattVedtak(deltaker = any(), sistEndretAv = any(), sistEndretAvEnhet = any())
                deltakerService.upsertAndProduceDeltakerConditionally(deltaker = any(), beforeUpsert = any(), afterUpsert = any())
                distribuerEndringService.produceHendelseForUtkast(deltaker = any(), navAnsatt = any(), enhet = any(), block = any())
            }
            verify(exactly = 1) {
                distribuerEndringService.produceHendelse(
                    deltaker = deltaker,
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    endring = HendelseType.EnkeltplassGodkjennPrisendring(
                        prisinfo = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Endret pris"),
                        begrunnelse = "Endret pris",
                    ),
                )
            }
        }

        @Test
        fun `opprettet Arena-pris sender endringsvedtak med oppretter`() = runTest {
            // Arrange
            deltaker = deltaker.copy(kilde = Kilde.ARENA)
            val innkommende = arenaSystemPayload()

            // Act
            service.godkjennPrisinformasjon(deltaker = deltaker, payload = innkommende)

            // Assert
            verify(exactly = 1) {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = deltaker,
                    prisinformasjonId = prisinfoId,
                    prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Overført fra Arena"),
                    begrunnelse = "Overført fra Arena",
                    godkjentAv = behandler.id,
                    godkjentAvEnhet = behandlerEnhet.id,
                )
            }
            coVerify(exactly = 1) { navAnsattService.hentNavAnsattOgEnhet(navIdent = behandler.navIdent) }
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = godkjenner.navIdent) }
            verify {
                distribuerEndringService.produceHendelse(
                    deltaker = deltaker,
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    endring = HendelseType.EnkeltplassGodkjennPrisendring(
                        prisinfo = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Overført fra Arena"),
                        begrunnelse = "Overført fra Arena",
                    ),
                )
            }
            verify(exactly = 1) {
                deltakerEndringRepository.upsert(
                    deltakerEndring = match {
                        it.id == prisinfoId &&
                            it.endret == forventetEndret &&
                            it.endretAv == behandler.id &&
                            it.endretAvEnhet == behandlerEnhet.id &&
                            it.endring == DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak(
                                prisinformasjonId = prisinfoId,
                                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Overført fra Arena"),
                            )
                    },
                    behandletTidspunkt = any(),
                )
            }
            verify(exactly = 0) {
                vedtakService.godkjentOkonomiFattVedtak(deltaker = any(), sistEndretAv = any(), sistEndretAvEnhet = any())
                deltakerService.upsertAndProduceDeltakerConditionally(
                    deltaker = any(),
                    beforeUpsert = any(),
                    afterUpsert = any(),
                )
                distribuerEndringService.produceHendelseForUtkast(
                    deltaker = any(),
                    navAnsatt = any(),
                    enhet = any(),
                    block = any(),
                )
            }
        }

        @ParameterizedTest
        @EnumSource(PrisgodkjenningResultat::class)
        fun `opprettet pris sender endringsvedtak bare for gjeldende pris`(resultat: PrisgodkjenningResultat) = runTest {
            // Arrange
            deltaker = deltaker.copy(kilde = Kilde.ARENA)
            every {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = any(),
                    prisinformasjonId = any(),
                    prisinformasjon = any(),
                    begrunnelse = any(),
                    godkjentAv = any(),
                    godkjentAvEnhet = any(),
                )
            } returns resultat

            // Act
            service.godkjennPrisinformasjon(deltaker = deltaker, payload = arenaSystemPayload())

            // Assert
            verify(exactly = if (resultat == PrisgodkjenningResultat.GJELDENDE_PRIS_GODKJENT) 1 else 0) {
                distribuerEndringService.produceHendelse(
                    deltaker = deltaker,
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    endring = any(),
                )
            }
            verify(exactly = if (resultat == PrisgodkjenningResultat.GJELDENDE_PRIS_GODKJENT) 1 else 0) {
                deltakerEndringRepository.upsert(
                    deltakerEndring = match {
                        it.endring == DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak(
                            prisinformasjonId = prisinfoId,
                            prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Overført fra Arena"),
                        )
                    },
                    behandletTidspunkt = any(),
                )
            }
            verify(exactly = 0) {
                vedtakService.godkjentOkonomiFattVedtak(deltaker = any(), sistEndretAv = any(), sistEndretAvEnhet = any())
                deltakerService.upsertAndProduceDeltakerConditionally(
                    deltaker = any(),
                    beforeUpsert = any(),
                    afterUpsert = any(),
                )
                distribuerEndringService.produceHendelseForUtkast(
                    deltaker = any(),
                    navAnsatt = any(),
                    enhet = any(),
                    block = any(),
                )
            }
        }

        @Test
        fun `godkjent duplikat hoppes over før ansattoppslag`() = runTest {
            // Arrange
            every { PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) } returns PrisinfoDbo(
                id = prisinfoId,
                gjennomforingId = gjennomforingId,
                prisinfoJsonSubtype = "Anskaffelse",
                anskaffelsePris = 12000,
                status = PrisinfoDbo.TotrinnskontrollStatus.GODKJENT,
            )

            // Act
            service.godkjennPrisinformasjon(deltaker = deltaker, payload = payload())

            // Assert
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = any<String>()) }
            verify(exactly = 0) {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = any(),
                    prisinformasjonId = any(),
                    prisinformasjon = any(),
                    begrunnelse = any(),
                    godkjentAv = any(),
                    godkjentAvEnhet = any(),
                )
            }
            verifyIngenManuelleSideeffekter()
        }

        @Test
        fun `avviser pris-ID som tilhører en annen gjennomføring før ansattoppslag`() = runTest {
            // Arrange
            every { PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) } returns PrisinfoDbo(
                id = prisinfoId,
                gjennomforingId = UUID.randomUUID(),
                prisinfoJsonSubtype = "Anskaffelse",
                anskaffelsePris = 12000,
                status = PrisinfoDbo.TotrinnskontrollStatus.GODKJENT,
            )

            // Act
            shouldThrow<IllegalArgumentException> {
                service.godkjennPrisinformasjon(deltaker = deltaker, payload = payload())
            }

            // Assert
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = any<String>()) }
            verifyIngenManuelleSideeffekter()
        }

        @Test
        fun `avviser annen hendelsestype før oppslag og lagring`() = runTest {
            // Arrange
            val ugyldig = EnkeltplassHendelseV1.PrisinformasjonTilBehandling(
                hendelseId = UUID.randomUUID(),
                gjennomforingId = gjennomforingId,
                tidspunkt = Instant.parse("2026-11-30T12:00:00Z"),
                payload = EnkeltplassHendelseV1.PrisinformasjonTilBehandling.Payload(
                    totrinnskontrollId = prisinfoId,
                    prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
                    behandletAv = behandler.navIdent,
                    behandletBegrunnelse = "Endret pris",
                ),
            )

            // Act
            shouldThrow<IllegalArgumentException> { service.godkjennPrisinformasjon(deltaker = deltaker, payload = ugyldig) }

            // Assert
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = any<String>()) }
            verify(exactly = 0) {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = any(),
                    prisinformasjonId = any(),
                    prisinformasjon = any(),
                    begrunnelse = any(),
                    godkjentAv = any(),
                    godkjentAvEnhet = any(),
                )
            }
            verifyIngenManuelleSideeffekter()
        }

        @Test
        fun `lagrer tilskudd som sortert liste med gjenbruk av tilskuddstype`() = runTest {
            // Arrange
            val innkommende = payload(
                pris = Prisinformasjon.Tilskudd(
                    tilskudd = mapOf(Tilskuddstype.EKSAMENSGEBYR to 200, Tilskuddstype.SKOLEPENGER to 1000),
                    tilleggsopplysninger = null,
                ),
            )

            // Act
            service.godkjennPrisinformasjon(deltaker = deltaker, payload = innkommende)

            // Assert
            verify {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = deltaker,
                    prisinformasjonId = prisinfoId,
                    prisinformasjon = PrisinformasjonDto.Tilskudd(
                        tilskudd = listOf(
                            PrisinformasjonDto.Tilskudd.TilskuddInfo(type = Tilskuddstype.SKOLEPENGER, pris = 1000),
                            PrisinformasjonDto.Tilskudd.TilskuddInfo(type = Tilskuddstype.EKSAMENSGEBYR, pris = 200),
                        ),
                        tilleggsopplysninger = null,
                        begrunnelse = "Endret pris",
                    ),
                    begrunnelse = "Endret pris",
                    godkjentAv = godkjenner.id,
                    godkjentAvEnhet = godkjennerEnhet.id,
                )
            }
        }

        @Test
        fun `godkjenning attribueres til beslutter mens historikk attribueres til behandler`() = runTest {
            // Arrange
            val innkommende = payload()

            // Act
            service.godkjennPrisinformasjon(deltaker = deltaker, payload = innkommende)

            // Assert
            verify {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = deltaker,
                    prisinformasjonId = prisinfoId,
                    prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Endret pris"),
                    begrunnelse = "Endret pris",
                    godkjentAv = godkjenner.id,
                    godkjentAvEnhet = godkjennerEnhet.id,
                )
            }
            verify {
                distribuerEndringService.produceHendelse(
                    deltaker = deltaker,
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    endring = HendelseType.EnkeltplassGodkjennPrisendring(
                        prisinfo = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Endret pris"),
                        begrunnelse = "Endret pris",
                    ),
                )
            }
            verify(exactly = 1) {
                deltakerEndringRepository.upsert(
                    deltakerEndring = match {
                        it.id == prisinfoId &&
                            it.endret == forventetEndret &&
                            it.endretAv == behandler.id &&
                            it.endretAvEnhet == behandlerEnhet.id &&
                            it.endring == DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak(
                                prisinformasjonId = prisinfoId,
                                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Endret pris"),
                            )
                    },
                    behandletTidspunkt = any(),
                )
            }
            verify(exactly = 0) {
                vedtakService.godkjentOkonomiFattVedtak(deltaker = any(), sistEndretAv = any(), sistEndretAvEnhet = any())
            }
        }

        @ParameterizedTest
        @CsvSource(
            "KOMET, -10, -1, FULLFORT",
            "KOMET, 1, 10, VENTER_PA_OPPSTART",
            "KOMET, -1, 10, DELTAR",
            "ARENA, -1, 10, DELTAR",
        )
        fun `første godkjenning fatter vedtak og oppdaterer status etter datoene`(
            kilde: Kilde,
            startOmDager: Long,
            sluttOmDager: Long,
            forventetStatus: DeltakerStatus.Type,
        ) = runTest {
            // Arrange
            deltaker = deltaker.copy(
                kilde = kilde,
                status = lagDeltakerStatus(statusType = DeltakerStatus.Type.SOKT_INN),
                startdato = LocalDate.now().plusDays(startOmDager),
                sluttdato = LocalDate.now().plusDays(sluttOmDager),
            )
            // Act
            service.godkjennPrisinformasjon(deltaker = deltaker, payload = payload())

            // Assert
            oppdatertDeltaker?.status?.type shouldBe forventetStatus
            verify {
                vedtakService.godkjentOkonomiFattVedtak(
                    deltaker = deltaker,
                    sistEndretAv = behandler,
                    sistEndretAvEnhet = behandlerEnhet,
                )
            }
            verify(exactly = 1) {
                deltakerEndringRepository.upsert(
                    deltakerEndring = match {
                        it.id == prisinfoId &&
                            it.deltakerId == deltaker.id &&
                            it.endret == forventetEndret &&
                            it.endretAv == behandler.id &&
                            it.endretAvEnhet == behandlerEnhet.id &&
                            it.endring == DeltakerEndring.Endring.GodkjennPrisinfoHovedvedtak(
                                prisinformasjonId = prisinfoId,
                                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Endret pris"),
                                vedtak = hovedvedtak,
                            )
                    },
                    behandletTidspunkt = any(),
                )
            }
            verify {
                distribuerEndringService.produceHendelseForUtkast(
                    deltaker = oppdatertDeltaker!!,
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    block = any(),
                )
            }
            verify(exactly = 0) { Database.transaction<Any?>(block = any()) }
        }

        @ParameterizedTest
        @ValueSource(strings = ["SOKT_INN", "DELTAR"])
        fun `historisk godkjenning gir ingen deltakerendring eller hendelse`(status: String) = runTest {
            // Arrange
            deltaker = deltaker.copy(status = lagDeltakerStatus(statusType = DeltakerStatus.Type.valueOf(status)))
            every {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = any(),
                    prisinformasjonId = any(),
                    prisinformasjon = any(),
                    begrunnelse = any(),
                    godkjentAv = any(),
                    godkjentAvEnhet = any(),
                )
            } returns PrisgodkjenningResultat.HISTORISK_PRIS_GODKJENT

            // Act
            service.godkjennPrisinformasjon(deltaker = deltaker, payload = payload())

            // Assert
            oppdatertDeltaker shouldBe null
            verifyIngenManuelleSideeffekter()
        }

        @ParameterizedTest
        @ValueSource(strings = ["SOKT_INN", "DELTAR"])
        fun `ferdig godkjenning overskrives ikke og gjentar ikke sideeffekter`(status: DeltakerStatus.Type) = runTest {
            // Arrange
            deltaker = deltaker.copy(status = lagDeltakerStatus(statusType = status))
            every {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = any(),
                    prisinformasjonId = any(),
                    prisinformasjon = any(),
                    begrunnelse = any(),
                    godkjentAv = any(),
                    godkjentAvEnhet = any(),
                )
            } returns PrisgodkjenningResultat.ALLEREDE_GODKJENT

            // Act
            service.godkjennPrisinformasjon(deltaker = deltaker, payload = payload())

            // Assert
            oppdatertDeltaker shouldBe null
            verify(exactly = 1) {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = deltaker,
                    prisinformasjonId = any(),
                    prisinformasjon = any(),
                    begrunnelse = any(),
                    godkjentAv = any(),
                    godkjentAvEnhet = any(),
                )
            }
            verifyIngenManuelleSideeffekter()
        }

        @Test
        fun `feil i godkjenning propagerer for retry`() = runTest {
            // Arrange
            every {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = any(),
                    prisinformasjonId = any(),
                    prisinformasjon = any(),
                    begrunnelse = any(),
                    godkjentAv = any(),
                    godkjentAvEnhet = any(),
                )
            } throws IllegalStateException("Feil i godkjenning")

            // Act
            shouldThrow<IllegalStateException> { service.godkjennPrisinformasjon(deltaker = deltaker, payload = payload()) }

            // Assert
            verifyIngenManuelleSideeffekter()
        }
    }

    private fun verifyIngenManuelleSideeffekter() {
        verify(exactly = 0) { deltakerEndringRepository.upsert(deltakerEndring = any(), behandletTidspunkt = any()) }
        verify(exactly = 0) {
            vedtakService.godkjentOkonomiFattVedtak(deltaker = any(), sistEndretAv = any(), sistEndretAvEnhet = any())
        }
        verify(exactly = 0) {
            distribuerEndringService.produceHendelse(
                deltaker = any(),
                navAnsatt = any(),
                enhet = any(),
                endring = any(),
            )
        }
        verify(exactly = 0) {
            distribuerEndringService.produceHendelseForUtkast(deltaker = any(), navAnsatt = any(), enhet = any(), block = any())
        }
    }

    private fun payload(
        pris: Prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
        begrunnelse: String = "Endret pris",
    ): EnkeltplassHendelseV1 = EnkeltplassHendelseV1.PrisinformasjonGodkjent(
        hendelseId = UUID.randomUUID(),
        gjennomforingId = gjennomforingId,
        tidspunkt = hendelseTidspunkt,
        payload = EnkeltplassHendelseV1.PrisinformasjonBesluttetPayload(
            totrinnskontrollId = prisinfoId,
            prisinformasjon = pris,
            behandletAv = behandler.navIdent,
            behandletBegrunnelse = begrunnelse,
            besluttetAv = godkjenner.navIdent,
            besluttetBegrunnelse = null,
        ),
    )

    private fun arenaSystemPayload(begrunnelse: String = "Overført fra Arena"): EnkeltplassHendelseV1 =
        EnkeltplassHendelseV1.PrisinformasjonOpprettet(
            hendelseId = UUID.randomUUID(),
            gjennomforingId = gjennomforingId,
            tidspunkt = hendelseTidspunkt,
            payload = EnkeltplassHendelseV1.PrisinformasjonOpprettet.Payload(
                totrinnskontrollId = prisinfoId,
                prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
                opprettetAv = behandler.navIdent,
                opprettetBegrunnelse = begrunnelse,
            ),
        )
}
