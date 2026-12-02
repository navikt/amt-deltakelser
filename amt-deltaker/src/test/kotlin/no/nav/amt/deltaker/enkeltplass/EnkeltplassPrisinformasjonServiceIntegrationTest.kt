package no.nav.amt.deltaker.enkeltplass

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotliquery.queryOf
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.HendelseAgent
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.Prisinformasjon
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.repository.DeltakerStatusRepository
import no.nav.amt.deltaker.repository.PrisinfoBelopRepository
import no.nav.amt.deltaker.repository.PrisinfoGjennomforingLinkRepository
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter.PrisgodkjenningResultat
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
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Tilskudd.TilskuddInfo
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Tilskudd.Tilskuddstype
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import no.nav.amt.lib.utils.database.Database
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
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
            navAnsattService = navAnsattService,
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
            val etterGodkjenning = deltakerRepository.get(id = deltaker.id).shouldNotBeNull()
            val prisEtterGodkjenning = PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)

            service.behandleHendelse(hendelse = hendelse)

            // Assert
            etterGodkjenning shouldBe forGodkjenning
            etterGodkjenning.status.type shouldBe DeltakerStatus.Type.SOKT_INN
            vedtakRepository.getForDeltaker(deltakerId = deltaker.id) shouldBe null
            deltakerRepository.get(id = deltaker.id) shouldBe etterGodkjenning
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe prisEtterGodkjenning
            PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId = gjennomforing.id) shouldBe pris
            val godkjenning = PrisinfoRepository.hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id).single()
            godkjenning.godkjentAvNavAnsattId shouldBe godkjenner.id
            godkjenning.godkjentAvNavEnhetId shouldBe godkjennerEnhet.id
            verify(exactly = 0) {
                vedtakService.godkjentOkonomiFattVedtak(
                    deltaker = any(),
                    sistEndretAv = behandler,
                    sistEndretAvEnhet = behandlerEnhet,
                )
            }
            verify(exactly = 0) {
                distribuerEndringService.produceHendelseForUtkast(
                    deltaker = any(),
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    block = any(),
                )
            }
            verify(exactly = 1) {
                distribuerEndringService.produceHendelse(
                    deltaker = forGodkjenning,
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    endring = any(),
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

        @Test
        fun `manuell Komet-godkjenning fatter eksisterende vedtak og oppdaterer status`() = runTest {
            // Arrange
            val kometDeltaker = deltaker.copy(kilde = Kilde.KOMET)
            deltakerRepository.upsert(deltaker = kometDeltaker)
            val lokalId = PrisinfoRepoAdapter.lagrePrisinfoEndring(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = pris,
                begrunnelse = "Endret pris",
            )
            val utkast = vedtakService.opprettEllerOppdaterVedtak(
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
            vedtak.id shouldBe utkast.id
            vedtak.fattet.shouldNotBeNull()
            vedtak.sistEndretAv shouldBe behandler.id
            deltakerRepository.get(id = deltaker.id)?.status?.type shouldBe DeltakerStatus.Type.DELTAR
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = lokalId)?.status shouldBe TotrinnskontrollStatus.GODKJENT
        }

        @Test
        fun `manuell Komet-godkjenning uten lokalt vedtak feiler og ruller tilbake prisen`() = runTest {
            // Arrange
            deltakerRepository.upsert(deltaker = deltaker.copy(kilde = Kilde.KOMET))
            val lokalId = PrisinfoRepoAdapter.lagrePrisinfoEndring(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = pris,
                begrunnelse = "Endret pris",
            )
            val prisForGodkjenning = PrisinfoRepository.hentPrisinfo(prisinformasjonId = lokalId)

            // Act
            shouldThrow<IllegalStateException> {
                service.behandleHendelse(hendelse = godkjent(prisinformasjonId = lokalId))
            }

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = lokalId) shouldBe prisForGodkjenning
            vedtakRepository.getForDeltaker(deltakerId = deltaker.id) shouldBe null
            deltakerRepository.get(id = deltaker.id)?.status?.type shouldBe DeltakerStatus.Type.SOKT_INN
        }

        @Test
        fun `førstegangsgodkjenning etter ikke aktuell ignoreres uten å endre pris eller vedtak`() = runTest {
            // Arrange
            val kometDeltaker = deltaker.copy(kilde = Kilde.KOMET)
            deltakerRepository.upsert(deltaker = kometDeltaker)
            val lokalId = Database.transaction {
                PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(
                    gjennomforingId = gjennomforing.id,
                    prisinformasjon = pris.copy(begrunnelse = null),
                )
            }
            val utkast = vedtakService.opprettEllerOppdaterVedtak(
                fattetAvNav = true,
                endretAv = behandler,
                endretAvEnhet = behandlerEnhet,
                deltaker = kometDeltaker.toDeltakerVedVedtak(),
                fattetDato = null,
            )
            deltakerRepository.upsert(deltaker = kometDeltaker.copy(startdato = null, sluttdato = null))
            deltakerService.lagreDeltakerStatus(
                deltakerId = deltaker.id,
                nyDeltakerStatus = lagDeltakerStatus(statusType = DeltakerStatus.Type.IKKE_AKTUELL),
                erDeltakerSluttdatoEndret = true,
            )
            val forGodkjenning = deltakerRepository.get(id = deltaker.id).shouldNotBeNull()
            val opprinneligPris = PrisinfoRepository.hentPrisinfo(prisinformasjonId = lokalId)
            val hendelse = godkjent(begrunnelse = null, prisinformasjonId = lokalId)

            // Act
            service.behandleHendelse(hendelse = hendelse)
            service.behandleHendelse(hendelse = hendelse)

            // Assert
            forGodkjenning.status.type shouldBe DeltakerStatus.Type.IKKE_AKTUELL
            forGodkjenning.vedtaksinformasjon.shouldNotBeNull().fattet shouldBe null
            deltakerRepository.get(id = deltaker.id) shouldBe forGodkjenning
            vedtakRepository.getForDeltaker(deltakerId = deltaker.id) shouldBe utkast
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = lokalId) shouldBe opprinneligPris
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe lokalId
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE) shouldBe null
            PrisinfoRepository.hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id) shouldBe emptyList()
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = any<String>()) }
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `allerede innsendt prisendring godkjennes etter at Komet-deltaker blir ikke aktuell`() = runTest {
            // Arrange
            val kometDeltaker = deltaker.copy(kilde = Kilde.KOMET)
            deltakerRepository.upsert(deltaker = kometDeltaker)
            val fattetVedtak = vedtakService.opprettEllerOppdaterVedtak(
                fattetAvNav = true,
                endretAv = behandler,
                endretAvEnhet = behandlerEnhet,
                deltaker = kometDeltaker.toDeltakerVedVedtak(),
                fattetDato = LocalDateTime.now(),
            )
            val lokalId = Database.transaction {
                PrisinfoRepoAdapter.lagrePrisinfoEndring(
                    gjennomforingId = gjennomforing.id,
                    prisinformasjon = pris,
                    begrunnelse = "Endret pris",
                )
            }
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = lokalId)?.status shouldBe TotrinnskontrollStatus.SENDT
            deltakerRepository.upsert(deltaker = kometDeltaker.copy(startdato = null, sluttdato = null))
            deltakerService.lagreDeltakerStatus(
                deltakerId = deltaker.id,
                nyDeltakerStatus = lagDeltakerStatus(statusType = DeltakerStatus.Type.IKKE_AKTUELL),
                erDeltakerSluttdatoEndret = true,
            )
            val forGodkjenning = deltakerRepository.get(id = deltaker.id).shouldNotBeNull()
            val hendelse = godkjent(prisinformasjonId = lokalId)

            // Act
            service.behandleHendelse(hendelse = hendelse)
            service.behandleHendelse(hendelse = hendelse)

            // Assert
            forGodkjenning.status.type shouldBe DeltakerStatus.Type.IKKE_AKTUELL
            forGodkjenning.vedtaksinformasjon
                .shouldNotBeNull()
                .fattet
                .shouldNotBeNull()
            deltakerRepository.get(id = deltaker.id) shouldBe forGodkjenning
            vedtakRepository.getForDeltaker(deltakerId = deltaker.id) shouldBe fattetVedtak
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = lokalId)?.status shouldBe TotrinnskontrollStatus.GODKJENT
            PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId = gjennomforing.id) shouldBe pris
            verify(exactly = 1) {
                distribuerEndringService.produceHendelse(
                    deltaker = forGodkjenning,
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    endring = HendelseType.EnkeltplassGodkjennPrisendring(prisinfo = pris, begrunnelse = "Endret pris"),
                )
            }
            verify(exactly = 0) {
                vedtakService.godkjentOkonomiFattVedtak(deltaker = any(), sistEndretAv = any(), sistEndretAvEnhet = any())
                distribuerEndringService.produceHendelseForUtkast(deltaker = any(), navAnsatt = any(), enhet = any(), block = any())
                deltakerProducerService.produce(
                    deltaker = any(),
                    forcedUpdate = any(),
                    publiserTilDeltakerV1 = any(),
                    publiserTilDeltakerEksternV1 = any(),
                    publiserTilDeltakerV2 = any(),
                )
            }
        }

        @ParameterizedTest
        @ValueSource(strings = ["Anskaffelse", "Tilskudd", "IngenKostnader"])
        fun `godkjenning kopierer beløp komponenter tekst og begrunnelse fra hendelsen`(pristype: String) = runTest {
            // Arrange
            val opprinnelig = PrisinformasjonDto.Tilskudd(
                tilskudd = listOf(
                    TilskuddInfo(type = Tilskuddstype.SKOLEPENGER, pris = 1000),
                    TilskuddInfo(type = Tilskuddstype.EKSAMENSGEBYR, pris = 200),
                ),
                tilleggsopplysninger = "Lokal tekst",
            )
            val lokalId = PrisinfoRepoAdapter.lagrePrisinfoEndring(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = opprinnelig,
                begrunnelse = "Lokal begrunnelse",
            )
            val (innkommende, forventet) = when (pristype) {
                "Anskaffelse" -> Prisinformasjon.Anskaffelse(pris = 12000) to pris
                "Tilskudd" -> Prisinformasjon.Tilskudd(
                    tilskudd = mapOf(Tilskuddstype.SKOLEPENGER to 500),
                    tilleggsopplysninger = "Godkjent tekst",
                ) to PrisinformasjonDto.Tilskudd(
                    tilskudd = listOf(TilskuddInfo(type = Tilskuddstype.SKOLEPENGER, pris = 500)),
                    tilleggsopplysninger = "Godkjent tekst",
                    begrunnelse = "Endret pris",
                )
                "IngenKostnader" -> Prisinformasjon.IngenKostnader(tilleggsopplysninger = "Gratis") to
                    PrisinformasjonDto.IngenKostnader(tilleggsopplysninger = "Gratis", begrunnelse = "Endret pris")
                else -> error("Ukjent pristype $pristype")
            }
            // Act
            service.behandleHendelse(hendelse = godkjent(prisinformasjon = innkommende, prisinformasjonId = lokalId))

            // Assert
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = lokalId) shouldBe forventet
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = lokalId)?.status shouldBe TotrinnskontrollStatus.GODKJENT
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE)?.id shouldBe lokalId
            val komponenter = PrisinfoBelopRepository.hentPrisinfoBelop(prisinformasjonId = lokalId)
            if (pristype == "Tilskudd") {
                komponenter.single().type shouldBe Tilskuddstype.SKOLEPENGER
                komponenter.single().pris shouldBe 500
            } else {
                komponenter shouldBe emptyList()
            }
        }

        @Test
        fun `prisendring på aktiv deltaker gir historikk én gang uten nytt vedtak eller deltakerendring`() = runTest {
            // Arrange
            val aktivDeltaker = deltaker.copy(status = lagDeltakerStatus(statusType = DeltakerStatus.Type.DELTAR))
            TestRepository.insert(deltaker = aktivDeltaker)
            DeltakerStatusRepository.deaktiverTidligereStatuser(
                deltakerId = deltaker.id,
                excludeStatusId = aktivDeltaker.status.id,
                erDeltakerSluttdatoEndret = false,
            )
            val forGodkjenning = deltakerRepository.get(id = deltaker.id).shouldNotBeNull()

            // Act
            service.behandleHendelse(hendelse = godkjent())
            service.behandleHendelse(hendelse = godkjent())

            // Assert
            forGodkjenning.status.type shouldBe DeltakerStatus.Type.DELTAR
            PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId = gjennomforing.id) shouldBe pris
            deltakerRepository.get(id = deltaker.id) shouldBe forGodkjenning
            verify(exactly = 1) {
                distribuerEndringService.produceHendelse(
                    deltaker = any(),
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    endring = any(),
                )
            }
            verify(exactly = 0) {
                vedtakService.godkjentOkonomiFattVedtak(deltaker = any(), sistEndretAv = any(), sistEndretAvEnhet = any())
            }
            verify(exactly = 0) {
                distribuerEndringService.produceHendelseForUtkast(deltaker = any(), navAnsatt = any(), enhet = any(), block = any())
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

        @Test
        fun `systemgodkjent Arena-import lagrer migreringsbehandler uten manuelle sideeffekter`() = runTest {
            // Arrange
            val forImport = deltakerRepository.get(id = deltaker.id)
            val hendelse = godkjent(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena")

            // Act
            service.behandleHendelse(hendelse = hendelse)
            service.behandleHendelse(hendelse = hendelse)

            // Assert
            deltakerRepository.get(id = deltaker.id) shouldBe forImport
            PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId = gjennomforing.id) shouldBe
                PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Overført fra Arena")
            val godkjenning = PrisinfoRepository.hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id).single()
            godkjenning.godkjentAvNavAnsattId shouldBe behandler.id
            godkjenning.godkjentAvNavEnhetId shouldBe behandlerEnhet.id
            val historikk = PrisinfoRepoAdapter.hentGodkjentPrisinfoForHistorikkEldsteForst(deltakerId = deltaker.id).single()
            historikk.prisinformasjon shouldBe PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Overført fra Arena")
            historikk.sistEndretAvNavAnsattId shouldBe behandler.id
            historikk.sistEndretAvNavEnhetId shouldBe behandlerEnhet.id
            coVerify(exactly = 1) { navAnsattService.hentNavAnsattOgEnhet(navIdent = behandler.navIdent) }
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = godkjenner.navIdent) }
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `historisk godkjenning erstatter ikke nyere lokal endring eller gjeldende pris`() = runTest {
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
                // Denne prisen er kjent lokalt, men ikke lenger aktiv.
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
            val forGodkjenning = deltakerRepository.get(id = deltaker.id)

            // Act
            service.behandleHendelse(hendelse = godkjent())

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)?.status shouldBe TotrinnskontrollStatus.GODKJENT
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe nyEndringId
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE)?.id shouldBe
                gjeldendeId
            deltakerRepository.get(id = deltaker.id) shouldBe forGodkjenning
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `historisk systemimport erstatter ikke nyere lokal endring`() = runTest {
            // Arrange
            Database.transaction { lagre() }
            val nyereId = PrisinfoRepoAdapter.lagrePrisinfoEndring(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 300),
                begrunnelse = "Nyere",
            )

            // Act
            service.behandleHendelse(hendelse = godkjent(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))

            // Assert
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe nyereId
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE) shouldBe null
            PrisinfoRepository
                .hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id)
                .single()
                .godkjentAvNavAnsattId shouldBe behandler.id
            val historikk = PrisinfoRepoAdapter.hentGodkjentPrisinfoForHistorikkEldsteForst(deltakerId = deltaker.id).single()
            historikk.prisinformasjon shouldBe PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Overført fra Arena")
            historikk.sistEndretAvNavAnsattId shouldBe behandler.id
            historikk.sistEndretAvNavEnhetId shouldBe behandlerEnhet.id
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `manuell prisendring etter Arena-import vises i historikken sammen med importen`() = runTest {
            // Arrange
            deltakerRepository.upsert(
                deltaker = deltaker.copy(status = lagDeltakerStatus(statusType = DeltakerStatus.Type.DELTAR)),
            )
            service.behandleHendelse(hendelse = godkjent(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))
            val lokalId = PrisinfoRepoAdapter.lagrePrisinfoEndring(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 18000),
                begrunnelse = "Endret pris",
            )

            // Act
            service.behandleHendelse(
                hendelse = godkjent(prisinformasjonId = lokalId, prisinformasjon = Prisinformasjon.Anskaffelse(pris = 18000)),
            )
            val historikk = PrisinfoRepoAdapter.hentGodkjentPrisinfoForHistorikkEldsteForst(deltakerId = deltaker.id)

            // Assert
            historikk.map { it.prisinformasjon } shouldBe listOf(
                PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Overført fra Arena"),
                PrisinformasjonDto.Anskaffelse(pris = 18000, begrunnelse = "Endret pris"),
            )
            historikk.map { it.sistEndretAvNavAnsattId } shouldBe listOf(behandler.id, godkjenner.id)
            historikk.map { it.sistEndretAvNavEnhetId } shouldBe listOf(behandlerEnhet.id, godkjennerEnhet.id)
            PrisinfoRepository.hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id).size shouldBe 2
        }

        @Test
        fun `replay av kjent historisk status gjenoppretter ikke aktiv kobling`() = runTest {
            // Arrange
            Database.transaction { lagre() }
            val nyereId = PrisinfoRepoAdapter.lagrePrisinfoEndring(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 300),
                begrunnelse = "Nyere",
            )

            // Act
            service.behandleHendelse(hendelse = ikkeGodkjent(status = TotrinnskontrollStatus.RETURNERT))
            service.behandleHendelse(hendelse = tilBehandling())

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)?.status shouldBe TotrinnskontrollStatus.TIL_BEHANDLING
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe nyereId
        }

        @ParameterizedTest
        @EnumSource(TotrinnskontrollStatus::class, names = ["TIL_BEHANDLING", "SATT_PA_VENT", "RETURNERT"])
        fun `godkjent pris og attribusjon endres ikke ved duplikat eller eldre statushendelser`(status: TotrinnskontrollStatus) = runTest {
            // Arrange
            service.behandleHendelse(hendelse = godkjent(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))
            val opprinnelig = PrisinfoRepository.hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id).single()

            // Act
            service.behandleHendelse(
                hendelse = ikkeGodkjent(
                    status = status,
                    prisinformasjon = Prisinformasjon.IngenKostnader(tilleggsopplysninger = "Ingen kostnader"),
                ),
            )
            service.behandleHendelse(hendelse = godkjent())

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)?.status shouldBe TotrinnskontrollStatus.GODKJENT
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = prisinfoId) shouldBe
                PrisinformasjonDto.Anskaffelse(pris = 12000, begrunnelse = "Overført fra Arena")
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE)?.id shouldBe prisinfoId
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe null
            PrisinfoRepository.hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id).single() shouldBe opprinnelig
            verifiserIngenManuelleSideeffekter()
        }

        @ParameterizedTest
        @EnumSource(TotrinnskontrollStatus::class, names = ["TIL_BEHANDLING", "SATT_PA_VENT", "RETURNERT"])
        fun `statushendelser bevarer lokal pris komponenter tekst begrunnelse og koblinger`(status: TotrinnskontrollStatus) = runTest {
            // Arrange
            val lokalPris = PrisinformasjonDto.Tilskudd(
                tilskudd = listOf(
                    TilskuddInfo(type = Tilskuddstype.SKOLEPENGER, pris = 1000),
                    TilskuddInfo(type = Tilskuddstype.EKSAMENSGEBYR, pris = 200),
                ),
                tilleggsopplysninger = "Lokal tekst",
                begrunnelse = "Lokal begrunnelse",
            )
            val lokalId = PrisinfoRepoAdapter.lagrePrisinfoEndring(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = lokalPris,
                begrunnelse = "Lokal begrunnelse",
            )
            val opprinnelig = PrisinfoRepository.hentPrisinfo(prisinformasjonId = lokalId).shouldNotBeNull()
            val komponenter = PrisinfoBelopRepository.hentPrisinfoBelop(prisinformasjonId = lokalId)
            val deltakerFor = deltakerRepository.get(id = deltaker.id)

            // Act
            service.behandleHendelse(
                hendelse = ikkeGodkjent(
                    status = status,
                    prisinformasjonId = lokalId,
                    prisinformasjon = Prisinformasjon.IngenKostnader(tilleggsopplysninger = "Ny tekst"),
                ),
            )
            service.behandleHendelse(
                hendelse = ikkeGodkjent(
                    status = status,
                    prisinformasjonId = lokalId,
                    prisinformasjon = Prisinformasjon.Tilskudd(
                        tilskudd = mapOf(Tilskuddstype.SKOLEPENGER to 5000),
                        tilleggsopplysninger = "Endret tekst",
                    ),
                ),
            )

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = lokalId) shouldBe opprinnelig.copy(status = status)
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = lokalId) shouldBe lokalPris
            PrisinfoBelopRepository.hentPrisinfoBelop(prisinformasjonId = lokalId).toSet() shouldBe komponenter.toSet()
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe lokalId
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE) shouldBe null
            deltakerRepository.get(id = deltaker.id) shouldBe deltakerFor
            verifiserIngenManuelleSideeffekter()
        }

        @ParameterizedTest
        @EnumSource(TotrinnskontrollStatus::class, names = ["TIL_BEHANDLING", "SATT_PA_VENT", "RETURNERT"])
        fun `ukjente ikke-godkjente Arena-priser oppretter verken pris eller koblinger`(status: TotrinnskontrollStatus) = runTest {
            // Arrange
            val hendelse = ikkeGodkjent(status = status)

            // Act
            service.behandleHendelse(hendelse = hendelse)
            service.behandleHendelse(hendelse = hendelse)

            // Assert
            PrisinfoRepository.harPrisinfo(gjennomforingId = gjennomforing.id) shouldBe false
            PrisinfoRepository.hentPrisinfoMap(gjennomforingId = gjennomforing.id) shouldBe emptyMap()
            verifiserIngenManuelleSideeffekter()
        }

        @ParameterizedTest
        @EnumSource(TotrinnskontrollStatus::class, names = ["TIL_BEHANDLING", "SATT_PA_VENT", "RETURNERT"])
        fun `statushendelser avvises ved feil gjennomføring uten å endre pris eller koblinger`(status: TotrinnskontrollStatus) = runTest {
            // Arrange
            val annen = lagDeltakerliste(gjennomforingstype = GjennomforingType.Enkeltplass)
            TestRepository.insert(gjennomforing = annen)
            val annenPris = PrisinformasjonDto.Anskaffelse(pris = 5000, begrunnelse = "Lokal begrunnelse")
            val annenPrisId = PrisinfoRepoAdapter.lagrePrisinfoEndring(
                gjennomforingId = annen.id,
                prisinformasjon = annenPris,
                begrunnelse = "Lokal begrunnelse",
            )
            val opprinnelig = PrisinfoRepository.hentPrisinfo(prisinformasjonId = annenPrisId)

            // Act
            shouldThrow<IllegalArgumentException> {
                service.behandleHendelse(hendelse = ikkeGodkjent(status = status, prisinformasjonId = annenPrisId))
            }

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = annenPrisId) shouldBe opprinnelig
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = annenPrisId) shouldBe annenPris
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = annen.id) shouldBe annenPrisId
            PrisinfoRepository.harPrisinfo(gjennomforingId = gjennomforing.id) shouldBe false
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `pris og godkjenning rulles tilbake ved feil i historikk og retry fullfører`() = runTest {
            // Arrange
            every {
                distribuerEndringService.produceHendelse(deltaker = any(), navAnsatt = any(), enhet = any(), endring = any())
            } throws IllegalStateException("Feil i historikk")
            val opprinneligDeltaker = deltakerRepository.get(id = deltaker.id)

            // Act
            shouldThrow<IllegalStateException> { service.behandleHendelse(hendelse = godkjent()) }

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe null
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe null
            PrisinfoRepository.hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id) shouldBe emptyList()
            deltakerRepository.get(id = deltaker.id) shouldBe opprinneligDeltaker

            // Arrange
            every {
                distribuerEndringService.produceHendelse(deltaker = any(), navAnsatt = any(), enhet = any(), endring = any())
            } returns Unit

            // Act
            service.behandleHendelse(hendelse = godkjent())

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)?.status shouldBe TotrinnskontrollStatus.GODKJENT
            deltakerRepository.get(id = deltaker.id) shouldBe opprinneligDeltaker
        }

        @Test
        fun `kan gjenoppta behandling etter vent uten å rangere statuser`() = runTest {
            // Arrange
            Database.transaction { lagre() }

            // Act
            service.behandleHendelse(hendelse = ikkeGodkjent(status = TotrinnskontrollStatus.SATT_PA_VENT))

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)?.status shouldBe TotrinnskontrollStatus.SATT_PA_VENT

            // Act
            service.behandleHendelse(hendelse = tilBehandling())

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)?.status shouldBe TotrinnskontrollStatus.TIL_BEHANDLING
        }

        @Test
        fun `Arena-import med tilskudd etter søknad uten beløp lagres med migreringsbehandler uten manuelle sideeffekter`() = runTest {
            // Arrange
            val opprinneligDeltaker = deltakerRepository.get(id = deltaker.id)
            val hendelse = godkjent(
                system = "Tiltaksadministrasjon",
                begrunnelse = "Overført fra Arena",
                prisinformasjon = Prisinformasjon.Tilskudd(tilskudd = emptyMap(), tilleggsopplysninger = "Etter søknad"),
            )

            // Act
            service.behandleHendelse(hendelse = hendelse)
            service.behandleHendelse(hendelse = hendelse)

            // Assert
            PrisinfoRepoAdapter.hentPrisinfo(gjennomforingId = gjennomforing.id) shouldBe PrisinformasjonDto.Tilskudd(
                tilskudd = emptyList(),
                tilleggsopplysninger = "Etter søknad",
                begrunnelse = "Overført fra Arena",
            )
            PrisinfoBelopRepository.hentPrisinfoBelop(prisinformasjonId = prisinfoId) shouldBe emptyList()
            val godkjenning = PrisinfoRepository.hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id).single()
            godkjenning.godkjentAvNavAnsattId shouldBe behandler.id
            godkjenning.godkjentAvNavEnhetId shouldBe behandlerEnhet.id
            deltakerRepository.get(id = deltaker.id) shouldBe opprinneligDeltaker
            val historikk = PrisinfoRepoAdapter.hentGodkjentPrisinfoForHistorikkEldsteForst(deltakerId = deltaker.id).single()
            historikk.prisinformasjon shouldBe PrisinformasjonDto.Tilskudd(
                tilskudd = emptyList(),
                tilleggsopplysninger = "Etter søknad",
                begrunnelse = "Overført fra Arena",
            )
            historikk.sistEndretAvNavAnsattId shouldBe behandler.id
            historikk.sistEndretAvNavEnhetId shouldBe behandlerEnhet.id
            coVerify(exactly = 1) { navAnsattService.hentNavAnsattOgEnhet(navIdent = behandler.navIdent) }
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = godkjenner.navIdent) }
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `tomt tilskudd tillates ikke i vanlig manuell godkjenning`() = runTest {
            // Arrange
            val hendelse = godkjent(
                prisinformasjon = Prisinformasjon.Tilskudd(tilskudd = emptyMap(), tilleggsopplysninger = "Etter søknad"),
            )

            // Act
            shouldThrow<IllegalArgumentException> {
                service.behandleHendelse(hendelse = hendelse)
            }

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe null
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `Arena-import med ugyldig oppgitt tilskuddsbeløp avvises uten lagring`() = runTest {
            // Arrange
            val hendelse = godkjent(
                system = "Tiltaksadministrasjon",
                begrunnelse = "Overført fra Arena",
                prisinformasjon = Prisinformasjon.Tilskudd(
                    tilskudd = mapOf(Tilskuddstype.SKOLEPENGER to -1),
                    tilleggsopplysninger = "Etter søknad",
                ),
            )

            // Act
            shouldThrow<IllegalArgumentException> {
                service.behandleHendelse(hendelse = hendelse)
            }

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe null
            verifiserIngenManuelleSideeffekter()
        }

        @ParameterizedTest
        @EnumSource(PrisinfoDbo.Rolle::class)
        fun `ukjent historisk ID kan ikke erstatte eksisterende pending eller gjeldende pris`(rolle: PrisinfoDbo.Rolle) = runTest {
            // Arrange
            val lokalId = PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 20000),
            )
            if (rolle == PrisinfoDbo.Rolle.GJELDENDE) {
                Database.transaction {
                    PrisinfoRepoAdapter.godkjennOkonomi(
                        gjennomforingId = gjennomforing.id,
                        prisinformasjonId = lokalId,
                        godkjentAv = godkjenner.id,
                        godkjentAvEnhet = godkjennerEnhet.id,
                    )
                }
            }
            val koblingerFor = PrisinfoRepository.hentPrisinfoMap(gjennomforingId = gjennomforing.id)
            val deltakerFor = deltakerRepository.get(id = deltaker.id)

            // Act
            shouldThrow<IllegalArgumentException> { service.behandleHendelse(hendelse = godkjent()) }

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe null
            PrisinfoRepository.hentPrisinfoMap(gjennomforingId = gjennomforing.id) shouldBe koblingerFor
            deltakerRepository.get(id = deltaker.id) shouldBe deltakerFor
            verifiserIngenManuelleSideeffekter()

            // Den nyere lokale ID-en beholder koblingen sin og kan fortsatt godkjennes.
            // Act
            service.behandleHendelse(hendelse = godkjent(prisinformasjonId = lokalId))

            // Assert
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE)?.id shouldBe lokalId
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe null
        }

        @ParameterizedTest
        @EnumSource(TotrinnskontrollStatus::class, names = ["TIL_BEHANDLING", "SATT_PA_VENT", "RETURNERT"])
        fun `ukjent statushendelse og systemgodkjenning bevarer begge priskoblinger`(status: TotrinnskontrollStatus) = runTest {
            // Arrange
            val gjeldendeId = PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 10000),
            )
            Database.transaction {
                PrisinfoRepoAdapter.godkjennOkonomi(
                    gjennomforingId = gjennomforing.id,
                    prisinformasjonId = gjeldendeId,
                    godkjentAv = godkjenner.id,
                    godkjentAvEnhet = godkjennerEnhet.id,
                )
            }
            val pendingId = PrisinfoRepoAdapter.lagrePrisinfoEndring(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 20000),
                begrunnelse = "Nyere",
            )
            val koblingerFor = PrisinfoRepository.hentPrisinfoMap(gjennomforingId = gjennomforing.id)

            // Act
            service.behandleHendelse(hendelse = ikkeGodkjent(status = status))
            shouldThrow<IllegalArgumentException> {
                service.behandleHendelse(hendelse = godkjent(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))
            }

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe null
            PrisinfoRepository.hentPrisinfoMap(gjennomforingId = gjennomforing.id) shouldBe koblingerFor
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE)?.id shouldBe
                gjeldendeId
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe pendingId
            coVerify(exactly = 1) { navAnsattService.hentNavAnsattOgEnhet(navIdent = behandler.navIdent) }
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = godkjenner.navIdent) }
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `første Arena-pris lagres først ved godkjenning og forblir uendret ved replay`() = runTest {
            // Arrange
            val innsending = tilBehandling()
            val forGodkjenning = deltakerRepository.get(id = deltaker.id).shouldNotBeNull()

            // Act
            service.behandleHendelse(hendelse = innsending)
            service.behandleHendelse(hendelse = innsending)

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe null
            PrisinfoRepository.harPrisinfo(gjennomforingId = gjennomforing.id) shouldBe false
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe null
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE) shouldBe null
            verifiserIngenManuelleSideeffekter()

            // Act
            service.behandleHendelse(hendelse = tilBehandling(pris = 13000))

            // Assert
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = prisinfoId) shouldBe null

            // Arrange
            val godkjenning = godkjent(prisinformasjon = Prisinformasjon.Anskaffelse(pris = 13000))

            // Act
            service.behandleHendelse(hendelse = godkjenning)
            service.behandleHendelse(hendelse = godkjenning)
            service.behandleHendelse(hendelse = innsending)

            // Assert
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE)?.id shouldBe prisinfoId
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe null
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = prisinfoId) shouldBe
                PrisinformasjonDto.Anskaffelse(pris = 13000, begrunnelse = "Endret pris")
            PrisinfoRepository
                .hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id)
                .single()
                .godkjentAvNavAnsattId shouldBe godkjenner.id
            deltakerRepository.get(id = deltaker.id) shouldBe forGodkjenning
            vedtakRepository.getForDeltaker(deltakerId = deltaker.id) shouldBe null
            verify(exactly = 0) {
                vedtakService.godkjentOkonomiFattVedtak(
                    deltaker = any(),
                    sistEndretAv = behandler,
                    sistEndretAvEnhet = behandlerEnhet,
                )
            }
            verify(exactly = 0) {
                distribuerEndringService.produceHendelseForUtkast(
                    deltaker = any(),
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    block = any(),
                )
            }
            verify(exactly = 1) {
                distribuerEndringService.produceHendelse(
                    deltaker = forGodkjenning,
                    navAnsatt = behandler,
                    enhet = behandlerEnhet,
                    endring = any(),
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

            // Act
            shouldThrow<IllegalArgumentException> {
                service.behandleHendelse(hendelse = godkjent(prisinformasjonId = UUID.randomUUID()))
            }

            // Assert
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE)?.id shouldBe prisinfoId
        }

        @Test
        fun `ukjent pris avvises når Arena allerede har historisk pris uten aktiv kobling`() = runTest {
            // Arrange
            PrisinfoRepository.upsertPrisinfo(
                prisinfoDbo = pris.toPrisinfoDbo(
                    prisinfoId = UUID.randomUUID(),
                    gjennomforingId = gjennomforing.id,
                    status = TotrinnskontrollStatus.RETURNERT,
                ),
            )

            // Act
            service.behandleHendelse(hendelse = tilBehandling())
            shouldThrow<IllegalArgumentException> { service.behandleHendelse(hendelse = godkjent()) }

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe null
            PrisinfoRepository.hentPrisinfoMap(gjennomforingId = gjennomforing.id) shouldBe emptyMap()
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `Komet-deltaker uten priser kan ikke opprette ukjent ekstern ID`() = runTest {
            // Arrange
            deltakerRepository.upsert(deltaker = deltaker.copy(kilde = Kilde.KOMET))

            // Act
            service.behandleHendelse(hendelse = tilBehandling())
            shouldThrow<IllegalArgumentException> { service.behandleHendelse(hendelse = godkjent()) }

            // Assert
            PrisinfoRepository.harPrisinfo(gjennomforingId = gjennomforing.id) shouldBe false
            PrisinfoRepository.hentPrisinfoMap(gjennomforingId = gjennomforing.id) shouldBe emptyMap()
            verifiserIngenManuelleSideeffekter()
        }

        @Test
        fun `kjent lokal pris for Komet kan fortsatt oppdateres og godkjennes`() = runTest {
            // Arrange
            val kometDeltaker = deltaker.copy(kilde = Kilde.KOMET)
            deltakerRepository.upsert(deltaker = kometDeltaker)
            vedtakService.opprettEllerOppdaterVedtak(
                fattetAvNav = true,
                endretAv = behandler,
                endretAvEnhet = behandlerEnhet,
                deltaker = kometDeltaker.toDeltakerVedVedtak(),
                fattetDato = null,
            )
            val lokalId = PrisinfoRepoAdapter.lagrePrisinfoForKladdOgUtkast(
                gjennomforingId = gjennomforing.id,
                prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 10000),
            )

            // Act
            service.behandleHendelse(hendelse = tilBehandling(prisinformasjonId = lokalId))

            // Assert
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = lokalId) shouldBe PrisinformasjonDto.Anskaffelse(pris = 10000)

            // Act
            service.behandleHendelse(hendelse = godkjent(prisinformasjonId = lokalId))

            // Assert
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE)?.id shouldBe lokalId
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = lokalId) shouldBe pris
            vedtakRepository
                .getForDeltaker(deltakerId = deltaker.id)
                .shouldNotBeNull()
                .fattet
                .shouldNotBeNull()
            verify(exactly = 1) {
                vedtakService.godkjentOkonomiFattVedtak(
                    deltaker = any(),
                    sistEndretAv = behandler,
                    sistEndretAvEnhet = behandlerEnhet,
                )
            }
        }
    }

    @Nested
    inner class LagreOgGodkjennPrisinformasjon {
        @Test
        fun `første Arena-pris lagres og returneres som gjeldende godkjenning`() {
            // Arrange
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe null

            // Act
            val resultat = Database.transaction {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = deltaker,
                    prisinformasjonId = prisinfoId,
                    prisinformasjon = pris,
                    begrunnelse = pris.begrunnelse,
                    godkjentAv = godkjenner.id,
                    godkjentAvEnhet = godkjennerEnhet.id,
                )
            }

            // Assert
            resultat shouldBe PrisgodkjenningResultat.GJELDENDE_PRIS_GODKJENT
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = prisinfoId) shouldBe pris
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)?.status shouldBe TotrinnskontrollStatus.GODKJENT
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE)?.id shouldBe prisinfoId
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe null
            val godkjenning = PrisinfoRepository.hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id).single()
            godkjenning.godkjentAvNavAnsattId shouldBe godkjenner.id
            godkjenning.godkjentAvNavEnhetId shouldBe godkjennerEnhet.id
        }

        @Test
        fun `historisk pris godkjennes uten å erstatte nyere endring`() {
            // Arrange
            val nyEndringId = Database.transaction {
                lagre()
                PrisinfoRepoAdapter.lagrePrisinfoEndring(
                    gjennomforingId = gjennomforing.id,
                    prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 20000),
                    begrunnelse = "Nyere pris",
                )
            }
            val godkjentPris = pris.copy(pris = 13000)

            // Act
            val resultat = Database.transaction {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = deltaker,
                    prisinformasjonId = prisinfoId,
                    prisinformasjon = godkjentPris,
                    begrunnelse = godkjentPris.begrunnelse,
                    godkjentAv = godkjenner.id,
                    godkjentAvEnhet = godkjennerEnhet.id,
                )
            }

            // Assert
            resultat shouldBe PrisgodkjenningResultat.HISTORISK_PRIS_GODKJENT
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = prisinfoId) shouldBe godkjentPris
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)?.status shouldBe TotrinnskontrollStatus.GODKJENT
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe nyEndringId
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE) shouldBe null
            val godkjenning = PrisinfoRepository.hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id).single()
            godkjenning.godkjentAvNavAnsattId shouldBe godkjenner.id
            godkjenning.godkjentAvNavEnhetId shouldBe godkjennerEnhet.id
        }

        @Test
        fun `allerede godkjent pris returneres uten å endre pris eller godkjenner`() {
            // Arrange
            Database.transaction {
                lagre()
                PrisinfoRepoAdapter.godkjennOkonomi(
                    gjennomforingId = gjennomforing.id,
                    prisinformasjonId = prisinfoId,
                    godkjentAv = godkjenner.id,
                    godkjentAvEnhet = godkjennerEnhet.id,
                )
            }
            val opprinneligPris = PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)
            val opprinneligGodkjenning = PrisinfoRepository.hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id)

            // Act
            val resultat = Database.transaction {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = deltaker,
                    prisinformasjonId = prisinfoId,
                    prisinformasjon = pris.copy(pris = 13000),
                    begrunnelse = "Skal ikke overskrive",
                    godkjentAv = behandler.id,
                    godkjentAvEnhet = behandlerEnhet.id,
                )
            }

            // Assert
            resultat shouldBe PrisgodkjenningResultat.ALLEREDE_GODKJENT
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe opprinneligPris
            PrisinfoRepository.hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId = deltaker.id) shouldBe opprinneligGodkjenning
            PrisinfoRepository.hentPrisinfo(gjennomforingId = gjennomforing.id, rolle = PrisinfoDbo.Rolle.GJELDENDE)?.id shouldBe prisinfoId
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = gjennomforing.id) shouldBe null
        }
    }

    @Nested
    inner class LagrePrisinfoForGodkjenning {
        @Test
        fun `tilskuddskomponenter erstattes og slettes ved bytte av pristype`() {
            // Arrange
            val opprinnelig = PrisinformasjonDto.Tilskudd(
                tilskudd = listOf(
                    TilskuddInfo(type = Tilskuddstype.SKOLEPENGER, pris = 1000),
                    TilskuddInfo(type = Tilskuddstype.EKSAMENSGEBYR, pris = 200),
                ),
                tilleggsopplysninger = "Opprinnelig",
            )
            val oppdatert = PrisinformasjonDto.Tilskudd(
                tilskudd = listOf(TilskuddInfo(type = Tilskuddstype.SKOLEPENGER, pris = 500)),
                tilleggsopplysninger = null,
            )
            Database.transaction { lagre(prisinformasjon = opprinnelig) }

            // Act
            Database.transaction { lagre(prisinformasjon = oppdatert) }

            // Assert
            PrisinfoBelopRepository.hentPrisinfoBelop(prisinformasjonId = prisinfoId).size shouldBe 1
            PrisinfoBelopRepository.hentPrisinfoBelop(prisinformasjonId = prisinfoId).single().pris shouldBe 500
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = prisinfoId) shouldBe oppdatert

            // Arrange
            val ingenKostnader = PrisinformasjonDto.IngenKostnader(tilleggsopplysninger = "Gratis")

            // Act
            Database.transaction { lagre(prisinformasjon = ingenKostnader) }

            // Assert
            PrisinfoBelopRepository.hentPrisinfoBelop(prisinformasjonId = prisinfoId) shouldBe emptyList()
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = prisinfoId) shouldBe ingenKostnader

            // Act
            Database.transaction { lagre(prisinformasjon = PrisinformasjonDto.Anskaffelse(pris = 2000)) }

            // Assert
            PrisinfoRepoAdapter.hentPrisinfoById(prisinformasjonId = prisinfoId) shouldBe PrisinformasjonDto.Anskaffelse(pris = 2000)
        }

        @Test
        fun `avviser prisinfo som tilhører en annen gjennomføring uten å endre komponenter`() {
            // Arrange
            val annen = lagDeltakerliste(gjennomforingstype = GjennomforingType.Enkeltplass)
            TestRepository.insert(gjennomforing = annen)
            Database.transaction { lagre() }

            // Act
            shouldThrow<IllegalArgumentException> {
                Database.transaction {
                    PrisinfoRepoAdapter.lagrePrisinfoForGodkjenning(
                        deltaker = deltaker.copy(gjennomforing = annen),
                        prisinformasjonId = prisinfoId,
                        prisinformasjon = PrisinformasjonDto.IngenKostnader(tilleggsopplysninger = "Gratis"),
                        begrunnelse = null,
                    )
                }
            }
            val opprinnelig = PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId).shouldNotBeNull()
            shouldThrow<IllegalStateException> {
                PrisinfoRepository.upsertPrisinfo(prisinfoDbo = opprinnelig.copy(gjennomforingId = annen.id))
            }

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) shouldBe opprinnelig
            PrisinfoGjennomforingLinkRepository.hentPrisinformasjonIdForEndring(gjennomforingId = annen.id) shouldBe null
        }
    }

    @ParameterizedTest
    @EnumSource(UgyldigGodkjenner::class)
    fun `databasen krever både Nav-ansatt og enhet`(kombinasjon: UgyldigGodkjenner) {
        // Arrange
        Database.transaction { lagre() }

        // Act
        val resultat = runCatching {
            Database.query { session ->
                session.update(
                    queryOf(
                        """
                        INSERT INTO prisinformasjon_godkjenning
                            (prisinformasjon_id, godkjent_av, godkjent_av_enhet)
                        VALUES (?, ?, ?)
                        """.trimIndent(),
                        prisinfoId,
                        if (kombinasjon == UgyldigGodkjenner.UTEN_ENHET) godkjenner.id else null,
                        if (kombinasjon == UgyldigGodkjenner.UTEN_ANSATT) godkjennerEnhet.id else null,
                    ),
                )
            }
        }

        // Assert
        resultat.exceptionOrNull().shouldBeInstanceOf<org.postgresql.util.PSQLException>()
    }

    private fun lagre(prisinformasjon: PrisinformasjonDto = pris): Boolean = PrisinfoRepoAdapter.lagrePrisinfoForGodkjenning(
        deltaker = deltaker,
        prisinformasjonId = prisinfoId,
        prisinformasjon = prisinformasjon,
        begrunnelse = prisinformasjon.begrunnelse,
    )

    private fun tilBehandling(
        prisinformasjonId: UUID = prisinfoId,
        pris: Int = 12000,
    ): EnkeltplassHendelsePayload = ikkeGodkjent(
        status = TotrinnskontrollStatus.TIL_BEHANDLING,
        prisinformasjonId = prisinformasjonId,
        prisinformasjon = Prisinformasjon.Anskaffelse(pris = pris),
    )

    private fun ikkeGodkjent(
        status: TotrinnskontrollStatus,
        prisinformasjonId: UUID = prisinfoId,
        prisinformasjon: Prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
    ): EnkeltplassHendelsePayload {
        val hendelseId = UUID.randomUUID()
        val tidspunkt = Instant.parse("2026-11-30T12:00:00Z")
        val payload = EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload(
            totrinnskontrollId = prisinformasjonId,
            prisinformasjon = prisinformasjon,
            behandletAv = HendelseAgent.NavAnsatt(navIdent = behandler.navIdent),
            behandletBegrunnelse = "Endret pris",
            besluttetAv = HendelseAgent.NavAnsatt(navIdent = godkjenner.navIdent),
            besluttetBegrunnelse = null,
        )
        return when (status) {
            TotrinnskontrollStatus.TIL_BEHANDLING -> EnkeltplassHendelsePayload.PrisinformasjonTilBehandling(
                hendelseId = hendelseId,
                gjennomforingId = gjennomforing.id,
                tidspunkt = tidspunkt,
                payload = EnkeltplassHendelsePayload.PrisinformasjonTilBehandlingPayload(
                    totrinnskontrollId = prisinformasjonId,
                    prisinformasjon = prisinformasjon,
                    behandletAv = payload.behandletAv,
                    behandletBegrunnelse = payload.behandletBegrunnelse,
                ),
            )

            TotrinnskontrollStatus.SATT_PA_VENT ->
                EnkeltplassHendelsePayload.PrisinformasjonSattPaVent(
                    hendelseId = hendelseId,
                    gjennomforingId = gjennomforing.id,
                    tidspunkt = tidspunkt,
                    payload = payload,
                )

            TotrinnskontrollStatus.RETURNERT ->
                EnkeltplassHendelsePayload.PrisinformasjonReturnert(
                    hendelseId = hendelseId,
                    gjennomforingId = gjennomforing.id,
                    tidspunkt = tidspunkt,
                    payload = payload,
                )

            else -> error("Testhjelperen støtter ikke $status")
        }
    }

    private fun godkjent(
        system: String? = null,
        begrunnelse: String? = "Endret pris",
        prisinformasjon: Prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
        prisinformasjonId: UUID = prisinfoId,
    ): EnkeltplassHendelsePayload.PrisinformasjonGodkjent = EnkeltplassHendelsePayload.PrisinformasjonGodkjent(
        hendelseId = UUID.randomUUID(),
        gjennomforingId = gjennomforing.id,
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

    private fun verifiserIngenManuelleSideeffekter() {
        verify(exactly = 0) {
            vedtakService.godkjentOkonomiFattVedtak(deltaker = any(), sistEndretAv = any(), sistEndretAvEnhet = any())
        }
        verify(exactly = 0) {
            distribuerEndringService.produceHendelseForUtkast(deltaker = any(), navAnsatt = any(), enhet = any(), block = any())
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
            deltakerProducerService.produce(
                deltaker = any(),
                forcedUpdate = any(),
                publiserTilDeltakerV1 = any(),
                publiserTilDeltakerEksternV1 = any(),
                publiserTilDeltakerV2 = any(),
            )
        }
    }

    enum class UgyldigGodkjenner {
        INGEN,
        UTEN_ANSATT,
        UTEN_ENHET,
    }
}
