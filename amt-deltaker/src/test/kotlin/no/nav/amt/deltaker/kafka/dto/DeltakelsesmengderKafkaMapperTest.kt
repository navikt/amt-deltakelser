package no.nav.amt.deltaker.kafka.dto

import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.kafka.payload.DeltakelsesmengderKafkaMapper
import no.nav.amt.deltaker.kafka.payload.DeltakerEksternV1Dto
import no.nav.amt.deltaker.kafka.payload.DeltakerV1Dto
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltaker
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerEndring
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerStatus
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestData.lagTiltakstype
import no.nav.amt.deltaker.utils.data.TestData.lagVedtak
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Vedtak
import no.nav.amt.lib.models.deltaker.deltakelsesmengde.toDeltakelsesmengder
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.models.person.NavAnsatt
import no.nav.amt.lib.models.person.NavEnhet
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavBruker
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate

class DeltakelsesmengderKafkaMapperTest {
    val navEnhet: NavEnhet = lagNavEnhet()
    val veileder: NavAnsatt = lagNavAnsatt(navEnhetId = navEnhet.id)

    var deltaker: Deltaker = lagDeltaker(
        status = lagDeltakerStatus(DeltakerStatus.Type.DELTAR),
        startdato = LocalDate.now().minusMonths(1),
        sluttdato = LocalDate.now().plusMonths(3),
        gjennomforing = lagDeltakerliste(
            tiltakstype = lagTiltakstype(tiltakskode = Tiltakskode.ARBEIDSFORBEREDENDE_TRENING),
        ),
        navBruker = lagNavBruker(navVeilederId = veileder.id, navEnhetId = navEnhet.id),
    )
    var vedtak: Vedtak = lagVedtak(
        deltakerVedVedtak = deltaker,
        fattet = deltaker.sistEndret.minusMonths(3),
        opprettetAv = veileder,
        opprettetAvEnhet = navEnhet,
    )
    val historikk: MutableList<DeltakerHistorikk> = mutableListOf(DeltakerHistorikk.Vedtak(vedtak))

    @Nested
    inner class BuildV1 {
        @Test
        fun `buildV1 - deltaker med deltakelsesmengder - v1 har deltakelsesmengder`() {
            DeltakelsesmengderKafkaMapper.buildV1(deltaker, historikk) shouldBe historikk.toDeltakelsesmengder().map {
                DeltakerV1Dto.DeltakelsesmengdeDto(
                    it.deltakelsesprosent.shouldNotBeNull(),
                    it.dagerPerUke,
                    it.gyldigFra,
                    it.opprettet,
                )
            }
        }

        @Test
        fun `buildV1 - fallback brukes før like perioder slås sammen`() {
            // Arrange
            val startdato = deltaker.startdato.shouldNotBeNull()
            val vedtakMedHundreProsent = lagVedtak(
                deltakerVedVedtak = deltaker.copy(deltakelsesprosent = 100F, dagerPerUke = 3F),
                fattet = startdato.atStartOfDay(),
            )
            val endring = lagDeltakerEndring(
                deltakerId = deltaker.id,
                endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                    deltakelsesprosent = null,
                    dagerPerUke = 3F,
                    gyldigFra = LocalDate.now().plusDays(1),
                    begrunnelse = null,
                ),
            )
            historikk.clear()
            historikk.addAll(listOf(DeltakerHistorikk.Vedtak(vedtakMedHundreProsent), DeltakerHistorikk.Endring(endring)))

            // Act
            val mengder = DeltakelsesmengderKafkaMapper.buildV1(deltaker, historikk)
            val mengderUtenFallback = historikk.toDeltakelsesmengder()

            // Assert
            mengder shouldBe listOf(
                DeltakerV1Dto.DeltakelsesmengdeDto(
                    deltakelsesprosent = 100F,
                    dagerPerUke = 3F,
                    gyldigFra = startdato,
                    opprettet = startdato.atStartOfDay(),
                ),
            )
            mengderUtenFallback.map { it.deltakelsesprosent } shouldBe listOf(100F, null)
        }

        @Test
        fun `buildV1 - tom endring publiseres fortsatt med hundre prosent`() {
            // Arrange
            val gyldigFra = LocalDate.now().plusDays(1)
            val endring = lagDeltakerEndring(
                deltakerId = deltaker.id,
                endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                    deltakelsesprosent = null,
                    dagerPerUke = null,
                    gyldigFra = gyldigFra,
                    begrunnelse = null,
                ),
            )
            historikk.add(DeltakerHistorikk.Endring(endring))

            // Act
            val mengde = DeltakelsesmengderKafkaMapper.buildV1(deltaker, historikk).last()

            // Assert
            mengde.deltakelsesprosent shouldBe 100F
            mengde.dagerPerUke shouldBe null
            mengde.gyldigFra shouldBe gyldigFra
        }

        @Test
        fun `buildV1 - vedtak uten prosent gir fortsatt ingen periode`() {
            listOf(3F, null).forEach { dager ->
                // Arrange
                val vedtakUtenProsent = lagVedtak(
                    deltakerVedVedtak = deltaker.copy(deltakelsesprosent = null, dagerPerUke = dager),
                    fattet = vedtak.fattet,
                )
                historikk.clear()
                historikk.add(DeltakerHistorikk.Vedtak(vedtakUtenProsent))

                // Act
                val mengder = DeltakelsesmengderKafkaMapper.buildV1(deltaker, historikk)
                val mengderUtenFallback = historikk.toDeltakelsesmengder()

                // Assert
                mengder shouldBe emptyList()
                mengderUtenFallback.map { it.dagerPerUke } shouldBe listOfNotNull(dager)
            }
        }

        @Test
        fun `buildV1 - deltaker på tiltak som ikke skal ha deltakelsesmengder - v1 har ikke deltakelsesmengder`(): Unit =
            Tiltakskode.entries
                .filter {
                    it !in setOf(
                        Tiltakskode.VARIG_TILRETTELAGT_ARBEID_SKJERMET,
                        Tiltakskode.ARBEIDSFORBEREDENDE_TRENING,
                        Tiltakskode.ARBEIDSMARKEDSOPPLAERING,
                        Tiltakskode.NORSKOPPLAERING_GRUNNLEGGENDE_FERDIGHETER_FOV,
                        Tiltakskode.STUDIESPESIALISERING,
                        Tiltakskode.FAG_OG_YRKESOPPLAERING,
                        Tiltakskode.HOYERE_YRKESFAGLIG_UTDANNING,
                    )
                }.forEach {
                    val deltaker2 = deltaker.copy(
                        gjennomforing = lagDeltakerliste(tiltakstype = lagTiltakstype(tiltakskode = it)),
                    )
                    DeltakelsesmengderKafkaMapper.buildV1(deltaker2, historikk) shouldBe emptyList()
                }

        @Test
        fun `buildV1 - deltakelsesmengde gyldig fra skal ikke være før startdato`() {
            val nyStartdato = deltaker.startdato.shouldNotBeNull().plusMonths(1)
            val deltakerMedStartDatoFrem = deltaker
                .copy(startdato = nyStartdato)

            val endring = lagDeltakerEndring(
                deltakerId = deltaker.id,
                endring = DeltakerEndring.Endring.EndreStartdato(
                    startdato = nyStartdato,
                    sluttdato = deltaker.sluttdato,
                    begrunnelse = null,
                ),
                endretAv = veileder.id,
                endretAvEnhet = navEnhet.id,
            )
            historikk.add(DeltakerHistorikk.Endring(endring))
            DeltakelsesmengderKafkaMapper
                .buildV1(deltakerMedStartDatoFrem, historikk)
                .first()
                .gyldigFra shouldBe nyStartdato
        }
    }

    @Nested
    inner class BuildEksternV1 {
        @Test
        fun `buildEksternV1 - deltaker med deltakelsesmengder - eksternV1 har deltakelsesmengder`() {
            val mengder = DeltakelsesmengderKafkaMapper.buildEksternV1(deltaker, historikk)

            mengder shouldBe historikk.toDeltakelsesmengder().map {
                DeltakerEksternV1Dto.DeltakelsesmengdeDto(
                    deltakelsesprosent = it.deltakelsesprosent,
                    dagerPerUke = it.dagerPerUke,
                    gyldigFraDato = it.gyldigFra,
                    opprettetTidspunkt = it.opprettet,
                )
            }
        }

        @Test
        fun `buildEksternV1 - bevarer manglende deltakelsesprosent i deltakelsesmengde`() {
            // Arrange
            val eksplisittProsent = lagDeltakerEndring(
                deltakerId = deltaker.id,
                endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                    deltakelsesprosent = 50F,
                    dagerPerUke = 3F,
                    gyldigFra = deltaker.startdato,
                    begrunnelse = null,
                ),
                endretAv = veileder.id,
                endretAvEnhet = navEnhet.id,
                endret = vedtak.sistEndret.plusDays(1),
            )

            val manglendeProsent = lagDeltakerEndring(
                deltakerId = deltaker.id,
                endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                    deltakelsesprosent = null,
                    dagerPerUke = 2F,
                    gyldigFra = deltaker.startdato?.plusDays(1),
                    begrunnelse = null,
                ),
                endretAv = veileder.id,
                endretAvEnhet = navEnhet.id,
                endret = vedtak.sistEndret.plusDays(2),
            )
            historikk.addAll(
                listOf(
                    DeltakerHistorikk.Endring(eksplisittProsent),
                    DeltakerHistorikk.Endring(manglendeProsent),
                ),
            )

            // Act
            val mengder = DeltakelsesmengderKafkaMapper.buildEksternV1(deltaker, historikk)

            // Assert
            mengder.map { it.deltakelsesprosent } shouldBe listOf(50F, null)
        }

        @Test
        fun `buildEksternV1 - alle tiltakstyper - har deltakelsesmengder`() {
            Tiltakskode.entries.forEach {
                val deltaker2 = deltaker.copy(
                    gjennomforing = lagDeltakerliste(tiltakstype = lagTiltakstype(tiltakskode = it)),
                )

                // Act
                val mengder = DeltakelsesmengderKafkaMapper.buildEksternV1(deltaker2, historikk)

                // Assert
                mengder.shouldNotBeEmpty()
            }
        }

        @Test
        fun `buildEksternV1 - deltakelsesmengde gyldig fra skal ikke være før startdato`() {
            val nyStartdato = deltaker.startdato.shouldNotBeNull().plusMonths(1)
            val deltakerMedStartDatoFrem = deltaker
                .copy(startdato = nyStartdato)

            val endring = lagDeltakerEndring(
                deltakerId = deltaker.id,
                endring = DeltakerEndring.Endring.EndreStartdato(
                    startdato = nyStartdato,
                    sluttdato = deltaker.sluttdato,
                    begrunnelse = null,
                ),
                endretAv = veileder.id,
                endretAvEnhet = navEnhet.id,
            )
            historikk.add(DeltakerHistorikk.Endring(endring))
            DeltakelsesmengderKafkaMapper
                .buildEksternV1(deltakerMedStartDatoFrem, historikk)
                .first()
                .gyldigFraDato shouldBe nyStartdato
        }
    }
}
