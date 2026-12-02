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
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.repository.PrisinfoRepoAdapter
import no.nav.amt.deltaker.repository.PrisinfoRepository
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo.TotrinnskontrollStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagTiltakstype
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.utils.database.Database
import no.nav.amt.lib.utils.unleash.CommonUnleashToggle
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.time.Instant
import java.util.UUID

class EnkeltplassPrisinformasjonServiceTest {
    private val deltakerRepository = mockk<DeltakerRepository>()
    private val godkjenningService = mockk<EnkeltplassGodkjenningService>(relaxed = true)
    private val gjennomforingRepository = mockk<GjennomforingRepository>()
    private val unleashClient = mockk<Unleash>()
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
    private val service = EnkeltplassPrisinformasjonService(
        deltakerRepository = deltakerRepository,
        godkjenningService = godkjenningService,
        gjennomforingRepository = gjennomforingRepository,
        unleashToggle = CommonUnleashToggle(unleashClient = unleashClient),
    )

    @BeforeEach
    fun settOpp() {
        mockkObject(Database, PrisinfoRepository, PrisinfoRepoAdapter)
        every { Database.transaction<Any?>(block = any()) } answers { firstArg<() -> Any?>().invoke() }
        every {
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId)
        } returns PrisinfoDbo(
            id = prisinfoId,
            gjennomforingId = gjennomforingId,
            status = TotrinnskontrollStatus.TIL_BEHANDLING,
            prisinfoJsonSubtype = "Anskaffelse",
            anskaffelsePris = 12000,
        )
        every { PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(prisinformasjonId = any(), status = any()) } returns 1
        every { unleashClient.isEnabled(CommonUnleashToggle.LES_ARENA_DELTAKERE) } returns true
        every { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = gjennomforingId) } returns deltaker
        every { gjennomforingRepository.get(id = gjennomforingId) } returns deltaker.gjennomforing
    }

    @AfterEach
    fun ryddOpp() {
        unmockkObject(Database, PrisinfoRepository, PrisinfoRepoAdapter)
    }

    @Nested
    inner class BehandleHendelse {
        @ParameterizedTest
        @CsvSource(
            "PrisinformasjonTilBehandling, TIL_BEHANDLING",
            "PrisinformasjonSattPaVent, SATT_PA_VENT",
            "PrisinformasjonReturnert, RETURNERT",
        )
        fun `statushendelse oppdaterer kun eksisterende ubehandlet pris`(
            type: String,
            status: TotrinnskontrollStatus,
        ) = runTest {
            // Act
            service.behandleHendelse(hendelse(type = type))

            // Assert
            verify { PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(prisinformasjonId = prisinfoId, status = status) }
            verify(exactly = 0) { PrisinfoRepoAdapter.lagreOgGodkjennPrisinformasjon(any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }

        @Test
        fun `statushendelse for ukjent pris ignoreres`() = runTest {
            // Arrange
            every { PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfoId) } returns null

            // Act
            service.behandleHendelse(hendelse(type = "PrisinformasjonTilBehandling"))

            // Assert
            verify(exactly = 0) { PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(prisinformasjonId = any(), status = any()) }
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }

        @ParameterizedTest
        @EnumSource(value = Kilde::class, names = ["ARENA", "KOMET"])
        fun `godkjenning delegeres uendret for Arena og Komet`(kilde: Kilde) = runTest {
            // Arrange
            deltaker = deltaker.copy(kilde = kilde)
            every { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = gjennomforingId) } returns deltaker
            every { unleashClient.isEnabled(CommonUnleashToggle.LES_ARENA_DELTAKERE) } returns false
            val innkommende = hendelse() as EnkeltplassHendelsePayload.PrisinformasjonGodkjent

            // Act
            service.behandleHendelse(innkommende)

            // Assert
            coVerify(exactly = 1) {
                godkjenningService.godkjennPrisinformasjon(deltaker = deltaker, payload = innkommende.payload)
            }
            verify(exactly = 0) { gjennomforingRepository.get(id = any()) }
        }

        @Test
        fun `Arena-systemgodkjenning delegeres til godkjenningstjenesten`() = runTest {
            // Arrange
            val innkommende = hendelse(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena")

            // Act
            service.behandleHendelse(innkommende)

            // Assert
            coVerify(exactly = 1) {
                godkjenningService.godkjennPrisinformasjon(
                    deltaker = deltaker,
                    payload = (innkommende as EnkeltplassHendelsePayload.PrisinformasjonGodkjent).payload,
                )
            }
            verify(exactly = 1) { gjennomforingRepository.get(id = gjennomforingId) }
        }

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
            every { gjennomforingRepository.get(id = gjennomforingId) } returns deltaker.gjennomforing

            // Act
            service.behandleHendelse(hendelse(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))

            // Assert
            verify(exactly = 0) { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = any()) }
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }

        @Test
        fun `Arena-systemgodkjenning propagerer feil for retry`() = runTest {
            // Arrange
            val feil = IllegalStateException("Feil i godkjenning")
            coEvery { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) } throws feil

            // Act
            val kastet = shouldThrow<IllegalStateException> {
                service.behandleHendelse(hendelse(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))
            }

            // Assert
            kastet shouldBe feil
        }

        @Test
        fun `manglende Arena-deltaker propagerer feil for retry`() = runTest {
            // Arrange
            val feil = IllegalStateException("Deltaker er ikke lest inn")
            every { deltakerRepository.getEnkeltplassdeltakerOrThrow(gjennomforingId = gjennomforingId) } throws feil

            // Act
            val kastet = shouldThrow<IllegalStateException> {
                service.behandleHendelse(hendelse(system = "Tiltaksadministrasjon", begrunnelse = "Overført fra Arena"))
            }

            // Assert
            kastet shouldBe feil
            coVerify(exactly = 0) { godkjenningService.godkjennPrisinformasjon(deltaker = any(), payload = any()) }
        }
    }

    private fun hendelse(
        type: String = "PrisinformasjonGodkjent",
        system: String? = null,
        begrunnelse: String = "Endret pris",
    ): EnkeltplassHendelsePayload {
        val timestamp = Instant.parse("2026-11-30T12:00:00Z")
        val payload = EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload(
            totrinnskontrollId = prisinfoId,
            prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
            behandletAv = HendelseAgent.NavAnsatt(navIdent = "Z123456"),
            behandletBegrunnelse = begrunnelse,
            besluttetAv = system?.let { HendelseAgent.System(system = it) } ?: HendelseAgent.NavAnsatt(navIdent = "Z654321"),
            besluttetBegrunnelse = null,
        )
        return when (type) {
            "PrisinformasjonTilBehandling" -> EnkeltplassHendelsePayload.PrisinformasjonTilBehandling(
                hendelseId = UUID.randomUUID(),
                gjennomforingId = gjennomforingId,
                tidspunkt = timestamp,
                payload = EnkeltplassHendelsePayload.PrisinformasjonTilBehandlingPayload(
                    totrinnskontrollId = prisinfoId,
                    prisinformasjon = Prisinformasjon.Anskaffelse(pris = 12000),
                    behandletAv = HendelseAgent.NavAnsatt(navIdent = "Z123456"),
                    behandletBegrunnelse = begrunnelse,
                ),
            )

            "PrisinformasjonSattPaVent" -> EnkeltplassHendelsePayload.PrisinformasjonSattPaVent(
                hendelseId = UUID.randomUUID(),
                gjennomforingId = gjennomforingId,
                tidspunkt = timestamp,
                payload = payload,
            )

            "PrisinformasjonReturnert" -> EnkeltplassHendelsePayload.PrisinformasjonReturnert(
                hendelseId = UUID.randomUUID(),
                gjennomforingId = gjennomforingId,
                tidspunkt = timestamp,
                payload = payload,
            )

            "PrisinformasjonGodkjent" -> EnkeltplassHendelsePayload.PrisinformasjonGodkjent(
                hendelseId = UUID.randomUUID(),
                gjennomforingId = gjennomforingId,
                tidspunkt = timestamp,
                payload = payload,
            )

            else -> error("Ukjent testhendelse $type")
        }
    }
}
