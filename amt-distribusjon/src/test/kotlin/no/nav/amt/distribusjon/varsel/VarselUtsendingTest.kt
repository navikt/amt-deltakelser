package no.nav.amt.distribusjon.varsel

import io.kotest.assertions.throwables.shouldThrow
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import no.nav.amt.distribusjon.hendelse.HendelseRepository
import no.nav.amt.distribusjon.utils.data.Varselsdata
import no.nav.amt.distribusjon.varsel.model.Varsel
import no.nav.amt.lib.utils.database.Database
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class VarselUtsendingTest {
    private val varselRepository = mockk<VarselRepository>(relaxUnitFun = true)
    private val hendelseRepository = mockk<HendelseRepository>()
    private val outboxHandler = mockk<VarselOutboxHandler>(relaxUnitFun = true)
    private val varselService = VarselService(varselRepository, hendelseRepository, outboxHandler)

    @BeforeEach
    fun setup() {
        mockkObject(Database)
        every { Database.transaction<Unit>(any()) } answers { firstArg<() -> Unit>().invoke() }
        every { hendelseRepository.getHendelser(any()) } returns emptyList()
    }

    @AfterEach
    fun cleanup() {
        unmockkObject(Database)
    }

    @Test
    fun `sendVentendeVarsler - aktiv oppgave blokkerer ikke utsending til andre deltakere`() {
        // Arrange
        val oppgave = Varselsdata.varsel(
            type = Varsel.Type.OPPGAVE,
            status = Varsel.Status.AKTIV,
        )
        val blokkertBeskjed = Varselsdata.beskjed(deltakerId = oppgave.deltakerId)
        val beskjedFor = Varselsdata.beskjed()
        val beskjedEtter = Varselsdata.beskjed()
        every { varselRepository.getVarslerSomSkalSendes() } returns listOf(beskjedFor, blokkertBeskjed, beskjedEtter)
        every { varselRepository.getAktivt(any()) } returns null
        every { varselRepository.getAktivt(oppgave.deltakerId) } returns oppgave

        // Act
        varselService.sendVentendeVarsler()

        // Assert
        listOf(beskjedFor, beskjedEtter).forEach { beskjed ->
            verify(exactly = 1) {
                varselRepository.upsert(match { it.id == beskjed.id && it.status == Varsel.Status.AKTIV })
                outboxHandler.opprettBeskjed(match { it.id == beskjed.id && it.status == Varsel.Status.AKTIV }, any())
            }
        }
        verify(exactly = 0) {
            varselRepository.upsert(match { it.id == blokkertBeskjed.id || it.id == oppgave.id })
            outboxHandler.inaktiver(any())
            outboxHandler.opprettBeskjed(match { it.id == blokkertBeskjed.id }, any())
        }
        verify(exactly = 3) { Database.transaction<Unit>(any()) }
    }

    @Test
    fun `sendVentendeVarsler - kansellering avbryter utsendingen`() {
        // Arrange
        val beskjed = Varselsdata.beskjed()
        val nesteBeskjed = Varselsdata.beskjed()
        every { varselRepository.getVarslerSomSkalSendes() } returns listOf(beskjed, nesteBeskjed)
        every { varselRepository.getAktivt(beskjed.deltakerId) } throws CancellationException("Jobben er avbrutt")

        // Act
        shouldThrow<CancellationException> { varselService.sendVentendeVarsler() }

        // Assert
        verify(exactly = 1) { Database.transaction<Unit>(any()) }
        verify(exactly = 0) { varselRepository.getAktivt(nesteBeskjed.deltakerId) }
    }
}
