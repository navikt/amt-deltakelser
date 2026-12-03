package no.nav.amt.deltaker.api

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.api.response.TiltakskoordinatorDeltakerMapper
import no.nav.amt.deltaker.repository.TiltakskoordinatorDeltakerRow
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.lib.models.arrangor.melding.Vurderingstype
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.person.address.Adressebeskyttelse
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class TiltakskoordinatorDeltakerMapperTest {
    private val rad = TiltakskoordinatorDeltakerRow(
        id = UUID.randomUUID(),
        personident = "12345678910",
        startdato = LocalDate.of(2026, 1, 1),
        sluttdato = LocalDate.of(2026, 6, 1),
        erManueltDeltMedArrangor = true,
        status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
        fornavn = "Fornavn",
        mellomnavn = "Mellomnavn",
        etternavn = "Etternavn",
        erSkjermet = true,
        harAdresse = false,
        adressebeskyttelse = Adressebeskyttelse.FORTROLIG,
        navEnhetNavn = "Nav-enhet",
        soktInnDato = LocalDate.of(2025, 12, 1),
        harAktivtForslag = true,
        sisteVurderingstype = Vurderingstype.OPPFYLLER_KRAVENE,
        erDigitalCached = true,
        vedtakFattet = null,
        innsoektDatoArena = null,
    )

    @Test
    fun `mapper deltakerfelter og brukerfelter korrekt`() {
        // Act
        val respons = TiltakskoordinatorDeltakerMapper.build(rad, mapOf(rad.id to false), null)

        // Assert
        assertSoftly(respons) {
            id shouldBe rad.id
            status shouldBe rad.status
            startdato shouldBe rad.startdato
            sluttdato shouldBe rad.sluttdato
            soktInnDato shouldBe rad.soktInnDato
            erManueltDeltMedArrangor shouldBe true
            harAktivtForslag shouldBe true
            sisteVurderingstype shouldBe rad.sisteVurderingstype
            kanEndres shouldBe true
            navBruker.personident shouldBe rad.personident
            navBruker.fornavn shouldBe rad.fornavn
            navBruker.mellomnavn shouldBe rad.mellomnavn
            navBruker.etternavn shouldBe rad.etternavn
            navBruker.erSkjermet shouldBe true
            navBruker.adressebeskyttelse shouldBe rad.adressebeskyttelse
            navBruker.navEnhet shouldBe rad.navEnhetNavn
            navBruker.ikkeDigitalOgManglerAdresse shouldBe false
        }
    }

    @Test
    fun `bevarer nullverdier og falske flagg`() {
        // Arrange
        val deltaker = rad.copy(
            startdato = null,
            sluttdato = null,
            soktInnDato = null,
            sisteVurderingstype = null,
            mellomnavn = null,
            navEnhetNavn = null,
            adressebeskyttelse = null,
            erManueltDeltMedArrangor = false,
            harAktivtForslag = false,
            erSkjermet = false,
        )

        // Act
        val respons = TiltakskoordinatorDeltakerMapper.build(deltaker, mapOf(rad.id to false), null)

        // Assert
        assertSoftly(respons) {
            startdato shouldBe null
            sluttdato shouldBe null
            soktInnDato shouldBe null
            sisteVurderingstype shouldBe null
            erManueltDeltMedArrangor shouldBe false
            harAktivtForslag shouldBe false
            navBruker.mellomnavn shouldBe null
            navBruker.navEnhet shouldBe null
            navBruker.adressebeskyttelse shouldBe null
            navBruker.erSkjermet shouldBe false
        }
    }

    @Test
    fun `digitalstatus fra cache har prioritet over fallback`() {
        listOf(true, false).forEach { erDigital ->
            // Arrange
            val deltaker = rad.copy(erDigitalCached = erDigital)
            val fallback = mapOf(rad.personident to !erDigital)

            // Act
            val respons = TiltakskoordinatorDeltakerMapper.build(deltaker, mapOf(rad.id to false), fallback)

            // Assert
            respons.navBruker.ikkeDigitalOgManglerAdresse shouldBe !erDigital
        }
    }

    @Test
    fun `digitalstatus fra fallback brukes når cache mangler`() {
        listOf(true, false).forEach { erDigital ->
            // Arrange
            val deltaker = rad.copy(erDigitalCached = null)
            val fallback = mapOf(rad.personident to erDigital)

            // Act
            val respons = TiltakskoordinatorDeltakerMapper.build(deltaker, mapOf(rad.id to false), fallback)

            // Assert
            respons.navBruker.ikkeDigitalOgManglerAdresse shouldBe !erDigital
        }
    }

    @Test
    fun `regnes som digital når både cache og fallback for deltakeren mangler`() {
        val manglendeFallback = listOf(null, emptyMap(), mapOf("annen-personident" to false))
        manglendeFallback.forEach { fallback ->
            // Arrange
            val deltaker = rad.copy(erDigitalCached = null)

            // Act
            val respons = TiltakskoordinatorDeltakerMapper.build(deltaker, mapOf(rad.id to false), fallback)

            // Assert
            respons.navBruker.ikkeDigitalOgManglerAdresse shouldBe false
        }
    }

    @Test
    fun `adresse hindrer manglende adresse-flagg uansett digitalstatus`() {
        listOf(true, false, null).forEach { erDigital ->
            // Arrange
            val deltaker = rad.copy(harAdresse = true, erDigitalCached = erDigital)

            // Act
            val respons = TiltakskoordinatorDeltakerMapper.build(
                deltaker,
                mapOf(rad.id to false),
                mapOf(rad.personident to false),
            )

            // Assert
            respons.navBruker.ikkeDigitalOgManglerAdresse shouldBe false
        }
    }

    @Test
    fun `kun ulåste deltakere kan endres`() {
        listOf(true, false).forEach { erLaast ->
            // Act
            val respons = TiltakskoordinatorDeltakerMapper.build(rad, mapOf(rad.id to erLaast), null)

            // Assert
            respons.kanEndres shouldBe !erLaast
        }
    }

    @Test
    fun `manglende låsestatus kaster feil med deltaker-id`() {
        listOf(emptyMap(), mapOf(UUID.randomUUID() to false)).forEach { laasestatuser ->
            // Act
            val feil = shouldThrow<NoSuchElementException> {
                TiltakskoordinatorDeltakerMapper.build(rad, laasestatuser, null)
            }

            // Assert
            feil.message shouldBe "Fant ikke deltaker-id ${rad.id} i map"
        }
    }
}
