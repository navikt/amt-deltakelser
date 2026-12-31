package no.nav.amt.deltaker.bff.navtiltakskoordinator.auth

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.bff.gjennomforing.DeltakerlisteRepository
import no.nav.amt.deltaker.bff.model.Deltakerliste
import no.nav.amt.deltaker.bff.navansatt.NavAnsattRepository
import no.nav.amt.deltaker.bff.utils.TestData
import no.nav.amt.deltaker.bff.utils.TestData.lagDeltakerliste
import no.nav.amt.deltaker.bff.utils.TestData.lagTiltakskoordinatorTilgang
import no.nav.amt.deltaker.bff.utils.TestRepository
import no.nav.amt.lib.models.deltakerliste.GjennomforingStatusType
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakstype
import no.nav.amt.lib.models.person.NavAnsatt
import no.nav.amt.lib.testing.DatabaseTestExtension
import no.nav.amt.lib.testing.shouldBeCloseTo
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.sql.SQLException
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class TiltakskoordinatorTilgangRepositoryTest {
    private val tiltakskoordinatorTilgangRepository = TiltakskoordinatorTilgangRepository()

    private companion object {
        @RegisterExtension
        val dbExtension = DatabaseTestExtension()
    }

    @Nested
    inner class UpsertTests {
        @Test
        fun `upsert - ny tilgang - inserter og returnerer tilgang`() {
            with(TiltakskoordinatorTilgangContext()) {
                val lagretTilgang = tiltakskoordinatorTilgangRepository.upsert(tilgang).getOrThrow()
                sammenlignTilganger(lagretTilgang, tilgang)
            }
        }

        @Test
        fun `upsert - endret tilgang - oppdaterer og returnerer tilgang`() {
            with(TiltakskoordinatorTilgangContext()) {
                medAktivTilgang()
                val avsluttetTilgang = tilgang.copy(gyldigTil = LocalDateTime.now())
                val lagretTilgang = tiltakskoordinatorTilgangRepository.upsert(avsluttetTilgang).getOrThrow()
                sammenlignTilganger(avsluttetTilgang, lagretTilgang)
            }
        }

        @Test
        fun `upsert - flere åpne tilganger for samme ansatt og deltakerliste - avvises`() {
            with(TiltakskoordinatorTilgangContext()) {
                // Arrange
                val lagretTilgang = tiltakskoordinatorTilgangRepository.upsert(tilgang).getOrThrow()
                val duplikat = tilgang.copy(id = UUID.randomUUID())

                // Act / Assert
                shouldThrow<SQLException> {
                    tiltakskoordinatorTilgangRepository
                        .upsert(duplikat)
                        .getOrThrow()
                }
                lagretTilgang.id shouldBe tilgang.id
            }
        }
    }

    @Nested
    inner class HentAktivTilgangTests {
        @Test
        fun `hentAktivTilgang - aktiv tilgang finnes ikke - returnerer null`() {
            with(TiltakskoordinatorTilgangContext()) {
                val resultat = tiltakskoordinatorTilgangRepository.hentAktivTilgang(navAnsatt.id, deltakerliste.id)
                resultat shouldBe null
            }
        }

        @Test
        fun `hentAktivTilgang - inaktiv tilgang finnes - returnerer null`() {
            with(TiltakskoordinatorTilgangContext()) {
                medInaktivTilgang()
                val resultat = tiltakskoordinatorTilgangRepository.hentAktivTilgang(navAnsatt.id, deltakerliste.id)
                resultat shouldBe null
            }
        }

        @Test
        fun `hentAktivTilgang - aktiv tilgang finnes - returnerer tilgang`() {
            with(TiltakskoordinatorTilgangContext()) {
                medAktivTilgang()
                val resultat = tiltakskoordinatorTilgangRepository.hentAktivTilgang(navAnsatt.id, deltakerliste.id)
                sammenlignTilganger(resultat.shouldNotBeNull(), tilgang)
            }
        }
    }

    @Nested
    inner class HentKoordinatorer {
        @Test
        fun `deltakerliste har ingen koordinatorer - returnerer tom liste`() {
            with(TiltakskoordinatorTilgangContext()) {
                medAktivTilgang()
                val koordinatorer = tiltakskoordinatorTilgangRepository.hentKoordinatorer(UUID.randomUUID(), UUID.randomUUID())
                koordinatorer.shouldBeEmpty()
            }
        }

        @Test
        fun `deltakerliste har aktiv koordinator - skal returnere aktiv koordinator`() {
            with(TiltakskoordinatorTilgangContext()) {
                medAktivTilgang()
                val koordinatorer = tiltakskoordinatorTilgangRepository.hentKoordinatorer(deltakerliste.id, UUID.randomUUID())
                koordinatorer shouldHaveSize 1

                assertSoftly(koordinatorer.first()) {
                    navn shouldBe "Veileder Veiledersen"
                    erAktiv shouldBe true
                }
            }
        }

        @Test
        fun `deltakerliste har aktiv og inaktiv koordinator - returnerer begge koordinatorer`() {
            with(TiltakskoordinatorTilgangContext()) {
                medAktivTilgang()
                medInaktivTilgang()

                val koordinatorer = tiltakskoordinatorTilgangRepository.hentKoordinatorer(deltakerliste.id, UUID.randomUUID())

                koordinatorer shouldHaveSize 2

                koordinatorer.count { it.erAktiv } shouldBe 1
                koordinatorer.count { !it.erAktiv } shouldBe 1
            }
        }

        @Test
        fun `deltakerliste har kun inaktiv koordinator - returnerer inaktiv koordinator`() {
            with(TiltakskoordinatorTilgangContext()) {
                medInaktivTilgang()

                val koordinatorer = tiltakskoordinatorTilgangRepository.hentKoordinatorer(deltakerliste.id, UUID.randomUUID())

                koordinatorer shouldHaveSize 1
                koordinatorer.first().erAktiv shouldBe false
            }
        }

        @Test
        fun `samme koordinator finnes som inaktiv og aktiv - returnerer aktiv koordinator`() {
            with(TiltakskoordinatorTilgangContext()) {
                medAktivTilgang()
                tiltakskoordinatorTilgangRepository.upsert(
                    secondTilgang.copy(
                        navAnsattId = navAnsatt.id,
                        gyldigTil = LocalDateTime.now(),
                    ),
                )

                val koordinatorer = tiltakskoordinatorTilgangRepository.hentKoordinatorer(deltakerliste.id, UUID.randomUUID())

                koordinatorer shouldHaveSize 1
                koordinatorer.first().erAktiv shouldBe true
            }
        }
    }

    @Nested
    inner class HentAktiveForDeltakerlisteTests {
        @Test
        fun `hentAktiveForDeltakerliste - aktiv tilgang - henter tilganger på deltakerliste`() {
            with(TiltakskoordinatorTilgangContext()) {
                medAktivTilgang()
                tiltakskoordinatorTilgangRepository.hentAktiveForDeltakerliste(deltakerliste.id) shouldHaveSize 1
            }
        }

        @Test
        fun `hentAktiveForDeltakerliste - inaktiv tilgang - henter ikke tilganger på deltakerliste`() {
            with(TiltakskoordinatorTilgangContext()) {
                medInaktivTilgang()
                tiltakskoordinatorTilgangRepository.hentAktiveForDeltakerliste(deltakerliste.id) shouldHaveSize 0
            }
        }
    }

    @Nested
    inner class HentUtdaterteTilgangerTests {
        @Test
        fun `hentUtdaterteTilganger - akkurat ved graceperiode grensen - returnerer ikke utdatert tilgang`() {
            with(TiltakskoordinatorTilgangContext()) {
                medAktivTilgang()
                medAvsluttetDeltakerliste(sluttDato = LocalDate.of(2026, 2, 28))

                tiltakskoordinatorTilgangRepository.hentUtdaterteTilganger(
                    today = LocalDate.of(2026, 8, 28),
                ) shouldHaveSize 0
            }
        }

        @Test
        fun `hentUtdaterteTilganger - forbi graceperiode grensen - returnerer utdatert tilgang`() {
            with(TiltakskoordinatorTilgangContext()) {
                medAktivTilgang()
                medAvsluttetDeltakerliste(sluttDato = LocalDate.of(2026, 2, 28))

                tiltakskoordinatorTilgangRepository.hentUtdaterteTilganger(
                    today = LocalDate.of(2026, 8, 29),
                ) shouldHaveSize 1
            }
        }
    }
}

fun sammenlignTilganger(
    tilgang1: TiltakskoordinatorDeltakerlisteTilgang,
    tilgang2: TiltakskoordinatorDeltakerlisteTilgang,
) {
    tilgang1.id shouldBe tilgang2.id
    tilgang1.navAnsattId shouldBe tilgang2.navAnsattId
    tilgang1.deltakerlisteId shouldBe tilgang2.deltakerlisteId
    tilgang1.gyldigFra shouldBeCloseTo tilgang2.gyldigFra
    tilgang1.gyldigTil shouldBeCloseTo tilgang2.gyldigTil
}

data class TiltakskoordinatorTilgangContext(
    val navAnsatt: NavAnsatt = lagNavAnsatt(),
    val secondNavAnsatt: NavAnsatt = lagNavAnsatt(navn = "Nav Navesen"),
    val tiltakstype: Tiltakstype = TestData.lagTiltakstype(),
    var deltakerliste: Deltakerliste = lagDeltakerliste(tiltakstype = tiltakstype),
    var tilgang: TiltakskoordinatorDeltakerlisteTilgang = lagTiltakskoordinatorTilgang(
        deltakerliste = deltakerliste,
        navAnsatt = navAnsatt,
    ),
    var secondTilgang: TiltakskoordinatorDeltakerlisteTilgang = lagTiltakskoordinatorTilgang(
        deltakerliste = deltakerliste,
        navAnsatt = secondNavAnsatt,
    ),
) {
    val navAnsattRepository = NavAnsattRepository()
    val tilgangsRepository = TiltakskoordinatorTilgangRepository()
    val deltakerlisteRepository = DeltakerlisteRepository()

    private companion object {
        @RegisterExtension
        val dbExtension = DatabaseTestExtension()
    }

    init {
        navAnsattRepository.upsert(navAnsatt)
        navAnsattRepository.upsert(secondNavAnsatt)
        TestRepository.insert(deltakerliste, tiltakstype)
    }

    fun medAktivTilgang() {
        tilgangsRepository.upsert(tilgang)
    }

    fun medInaktivTilgang() {
        tilgangsRepository.upsert(secondTilgang.copy(gyldigTil = LocalDateTime.now()))
    }

    fun medAvsluttetDeltakerliste(sluttDato: LocalDate = LocalDate.now()) {
        deltakerliste = deltakerliste.copy(
            status = GjennomforingStatusType.AVSLUTTET,
            sluttDato = sluttDato,
        )
        deltakerlisteRepository.upsert(deltakerliste, tiltakstype.id)
    }
}
