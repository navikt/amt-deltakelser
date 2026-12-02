package no.nav.amt.deltaker.enkeltplass

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.HendelseAgent
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.Prisinformasjon
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.repository.PrisinfoGjennomforingLinkRepository
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter.toPrisinfoDbo
import no.nav.amt.deltaker.repository.PrisinfoRepository
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo.TotrinnskontrollStatus
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.deltaker.utils.IntegrationTestWithDbBase
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestRepository
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import no.nav.amt.lib.utils.database.Database
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class EnkeltplassPrisinformasjonServiceIntegrationTest : IntegrationTestWithDbBase() {
    override val vedtakService: VedtakService by lazy { spyk(VedtakService(vedtakRepository = vedtakRepository)) }
    override val distribuerEndringService: DistribuerEndringService = mockk(relaxed = true)
    override val deltakerProducerService: DeltakerProducerService = mockk(relaxed = true)
    override val navAnsattService: NavAnsattService = mockk()

    private val gjennomforing = lagDeltakerliste(gjennomforingstype = GjennomforingType.Enkeltplass)
    private val deltaker = lagDeltaker(
        gjennomforing = gjennomforing,
        kilde = Kilde.ARENA,
        status = lagDeltakerStatus(statusType = DeltakerStatus.Type.SOKT_INN),
        sluttdato = LocalDate.now().plusMonths(1),
    )
    private val behandlerEnhet = lagNavEnhet()
    private val behandler = lagNavAnsatt(navIdent = "Z123456", navEnhetId = behandlerEnhet.id)
    private val godkjennerEnhet = lagNavEnhet()
    private val godkjenner = lagNavAnsatt(navIdent = "Z654321", navEnhetId = godkjennerEnhet.id)
    private val prisinfoId = UUID.randomUUID()
    private val pris = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Endret pris")
    private val service by lazy {
        EnkeltplassPrisinformasjonService(
            deltakerRepository = deltakerRepository,
            godkjenningService = EnkeltplassGodkjenningService(
                deltakerService = deltakerService,
                vedtakService = vedtakService,
                distribuerEndringService = distribuerEndringService,
                navAnsattService = navAnsattService,
            ),
            gjennomforingRepository = gjennomforingRepository,
            unleashToggle = unleashToggle,
        )
    }

    @BeforeEach
    fun settOpp() {
        TestRepository.insert(deltaker = deltaker)
        TestRepository.insert(navAnsatt = behandler)
        TestRepository.insert(navAnsatt = godkjenner)
        coEvery { navAnsattService.hentNavAnsattOgEnhet(navIdent = behandler.navIdent) } returns (behandler to behandlerEnhet)
        coEvery { navAnsattService.hentNavAnsattOgEnhet(navIdent = godkjenner.navIdent) } returns (godkjenner to godkjennerEnhet)
        every { unleashToggle.skalLeseArenaDataForTiltakstype(tiltakskode = any()) } returns true
    }

    @Nested
    inner class BehandleHendelse {
        @Test
        fun `manuell Arena-godkjenning oppretter pris og historikk uten vedtak eller statusendring`() = runTest {
            // Arrange
            val hendelse = godkjent()
            val forGodkjenning = deltakerRepository.get(id = deltaker.id).shouldNotBeNull()
            vedtakRepository.getForDeltaker(deltakerId = deltaker.id) shouldBe null

            // Act
            service.behandleHendelse(hendelse = hendelse)
            service.behandleHendelse(hendelse = hendelse)

            // Assert
            deltakerRepository.get(id = deltaker.id) shouldBe forGodkjenning
            deltakerRepository.get(id = deltaker.id)?.status?.type shouldBe DeltakerStatus.Type.SOKT_INN
            PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId = gjennomforing.id) shouldBe pris
            vedtakRepository.getForDeltaker(deltakerId = deltaker.id) shouldBe null
            verify(exactly = 1) {
                distribuerEndringService.produceHendelse(
                    deltaker = forGodkjenning,
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    endring = any(),
                )
            }
            verifiserIngenManuelleSideeffekter(prisendringPublisert = true)
        }

        @Test
        fun `manuell Komet-godkjenning fatter vedtak og oppdaterer status for SOKT_INN`() = runTest {
            // Arrange
            val kometDeltaker = deltaker.copy(kilde = Kilde.KOMET)
            deltakerRepository.upsert(deltaker = kometDeltaker)
            val lokalId = PrisinfoRepoAdapter.lagrePrisinfoEndring(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = pris,
                begrunnelse = "Endret pris",
            )
            vedtakService.opprettEllerOppdaterVedtak(
                fattetAvNav = true,
                endretAv = behandler,
                endretAvEnhet = behandlerEnhet,
                deltaker = kometDeltaker.toDeltakerVedVedtak(),
                fattetDato = null,
            )

            // Act
            service.behandleHendelse(hendelse = godkjent(prisinformasjonId = lokalId))

            // Assert
            val vedtak = vedtakRepository.getForDeltaker(deltakerId = deltaker.id).shouldNotBeNull()
            vedtak.fattet.shouldNotBeNull()
            deltakerRepository.get(id = deltaker.id)?.status?.type shouldBe DeltakerStatus.Type.DELTAR
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = lokalId)?.status shouldBe TotrinnskontrollStatus.GODKJENT
            verify(exactly = 1) {
                vedtakService.godkjentOkonomiFattVedtak(deltaker = any(), sistEndretAv = behandler, sistEndretAvEnhet = behandlerEnhet)
            }
        }

        @Test
        fun `systemgodkjent Arena-import sender endringsvedtak uten vedtak eller statusendring`() = runTest {
            // Arrange
            val forImport = deltakerRepository.get(id = deltaker.id).shouldNotBeNull()
            val hendelse = godkjent(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena")

            // Act
            service.behandleHendelse(hendelse = hendelse)
            service.behandleHendelse(hendelse = hendelse)

            // Assert
            deltakerRepository.get(id = deltaker.id) shouldBe forImport
            PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId = gjennomforing.id) shouldBe
                PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Overført fra Arena")
            verify(exactly = 1) {
                distribuerEndringService.produceHendelse(
                    deltaker = forImport,
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    endring = HendelseType.EnkeltplassGodkjennPrisendring(
                        prisinfo = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Overført fra Arena"),
                        begrunnelse = "Overført fra Arena",
                    ),
                )
            }
            verifiserIngenManuelleSideeffekter(prisendringPublisert = true)
        }

        @Test
        fun `historisk godkjenning erstatter ikke nyere lokal endring`() = runTest {
            // Arrange
            val gjeldendeId = PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 100),
            )
            Database.transaction {
                PrisinfoRepoAdapter.godkjennOkonomi(
                    gjennomforingId = gjennomforing.id,
                    prisinformasjonId = gjeldendeId,
                    godkjentAv = godkjenner.id,
                    godkjentAvEnhet = godkjennerEnhet.id,
                )
                PrisinfoRepository.upsertPrisinfo(
                    prisinfoDbo = pris.toPrisinfoDbo(
                        prisinfoId = prisinfoId,
                        gjennomforingId = gjennomforing.id,
                        status = TotrinnskontrollStatus.TIL_BEHANDLING,
                        begrunnelse = pris.begrunnelse,
                    ),
                )
            }
            val nyEndringId = PrisinfoRepoAdapter.lagrePrisinfoEndring(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 200),
                begrunnelse = "Nyere",
            )

            // Act
            service.behandleHendelse(hendelse = godkjent())

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)?.status shouldBe
                TotrinnskontrollStatus.GODKJENT
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(
                gjennomforingId = gjennomforing.id,
            ) shouldBe nyEndringId
            val gjeldendePrisinfo = PrisinfoRepository.hentPrisinfo(
                gjennomforingId = gjennomforing.id,
                rolle = PrisinfoDbo.Rolle.GJELDENDE,
            )
            gjeldendePrisinfo?.id shouldBe gjeldendeId
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `ukjent ikke-godkjent pris ignoreres`() = runTest {
            // Act
            service.behandleHendelse(hendelse = tilBehandling())
            service.behandleHendelse(hendelse = tilBehandling())

            // Assert
            PrisinfoRepository.harPrisinfo(gjennomforingId = gjennomforing.id) shouldBe false
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `mangler gjennomforing for hendelse gir feil`() = runTest {
            // Arrange
            val hendelse = godkjent(
                gjennomforingId = UUID.randomUUID(),
                system = "Tiltaksadministrasjon",
                begrunnelse = "Overført fra Arena",
            )

            // Act
            val exception = shouldThrow<IllegalStateException> {
                service.behandleHendelse(hendelse = hendelse)
            }

            // Assert
            val errorMessage = exception.message.shouldNotBeNull()
            errorMessage shouldContain "ikke mottatt fra Mulighetsrommet ennå"
            verifiserIngenManuelleSideeffekter()
        }
    }

    private fun verifiserIngenManuelleSideeffekter(prisendringPublisert: Boolean = false) {
        verify(exactly = 0) {
            vedtakService.godkjentOkonomiFattVedtak(deltaker = any(), sistEndretAv = any(), sistEndretAvEnhet = any())
        }
        verify(exactly = if (prisendringPublisert) 1 else 0) {
            distribuerEndringService.produceHendelse(
                deltaker = any(),
                navAnsatt = any(),
                enhet = any(),
                endring = any(),
            )
        }
        verify(exactly = 0) {
            distribuerEndringService.produceHendelseForUtkast(
                deltaker = any(),
                navAnsatt = any(),
                enhet = any(),
                block = any(),
            )
        }
        verify(exactly = 0) {
            deltakerProducerService.produce(
                deltaker = any(),
                forcedUpdate = any(),
                publiserTilDeltakerV1 = any(),
                publiserTilDeltakerEksternV1 = any(),
                publiserTilDeltakerV2 = any(),
            )
        }
    }

    private fun tilBehandling(prisinformasjonId: UUID = prisinfoId): EnkeltplassHendelsePayload =
        EnkeltplassHendelsePayload.PrisinformasjonTilBehandling(
            hendelseId = UUID.randomUUID(),
            gjennomforingId = gjennomforing.id,
            tidspunkt = Instant.parse("2026-11-30T12:00:00Z"),
            payload = EnkeltplassHendelsePayload.PrisinformasjonTilBehandlingPayload(
                totrinnskontrollId = prisinformasjonId,
                prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
                behandletAv = HendelseAgent.NavAnsatt(navIdent = behandler.navIdent),
                behandletBegrunnelse = "Endret pris",
            ),
        )

    private fun godkjent(
        gjennomforingId: UUID = gjennomforing.id,
        prisinformasjonId: UUID = prisinfoId,
        prisinformasjon: Prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
        system: String? = null,
        begrunnelse: String = "Endret pris",
    ): EnkeltplassHendelsePayload = EnkeltplassHendelsePayload.PrisinformasjonGodkjent(
        hendelseId = UUID.randomUUID(),
        gjennomforingId = gjennomforingId,
        tidspunkt = Instant.parse("2026-11-30T12:00:00Z"),
        payload = EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload(
            totrinnskontrollId = prisinformasjonId,
            prisinformasjon = prisinformasjon,
            behandletAv = HendelseAgent.NavAnsatt(navIdent = behandler.navIdent),
            behandletBegrunnelse = begrunnelse,
            besluttetAv = system?.let { HendelseAgent.System(system = it) } ?: HendelseAgent.NavAnsatt(navIdent = godkjenner.navIdent),
            besluttetBegrunnelse = null,
        ),
    )
}
