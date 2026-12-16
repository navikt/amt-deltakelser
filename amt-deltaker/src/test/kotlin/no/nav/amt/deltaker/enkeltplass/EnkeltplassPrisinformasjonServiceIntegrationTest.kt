package no.nav.amt.deltaker.enkeltplass

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelseV1
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.Prisinformasjon
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.repository.DeltakerStatusRepository
import no.nav.amt.deltaker.repository.PrisinfoGjennomforingLinkRepository
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepository
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo.TotrinnskontrollStatus
import no.nav.amt.deltaker.repository.toPrisinfoDbo
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.deltaker.utils.IntegrationTestWithDbBase
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestRepository
import no.nav.amt.internapi.hendelse.HendelseType
import no.nav.amt.lib.models.deltaker.DeltakerEndring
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
        EnkeltplassHendelseService(
            deltakerRepository = deltakerRepository,
            godkjenningService = EnkeltplassGodkjenningService(
                deltakerService = deltakerService,
                vedtakService = vedtakService,
                distribuerEndringService = distribuerEndringService,
                navAnsattService = navAnsattService,
                deltakerEndringRepository = deltakerEndringRepository,
            ),
        )
    }

    @BeforeEach
    fun settOpp() {
        TestRepository.insert(deltaker = deltaker)
        TestRepository.insert(navAnsatt = behandler)
        TestRepository.insert(navAnsatt = godkjenner)
        coEvery { navAnsattService.hentNavAnsattOgEnhet(navIdent = behandler.navIdent) } returns (behandler to behandlerEnhet)
        coEvery { navAnsattService.hentNavAnsattOgEnhet(navIdent = godkjenner.navIdent) } returns (godkjenner to godkjennerEnhet)
    }

    @Nested
    inner class BehandleHendelse {
        @Test
        fun `manuell Arena-godkjenning av deltaker som deltar oppretter pris uten statusendring`() = runTest {
            // Arrange
            val deltakerSomDeltar = deltaker.copy(status = lagDeltakerStatus(statusType = DeltakerStatus.Type.DELTAR))
            deltakerRepository.upsert(deltaker = deltakerSomDeltar)
            DeltakerStatusRepository.lagreStatus(deltaker.id, deltakerSomDeltar.status)
            DeltakerStatusRepository.deaktiverTidligereStatuser(
                deltakerId = deltaker.id,
                excludeStatusId = deltakerSomDeltar.status.id,
                erDeltakerSluttdatoEndret = true,
            )
            val hendelse = godkjent()
            val forGodkjenning = deltakerRepository.get(id = deltaker.id).shouldNotBeNull()
            vedtakRepository.getForDeltaker(deltakerId = deltaker.id) shouldBe null

            // Act
            service.behandleHendelse(hendelse = hendelse)
            service.behandleHendelse(hendelse = hendelse)

            // Assert
            deltakerRepository.get(id = deltaker.id) shouldBe forGodkjenning
            deltakerRepository.get(id = deltaker.id)?.status?.type shouldBe DeltakerStatus.Type.DELTAR
            PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId = gjennomforing.id) shouldBe pris
            vedtakRepository.getForDeltaker(deltakerId = deltaker.id) shouldBe null
            deltakerEndringRepository
                .getForDeltaker(deltaker.id)
                .single()
                .endring
                .shouldBeInstanceOf<DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak>()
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
            val lokalId = PrisinfoRepoAdapter.lagreNyVentendePrisinfo(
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
            val lagretGodkjenning = deltakerEndringRepository
                .getForDeltaker(deltaker.id)
                .single()
                .endring
                .shouldBeInstanceOf<DeltakerEndring.Endring.GodkjennPrisinfoHovedvedtak>()
            lagretGodkjenning.vedtak shouldBe vedtak
            verify(exactly = 1) {
                vedtakService.godkjentOkonomiFattVedtak(deltaker = any(), sistEndretAv = behandler, sistEndretAvEnhet = behandlerEnhet)
            }
        }

        @Test
        fun `opprettet Arena-pris sender endringsvedtak uten vedtak eller statusendring`() = runTest {
            // Arrange
            val forImport = deltakerRepository.get(id = deltaker.id).shouldNotBeNull()
            val hendelse = opprettet(begrunnelse = "Overført fra Arena")

            // Act
            service.behandleHendelse(hendelse = hendelse)
            service.behandleHendelse(hendelse = hendelse)

            // Assert
            deltakerRepository.get(id = deltaker.id) shouldBe forImport
            PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId = gjennomforing.id) shouldBe
                PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Overført fra Arena")
            deltakerEndringRepository
                .getForDeltaker(deltaker.id)
                .single()
                .endring
                .shouldBeInstanceOf<DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak>()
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
        fun `opprettet Arena-pris blir gjeldende og beholder nyere lokal prisendring`() = runTest {
            // Arrange
            val lokalPris = PrisinformasjonDto.Anskaffelse(pris = 13000, begrunnelse = "Nyere lokal pris")
            val lokalEndringId = PrisinfoRepoAdapter.lagreNyVentendePrisinfo(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = lokalPris,
                begrunnelse = "Nyere lokal pris",
            )
            val hendelse = opprettet(
                prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
                begrunnelse = "Første pris fra Arena",
            )

            // Act
            service.behandleHendelse(hendelse = hendelse)
            service.behandleHendelse(hendelse = hendelse)

            // Assert
            val arenaPris = PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId).shouldNotBeNull()
            arenaPris.status shouldBe TotrinnskontrollStatus.GODKJENT
            arenaPris.anskaffelsePris shouldBe 12000
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(
                gjennomforingId = gjennomforing.id,
            ) shouldBe lokalEndringId
            val gjeldendePrisinfo = PrisinfoRepository
                .hentPrisinfo(
                    gjennomforingId = gjennomforing.id,
                    rolle = PrisinfoDbo.Rolle.GJELDENDE,
                )
            gjeldendePrisinfo?.id shouldBe prisinfoId
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = lokalEndringId)?.status shouldBe
                TotrinnskontrollStatus.SENDT
            val arenaPrisDto = PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Første pris fra Arena")
            PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId = gjennomforing.id) shouldBe arenaPrisDto
            deltakerEndringRepository
                .getForDeltaker(deltaker.id)
                .single()
                .endring
                .shouldBeInstanceOf<DeltakerEndring.Endring.GodkjennPrisinfoEndringsvedtak>()
            verifiserIngenManuelleSideeffekter(prisendringPublisert = true)

            // Trekk tilbake lokal prisendring og kontroller at Arena-prisen fortsatt er gjeldende.
            PrisinfoRepoAdapter.tilbakekallPrisinfoEndring(gjennomforingId = gjennomforing.id) shouldBe lokalEndringId
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(
                gjennomforingId = gjennomforing.id,
            ) shouldBe null
            val gjeldendePrisinfoEtterTilbakekall = PrisinfoRepository
                .hentPrisinfo(
                    gjennomforingId = gjennomforing.id,
                    rolle = PrisinfoDbo.Rolle.GJELDENDE,
                )
            gjeldendePrisinfoEtterTilbakekall?.id shouldBe prisinfoId
            PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId = gjennomforing.id) shouldBe arenaPrisDto
        }

        @Test
        fun `opprettet Arena-pris erstatter ikke nyere godkjent lokal pris`() = runTest {
            // Arrange
            val lokalPris = PrisinformasjonDto.Anskaffelse(pris = 13000)
            val lokalEndringId = PrisinfoRepoAdapter.lagreNyVentendePrisinfo(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = lokalPris,
                begrunnelse = "Nyere lokal pris",
            )
            Database.transaction {
                PrisinfoRepoAdapter.godkjennOkonomi(
                    gjennomforingId = gjennomforing.id,
                    prisinformasjonId = lokalEndringId,
                    godkjentAv = godkjenner.id,
                    godkjentAvEnhet = godkjennerEnhet.id,
                )
            }
            val hendelse = opprettet(
                prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
                begrunnelse = "Første pris fra Arena",
            )

            // Act
            service.behandleHendelse(hendelse = hendelse)
            service.behandleHendelse(hendelse = hendelse)

            // Assert
            val arenaPris = PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId).shouldNotBeNull()
            arenaPris.status shouldBe TotrinnskontrollStatus.GODKJENT
            arenaPris.anskaffelsePris shouldBe 12000

            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(
                gjennomforingId = gjennomforing.id,
            ) shouldBe null
            val gjeldendePrisinfo = PrisinfoRepository.hentPrisinfo(
                gjennomforingId = gjennomforing.id,
                rolle = PrisinfoDbo.Rolle.GJELDENDE,
            )
            val gjeldendePris = gjeldendePrisinfo.shouldNotBeNull()

            gjeldendePris.id shouldBe lokalEndringId
            gjeldendePris.anskaffelsePris shouldBe 13000
            PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId = gjennomforing.id) shouldBe
                lokalPris.copy(begrunnelse = "Nyere lokal pris")

            deltakerEndringRepository.getForDeltaker(deltaker.id).shouldBeEmpty()
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `ukjent pris-ID avvises for Komet-enkeltplass`() = runTest {
            // Arrange
            deltakerRepository.upsert(deltaker = deltaker.copy(kilde = Kilde.KOMET))
            val hendelse = opprettet()

            // Act
            val exception = shouldThrow<IllegalArgumentException> {
                service.behandleHendelse(hendelse = hendelse)
            }

            // Assert
            exception.message shouldContain "Ukjent pris-ID kan bare opprettes for en Arena-enkeltplass"
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe null
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `pris-ID fra annen gjennomføring avvises`() = runTest {
            // Arrange
            val annenGjennomforing = lagDeltakerliste(gjennomforingstype = GjennomforingType.Enkeltplass)
            TestRepository.insert(annenGjennomforing)
            val prisinfoIdFraAnnenGjennomforing = PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(
                gjennomforingId = annenGjennomforing.id,
                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 12000),
            )
            val hendelse = opprettet(prisinformasjonId = prisinfoIdFraAnnenGjennomforing)

            // Act
            val exception = shouldThrow<IllegalArgumentException> {
                service.behandleHendelse(hendelse = hendelse)
            }

            // Assert
            exception.message shouldBe "Prisinformasjon $prisinfoIdFraAnnenGjennomforing tilhører en annen gjennomføring"
            PrisinfoRepository.hentPrisinfo(
                gjennomforingId = gjennomforing.id,
                rolle = PrisinfoDbo.Rolle.ENDRING,
            ) shouldBe null
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoIdFraAnnenGjennomforing)?.gjennomforingId shouldBe
                annenGjennomforing.id
            verifiserIngenManuelleSideeffekter()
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
            val nyEndringId = PrisinfoRepoAdapter.lagreNyVentendePrisinfo(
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
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe null
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `mangler deltaker for hendelsens gjennomføring gir feil`() = runTest {
            // Arrange
            val hendelse = opprettet(
                gjennomforingId = UUID.randomUUID(),
                begrunnelse = "Overført fra Arena",
            )

            // Act
            val exception = shouldThrow<NoSuchElementException> {
                service.behandleHendelse(hendelse = hendelse)
            }

            // Assert
            val errorMessage = exception.message.shouldNotBeNull()
            errorMessage shouldContain "Ingen enkeltplassdeltaker for deltakerliste"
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

    private fun tilBehandling(prisinformasjonId: UUID = prisinfoId): EnkeltplassHendelseV1 =
        EnkeltplassHendelseV1.PrisinformasjonTilBehandling(
            hendelseId = UUID.randomUUID(),
            gjennomforingId = gjennomforing.id,
            tidspunkt = Instant.parse("2026-11-30T12:00:00Z"),
            payload = EnkeltplassHendelseV1.PrisinformasjonTilBehandling.Payload(
                totrinnskontrollId = prisinformasjonId,
                prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
                behandletAv = behandler.navIdent,
                behandletBegrunnelse = "Endret pris",
            ),
        )

    private fun godkjent(
        gjennomforingId: UUID = gjennomforing.id,
        prisinformasjonId: UUID = prisinfoId,
        prisinformasjon: Prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
        begrunnelse: String = "Endret pris",
    ): EnkeltplassHendelseV1 = EnkeltplassHendelseV1.PrisinformasjonGodkjent(
        hendelseId = UUID.randomUUID(),
        gjennomforingId = gjennomforingId,
        tidspunkt = Instant.parse("2026-11-30T12:00:00Z"),
        payload = EnkeltplassHendelseV1.PrisinformasjonBesluttetPayload(
            totrinnskontrollId = prisinformasjonId,
            prisinformasjon = prisinformasjon,
            behandletAv = behandler.navIdent,
            behandletBegrunnelse = begrunnelse,
            besluttetAv = godkjenner.navIdent,
            besluttetBegrunnelse = null,
        ),
    )

    private fun opprettet(
        gjennomforingId: UUID = gjennomforing.id,
        prisinformasjonId: UUID = prisinfoId,
        prisinformasjon: Prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
        begrunnelse: String = "Overført fra Arena",
    ): EnkeltplassHendelseV1 = EnkeltplassHendelseV1.PrisinformasjonOpprettet(
        hendelseId = UUID.randomUUID(),
        gjennomforingId = gjennomforingId,
        tidspunkt = Instant.parse("2026-11-30T12:00:00Z"),
        payload = EnkeltplassHendelseV1.PrisinformasjonOpprettet.Payload(
            totrinnskontrollId = prisinformasjonId,
            prisinformasjon = prisinformasjon,
            opprettetAv = behandler.navIdent,
            opprettetBegrunnelse = begrunnelse,
        ),
    )
}
