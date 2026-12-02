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
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.HendelseAgent
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.Prisinformasjon
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter.PrisgodkjenningResultat
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.internapi.hendelse.HendelseType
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
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.util.UUID

class EnkeltplassGodkjenningServiceTest {
    private val deltakerService = mockk<DeltakerService>()
    private val vedtakService = mockk<VedtakService>(relaxed = true)
    private val distribuerEndringService = mockk<DistribuerEndringService>(relaxed = true)
    private val navAnsattService = mockk<NavAnsattService>()
    private val service = EnkeltplassGodkjenningService(
        deltakerService = deltakerService,
        vedtakService = vedtakService,
        distribuerEndringService = distribuerEndringService,
        navAnsattService = navAnsattService,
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
        mockkObject(Database, PrisinfoRepoAdapter)
        every { Database.transaction<Any?>(block = any()) } answers { firstArg<() -> Any?>().invoke() }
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
        unmockkObject(Database, PrisinfoRepoAdapter)
    }

    @Nested
    inner class GodkjennPrisinformasjon {
        @Test
        fun `førstegangsgodkjenning av ikke aktuell Komet-deltaker ignoreres før ansattoppslag`() = runTest {
            // Arrange
            deltaker = deltaker.copy(
                kilde = Kilde.KOMET,
                status = lagDeltakerStatus(statusType = DeltakerStatus.Type.IKKE_AKTUELL),
                vedtaksinformasjon = null,
                startdato = null,
                sluttdato = null,
            )
            val innkommende = payload().copy(behandletBegrunnelse = null)

            // Act
            service.godkjennPrisinformasjon(deltaker = deltaker, payload = innkommende)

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
                Database.transaction<Any?>(block = any())
                deltakerService.upsertAndProduceDeltakerConditionally(deltaker = any(), beforeUpsert = any(), afterUpsert = any())
            }
            verifyIngenManuelleSideeffekter()
        }

        @ParameterizedTest
        @ValueSource(strings = ["SOKT_INN", "DELTAR", "VENTER_PA_OPPSTART", "FULLFORT", "IKKE_AKTUELL"])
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

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `avviser systemaktører i manuell godkjenningsflyt`(systemSomBehandler: Boolean) = runTest {
            // Arrange
            val system = HendelseAgent.System(system = "Tiltaksadministrasjon")
            val ugyldig = if (systemSomBehandler) payload(behandletAv = system) else payload().copy(besluttetAv = system)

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
        fun `avviser ugyldig pris uten lagring`() = runTest {
            // Arrange
            val ugyldig = payload(pris = Prisinformasjon.Anskaffelse(pris = -1))

            // Act
            shouldThrow<IllegalArgumentException> {
                service.godkjennPrisinformasjon(deltaker = deltaker, payload = ugyldig)
            }

            // Assert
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
            verify(exactly = 0) {
                vedtakService.godkjentOkonomiFattVedtak(deltaker = any(), sistEndretAv = any(), sistEndretAvEnhet = any())
            }
        }

        @ParameterizedTest
        @CsvSource("-10,-1,FULLFORT", "1,10,VENTER_PA_OPPSTART", "-1,10,DELTAR")
        fun `første godkjenning fatter vedtak og oppdaterer status etter datoene`(
            startOmDager: Long,
            sluttOmDager: Long,
            forventetStatus: DeltakerStatus.Type,
        ) = runTest {
            // Arrange
            deltaker = deltaker.copy(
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
        behandletAv: HendelseAgent = HendelseAgent.NavAnsatt(navIdent = behandler.navIdent),
    ): EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload = EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload(
        totrinnskontrollId = prisinfoId,
        prisinformasjon = pris,
        behandletAv = behandletAv,
        behandletBegrunnelse = begrunnelse,
        besluttetAv = HendelseAgent.NavAnsatt(navIdent = godkjenner.navIdent),
        besluttetBegrunnelse = null,
    )
}
