package no.nav.amt.deltaker.enkeltplass

import io.getunleash.Unleash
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
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter.PrisgodkjenningResultat
import no.nav.amt.deltaker.repository.PrisinfoRepository
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo.TotrinnskontrollStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagTiltakstype
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import no.nav.amt.lib.utils.database.Database
import no.nav.amt.lib.utils.unleash.CommonUnleashToggle
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.util.UUID

class EnkeltplassPrisinformasjonServiceTest {
    private val deltakerRepository = mockk<DeltakerRepository>()
    private val godkjenningService = mockk<EnkeltplassGodkjenningService>(relaxed = true)
    private val navAnsattService = mockk<NavAnsattService>()
    private val gjennomforingRepository = mockk<GjennomforingRepository>()
    private val unleashClient = mockk<Unleash>()
    private val behandlerEnhet = lagNavEnhet()
    private val behandler = lagNavAnsatt(navIdent = "Z123456", navEnhetId = behandlerEnhet.id)
    private val service = EnkeltplassPrisinformasjonService(
        deltakerRepository = deltakerRepository,
        godkjenningService = godkjenningService,
        navAnsattService = navAnsattService,
        gjennomforingRepository = gjennomforingRepository,
        unleashToggle = CommonUnleashToggle(unleashClient = unleashClient),
    )
    private val gjennomforingId = UUID.randomUUID()
    private val prisinfoId = UUID.randomUUID()
    private var deltaker = lagDeltaker(
        gjennomforing = lagDeltakerliste(
            id = gjennomforingId,
            gjennomforingstype = GjennomforingType.Enkeltplass,
            tiltakstype = lagTiltakstype(tiltakskode = Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING),
        ),
        kilde = Kilde.ARENA,
    )

    @BeforeEach
    fun settOpp() {
        mockkObject(Database, PrisinfoRepository, PrisinfoRepoAdapter)
        every { Database.transaction<Any?>(block = any()) } answers { firstArg<() -> Any?>().invoke() }
        every { PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) } returns PrisinfoDbo(
            id = prisinfoId,
            gjennomforingId = gjennomforingId,
            prisinfoJsonSubtype = "Anskaffelse",
            anskaffelsePris = 10000,
        )
        every { PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(prisinformasjonId = any(), status = any()) } returns 1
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
        every { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = gjennomforingId) } answers { deltaker }
        every { gjennomforingRepository.get(id = gjennomforingId) } answers { deltaker.gjennomforing }
        every { unleashClient.isEnabled(CommonUnleashToggle.LES_ARENA_DELTAKERE) } returns true
    }

    @AfterEach
    fun ryddOpp() {
        unmockkObject(Database, PrisinfoRepository, PrisinfoRepoAdapter)
    }

    @Nested
    inner class BehandleHendelse {
        @ParameterizedTest
        @CsvSource(
            "false, ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING",
            "true, OPPFOLGING",
        )
        fun `Arena-import hoppes over før deltakeroppslag når innlesing er deaktivert for tiltakstypen`(
            lesArena: Boolean,
            tiltakskode: Tiltakskode,
        ) = runTest {
            // Arrange
            every { unleashClient.isEnabled(CommonUnleashToggle.LES_ARENA_DELTAKERE) } returns lesArena
            deltaker = deltaker.copy(
                gjennomforing = deltaker.gjennomforing.copy(tiltakstype = lagTiltakstype(tiltakskode = tiltakskode)),
            )
            every { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = gjennomforingId) } throws
                IllegalStateException("Deltaker er ikke lest inn")

            // Act
            service.behandleHendelse(hendelse = hendelse(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))

            // Assert
            verify(exactly = 0) { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = any()) }
            verifiserIngenPrislagring()
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = any<String>()) }
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }

        @Test
        fun `Arena-import krever deltaker for retry når innlesing er aktivert`() = runTest {
            // Arrange
            val feil = IllegalStateException("Deltaker er ikke lest inn")
            every { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = gjennomforingId) } throws feil

            // Act
            val kastet = shouldThrow<IllegalStateException> {
                service.behandleHendelse(hendelse = hendelse(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))
            }

            // Assert
            kastet shouldBe feil
            verifiserIngenPrislagring()
        }

        @Test
        fun `Arena-import krever gjennomføring for retry selv om innlesing er deaktivert`() = runTest {
            // Arrange
            every { unleashClient.isEnabled(CommonUnleashToggle.LES_ARENA_DELTAKERE) } returns false
            every { gjennomforingRepository.get(id = gjennomforingId) } returns null

            // Act
            shouldThrow<IllegalStateException> {
                service.behandleHendelse(hendelse = hendelse(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))
            }

            // Assert
            verify(exactly = 0) { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = any()) }
            verifiserIngenPrislagring()
        }

        @ParameterizedTest
        @ValueSource(strings = ["MANUELL", "AnnetSystem"])
        fun `deaktivert Arena-innlesing skjuler ikke manglende deltaker for andre godkjenninger`(aktor: String) = runTest {
            // Arrange
            every { unleashClient.isEnabled(CommonUnleashToggle.LES_ARENA_DELTAKERE) } returns false
            val feil = IllegalStateException("Deltaker mangler")
            every { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = gjennomforingId) } throws feil

            // Act
            val kastet = shouldThrow<IllegalStateException> {
                service.behandleHendelse(
                    hendelse = hendelse(system = aktor.takeUnless { it == "MANUELL" }, begrunnelse = "Overført fra Arena"),
                )
            }

            // Assert
            kastet shouldBe feil
            verify(exactly = 0) { gjennomforingRepository.get(id = any()) }
            verifiserIngenPrislagring()
        }

        @ParameterizedTest
        @CsvSource(
            "PrisinformasjonTilBehandling, TIL_BEHANDLING",
            "PrisinformasjonSattPaVent, SATT_PA_VENT",
            "PrisinformasjonReturnert, RETURNERT",
        )
        fun `oppdaterer bare status uten å lagre pris eller utføre godkjenningssideeffekter`(
            type: String,
            status: TotrinnskontrollStatus,
        ) = runTest {
            // Arrange
            val innkommende = hendelse(type = type)

            // Act
            service.behandleHendelse(hendelse = innkommende)

            // Assert
            verify { PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(prisinformasjonId = prisinfoId, status = status) }
            verifiserIngenPrislagring()
            verify(exactly = 0) { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = any()) }
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }

        @ParameterizedTest
        @ValueSource(strings = ["PrisinformasjonTilBehandling", "PrisinformasjonSattPaVent", "PrisinformasjonReturnert"])
        fun `ukjent ikke-godkjent pris hoppes over uten opprettelse eller deltakeroppslag`(type: String) = runTest {
            // Arrange
            every { PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) } returns null

            // Act
            service.behandleHendelse(hendelse = hendelse(type = type))

            // Assert
            verify(exactly = 0) { PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(prisinformasjonId = any(), status = any()) }
            verifiserIngenPrislagring()
            verify(exactly = 0) { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = any()) }
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }

        @ParameterizedTest
        @ValueSource(strings = ["PrisinformasjonTilBehandling", "PrisinformasjonSattPaVent", "PrisinformasjonReturnert"])
        fun `statushendelse kan ikke oppdatere pris på annen gjennomføring`(type: String) = runTest {
            // Arrange
            val prisinfo = PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)!!
            every { PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) } returns
                prisinfo.copy(gjennomforingId = UUID.randomUUID())

            // Act
            shouldThrow<IllegalArgumentException> { service.behandleHendelse(hendelse = hendelse(type = type)) }

            // Assert
            verify(exactly = 0) { PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(prisinformasjonId = any(), status = any()) }
            verifiserIngenPrislagring()
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }

        @ParameterizedTest
        @EnumSource(value = Kilde::class, names = ["ARENA", "KOMET"])
        fun `manuell godkjenning fra Arena og Komet rutes uten egne sideeffekter`(kilde: Kilde) = runTest {
            // Arrange
            deltaker = deltaker.copy(kilde = kilde)
            every { unleashClient.isEnabled(CommonUnleashToggle.LES_ARENA_DELTAKERE) } returns false
            val innkommende = hendelse() as EnkeltplassHendelsePayload.PrisinformasjonGodkjent

            // Act
            service.behandleHendelse(hendelse = innkommende)

            // Assert
            coVerify(exactly = 1) { godkjenningService.godkjennPrisinformasjon(deltaker = deltaker, payload = innkommende.payload) }
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = any<String>()) }
            verifiserIngenPrislagring()
            verify(exactly = 0) { Database.transaction<Any?>(block = any()) }
            verify(exactly = 0) { gjennomforingRepository.get(id = any()) }
        }

        @ParameterizedTest
        @EnumSource(value = Kilde::class, names = ["ARENA", "KOMET"])
        fun `feil fra manuell godkjenning fra Arena og Komet propagerer for retry`(kilde: Kilde) = runTest {
            // Arrange
            deltaker = deltaker.copy(kilde = kilde)
            val feil = IllegalStateException("Feil i godkjenning")
            coEvery { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) } throws feil

            // Act
            val kastet = shouldThrow<IllegalStateException> { service.behandleHendelse(hendelse = hendelse()) }

            // Assert
            kastet shouldBe feil
            verifiserIngenPrislagring()
        }

        @ParameterizedTest
        @ValueSource(strings = ["MANUELL", "Tiltaksadministrasjon"])
        fun `godkjent duplikat hoppes over selv om ansatte ikke lenger kan hentes`(aktor: String) = runTest {
            // Arrange
            val prisinfo = requireNotNull(PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId))
            every { PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) } returns
                prisinfo.copy(status = TotrinnskontrollStatus.GODKJENT)
            coEvery { navAnsattService.hentNavAnsattOgEnhet(navIdent = any<String>()) } throws
                IllegalStateException("Ansatt mangler enhet")
            coEvery { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) } throws
                IllegalStateException("Duplikat skal ikke sendes til manuell godkjenning")
            val innkommende = hendelse(
                system = aktor.takeUnless { it == "MANUELL" },
                begrunnelse = "Overført fra Arena",
            )

            // Act
            service.behandleHendelse(hendelse = innkommende)

            // Assert
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = any<String>()) }
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
            verifiserIngenPrislagring()
            verify(exactly = 0) { Database.transaction<Any?>(block = any()) }
        }

        @ParameterizedTest
        @ValueSource(strings = ["MANUELL", "Tiltaksadministrasjon"])
        fun `godkjent pris på annen gjennomføring avvises før duplikatsjekken`(aktor: String) = runTest {
            // Arrange
            val prisinfo = requireNotNull(PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId))
            every { PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) } returns prisinfo.copy(
                gjennomforingId = UUID.randomUUID(),
                status = TotrinnskontrollStatus.GODKJENT,
            )
            val innkommende = hendelse(
                system = aktor.takeUnless { it == "MANUELL" },
                begrunnelse = "Overført fra Arena",
            )

            // Act
            shouldThrow<IllegalArgumentException> { service.behandleHendelse(hendelse = innkommende) }

            // Assert
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = any<String>()) }
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
            verifiserIngenPrislagring()
            verify(exactly = 0) { Database.transaction<Any?>(block = any()) }
        }

        @Test
        fun `systemgodkjent Arena-import lagrer migreringsbehandler og enhet uten manuell godkjenning`() = runTest {
            // Arrange
            deltaker = deltaker.copy(startdato = null, sluttdato = null)
            val innkommende = hendelse(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena")

            // Act
            service.behandleHendelse(hendelse = innkommende)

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
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }

        @Test
        fun `ansattoppslag skjer før transaksjonen ved Arena-import`() = runTest {
            // Arrange
            coEvery { navAnsattService.hentNavAnsattOgEnhet(navIdent = behandler.navIdent) } coAnswers {
                verify(exactly = 0) { Database.transaction<Any?>(block = any()) }
                behandler to behandlerEnhet
            }

            // Act
            service.behandleHendelse(hendelse = hendelse(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))

            // Assert
            coVerify(exactly = 1) { navAnsattService.hentNavAnsattOgEnhet(navIdent = behandler.navIdent) }
            verify(exactly = 1) { Database.transaction<Any?>(block = any()) }
        }

        @Test
        fun `feil i ansattoppslag ved Arena-import propagerer uten prislagring`() = runTest {
            // Arrange
            val feil = IllegalStateException("Feil i ansattoppslag")
            coEvery { navAnsattService.hentNavAnsattOgEnhet(navIdent = behandler.navIdent) } throws feil

            // Act
            val kastet = shouldThrow<IllegalStateException> {
                service.behandleHendelse(hendelse = hendelse(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))
            }

            // Assert
            kastet shouldBe feil
            verifiserIngenPrislagring()
            verify(exactly = 0) { Database.transaction<Any?>(block = any()) }
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }

        @Test
        fun `avviser system som behandler selv med migreringsbegrunnelse`() = runTest {
            // Arrange
            val innkommende = hendelse(
                system = "Tiltaksadministrasjon",
                begrunnelse = "Overført fra Arena",
                behandletAv = HendelseAgent.System(system = "Tiltaksadministrasjon"),
            )

            // Act
            shouldThrow<IllegalArgumentException> { service.behandleHendelse(hendelse = innkommende) }

            // Assert
            verifiserIngenPrislagring()
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }

        @ParameterizedTest
        @CsvSource(
            "Tiltaksadministrasjon, Overført fra Arena, KOMET",
            "Arena, Overført fra Arena, ARENA",
            "AnnetSystem, Overført fra Arena, ARENA",
            "Tiltaksadministrasjon, Vanlig endring, ARENA",
        )
        fun `avviser systemgodkjenning uten bekreftet Arena-migrering`(
            system: String,
            begrunnelse: String,
            kilde: Kilde,
        ) = runTest {
            // Arrange
            deltaker = deltaker.copy(kilde = kilde)

            // Act
            shouldThrow<IllegalArgumentException> {
                service.behandleHendelse(hendelse = hendelse(system = system, begrunnelse = begrunnelse))
            }

            // Assert
            verifiserIngenPrislagring()
            coVerify(exactly = 0) { navAnsattService.hentNavAnsattOgEnhet(navIdent = any<String>()) }
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
            verify(exactly = 0) { Database.transaction<Any?>(block = any()) }
        }

        @Test
        fun `bekreftet systemimport godtar tomt tilskudd etter søknad`() = runTest {
            // Arrange
            val innkommende = hendelse(
                system = "Tiltaksadministrasjon",
                begrunnelse = "Overført fra Arena",
                pris = Prisinformasjon.Tilskudd(tilskudd = emptyMap(), tilleggsopplysninger = "Etter søknad"),
            )

            // Act
            service.behandleHendelse(hendelse = innkommende)

            // Assert
            verify {
                PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(
                    deltaker = deltaker,
                    prisinformasjonId = prisinfoId,
                    prisinformasjon = PrisinformasjonDto.Tilskudd(
                        tilskudd = emptyList(),
                        tilleggsopplysninger = "Etter søknad",
                        begrunnelse = "Overført fra Arena",
                    ),
                    begrunnelse = "Overført fra Arena",
                    godkjentAv = behandler.id,
                    godkjentAvEnhet = behandlerEnhet.id,
                )
            }
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }

        @ParameterizedTest
        @EnumSource(PrisgodkjenningResultat::class)
        fun `systemimport gir ingen manuell godkjenning uansett prisresultat`(resultat: PrisgodkjenningResultat) = runTest {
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
            } returns resultat

            // Act
            service.behandleHendelse(hendelse = hendelse(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))

            // Assert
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
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }

        @Test
        fun `ukjent innsending med tomt tilskudd hoppes over uten å opprette pris`() = runTest {
            // Arrange
            every { PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) } returns null
            val innkommende = hendelse(
                type = "PrisinformasjonTilBehandling",
                pris = Prisinformasjon.Tilskudd(tilskudd = emptyMap(), tilleggsopplysninger = "Etter søknad"),
            )

            // Act
            service.behandleHendelse(hendelse = innkommende)

            // Assert
            verifiserIngenPrislagring()
            verify(exactly = 0) { PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(prisinformasjonId = any(), status = any()) }
            verify(exactly = 0) { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = any()) }
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }
    }

    private fun verifiserIngenPrislagring() {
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

    private fun hendelse(
        type: String = "PrisinformasjonGodkjent",
        pris: Prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
        system: String? = null,
        begrunnelse: String = "Endret pris",
        behandletAv: HendelseAgent = HendelseAgent.NavAnsatt(navIdent = "Z123456"),
    ): EnkeltplassHendelsePayload {
        val hendelseId = UUID.randomUUID()
        val tidspunkt = Instant.parse("2026-11-30T12:00:00Z")
        val payload = EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload(
            totrinnskontrollId = prisinfoId,
            prisinformasjon = pris,
            behandletAv = behandletAv,
            behandletBegrunnelse = begrunnelse,
            besluttetAv = system?.let { HendelseAgent.System(system = it) } ?: HendelseAgent.NavAnsatt(navIdent = "Z654321"),
            besluttetBegrunnelse = null,
        )
        return when (type) {
            "PrisinformasjonTilBehandling" -> EnkeltplassHendelsePayload.PrisinformasjonTilBehandling(
                hendelseId = hendelseId,
                gjennomforingId = gjennomforingId,
                tidspunkt = tidspunkt,
                payload = EnkeltplassHendelsePayload.PrisinformasjonTilBehandlingPayload(
                    totrinnskontrollId = prisinfoId,
                    prisinformasjon = pris,
                    behandletAv = behandletAv,
                    behandletBegrunnelse = begrunnelse,
                ),
            )

            "PrisinformasjonSattPaVent" -> EnkeltplassHendelsePayload.PrisinformasjonSattPaVent(
                hendelseId = hendelseId,
                gjennomforingId = gjennomforingId,
                tidspunkt = tidspunkt,
                payload = payload,
            )

            "PrisinformasjonReturnert" -> EnkeltplassHendelsePayload.PrisinformasjonReturnert(
                hendelseId = hendelseId,
                gjennomforingId = gjennomforingId,
                tidspunkt = tidspunkt,
                payload = payload,
            )

            "PrisinformasjonGodkjent" -> EnkeltplassHendelsePayload.PrisinformasjonGodkjent(
                hendelseId = hendelseId,
                gjennomforingId = gjennomforingId,
                tidspunkt = tidspunkt,
                payload = payload,
            )

            else -> error("Ukjent testhendelse $type")
        }
    }
}
