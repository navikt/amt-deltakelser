package no.nav.amt.deltaker.kafka.dto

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
        deltakelsesprosent = null,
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
                    it.deltakelsesprosent,
                    it.dagerPerUke,
                    it.gyldigFra,
                    it.opprettet,
                )
            }
        }

        @Test
        fun `buildV1 - manglende prosent bevares og perioder holdes adskilt`() {
            // Arrange
            val startdato = deltaker.startdato.shouldNotBeNull()
            val vedtakMedProsent = lagVedtak(
                deltakerVedVedtak = deltaker.copy(deltakelsesprosent = 80F, dagerPerUke = 3F),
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
            historikk.addAll(listOf(DeltakerHistorikk.Vedtak(vedtakMedProsent), DeltakerHistorikk.Endring(endring)))

            // Act
            val mengder = DeltakelsesmengderKafkaMapper.buildV1(deltaker, historikk)
            val mengderUtenFallback = historikk.toDeltakelsesmengder()

            // Assert
            mengder.map { it.deltakelsesprosent } shouldBe listOf(80F, null)
            mengderUtenFallback.map { it.deltakelsesprosent } shouldBe listOf(80F, null)
        }

        @Test
        fun `tom endring gir ingen deltakelsesmengder på deltaker-v1 og deltaker-ekstern-v1`() {
            // Arrange
            val endring = lagDeltakerEndring(
                deltakerId = deltaker.id,
                endring = DeltakerEndring.Endring.EndreDeltakelsesmengde(
                    deltakelsesprosent = null,
                    dagerPerUke = null,
                    gyldigFra = LocalDate.now().plusDays(1),
                    begrunnelse = null,
                ),
            )
            val historikkUtenMengde = listOf(DeltakerHistorikk.Endring(endring))

            // Act
            val v1Mengder = DeltakelsesmengderKafkaMapper.buildV1(deltaker, historikkUtenMengde)
            val eksternV1Mengder = DeltakelsesmengderKafkaMapper.buildEksternV1(deltaker, historikkUtenMengde)

            // Assert
            v1Mengder shouldBe emptyList()
            eksternV1Mengder shouldBe emptyList()
        }

        @Test
        fun `buildV1 - vedtak uten prosent beholder dager per uke`() {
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
                if (dager == null) {
                    mengder shouldBe emptyList()
                } else {
                    mengder.single().deltakelsesprosent shouldBe null
                    mengder.single().dagerPerUke shouldBe dager
                }
                mengderUtenFallback.map { it.dagerPerUke } shouldBe listOfNotNull(dager)
            }
        }

        @Test
        fun `buildV1 - mapper deltakelsesmengder kun for aktuelle tiltakstyper`() {
            val startdato = deltaker.startdato.shouldNotBeNull()
            val vedtakMedProsent = lagVedtak(
                deltakerVedVedtak = deltaker.copy(deltakelsesprosent = 65F, dagerPerUke = 3F),
                fattet = startdato.atStartOfDay(),
            )
            val historikkMedProsent = listOf(DeltakerHistorikk.Vedtak(vedtakMedProsent))
            val tiltakskoderMedDeltakelsesmengder = setOf(
                Tiltakskode.ARBEIDSFORBEREDENDE_TRENING,
                Tiltakskode.VARIG_TILRETTELAGT_ARBEID_SKJERMET,
            )

            Tiltakskode.entries
                .forEach { tiltakskode ->
                    val deltaker2 = deltaker.copy(
                        gjennomforing = lagDeltakerliste(tiltakstype = lagTiltakstype(tiltakskode = tiltakskode)),
                    )
                    val mengder = DeltakelsesmengderKafkaMapper.buildV1(deltaker2, historikkMedProsent)

                    if (tiltakskode in tiltakskoderMedDeltakelsesmengder) {
                        mengder.single().deltakelsesprosent shouldBe 65F
                    } else {
                        mengder shouldBe emptyList()
                    }
                }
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
            mengder shouldBe DeltakelsesmengderKafkaMapper.buildV1(deltaker, historikk).map {
                DeltakerEksternV1Dto.DeltakelsesmengdeDto(
                    deltakelsesprosent = it.deltakelsesprosent,
                    dagerPerUke = it.dagerPerUke,
                    gyldigFraDato = it.gyldigFra,
                    opprettetTidspunkt = it.opprettet,
                )
            }
        }

        @Test
        fun `buildEksternV1 - vedtak uten prosent beholder dager per uke`() {
            // Arrange
            val startdato = deltaker.startdato.shouldNotBeNull()
            val vedtakUtenProsent = lagVedtak(
                deltakerVedVedtak = deltaker.copy(deltakelsesprosent = null, dagerPerUke = 3F),
                fattet = startdato.atStartOfDay(),
            )

            // Act
            val mengde = DeltakelsesmengderKafkaMapper
                .buildEksternV1(deltaker, listOf(DeltakerHistorikk.Vedtak(vedtakUtenProsent)))
                .single()
            val v1Mengde = DeltakelsesmengderKafkaMapper
                .buildV1(deltaker, listOf(DeltakerHistorikk.Vedtak(vedtakUtenProsent)))
                .single()

            // Assert
            mengde.deltakelsesprosent shouldBe null
            mengde.dagerPerUke shouldBe 3F
            mengde.deltakelsesprosent shouldBe v1Mengde.deltakelsesprosent
            mengde.dagerPerUke shouldBe v1Mengde.dagerPerUke
        }

        @Test
        fun `buildEksternV1 - mapper deltakelsesprosent for alle tiltakstyper`() {
            val startdato = deltaker.startdato.shouldNotBeNull()
            val vedtakMedProsent = lagVedtak(
                deltakerVedVedtak = deltaker.copy(deltakelsesprosent = 65F, dagerPerUke = 3F),
                fattet = startdato.atStartOfDay(),
            )
            val historikkMedProsent = listOf(DeltakerHistorikk.Vedtak(vedtakMedProsent))

            Tiltakskode.entries.forEach { tiltakskode ->
                val deltaker2 = deltaker.copy(
                    gjennomforing = lagDeltakerliste(tiltakstype = lagTiltakstype(tiltakskode = tiltakskode)),
                )

                // Act
                val mengde = DeltakelsesmengderKafkaMapper
                    .buildEksternV1(deltaker2, historikkMedProsent)
                    .single()

                // Assert
                mengde.deltakelsesprosent shouldBe 65F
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
