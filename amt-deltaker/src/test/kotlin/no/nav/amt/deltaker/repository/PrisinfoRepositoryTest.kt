@file:Suppress("ktlint:standard:no-wildcard-imports")

package no.nav.amt.deltaker.repository

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotliquery.queryOf
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.deltaker.utils.data.TestData.lagDeltakerliste
import no.nav.amt.deltaker.utils.data.TestRepository
import no.nav.amt.lib.models.deltaker.ANSKAFFELSE_SUB_TYPE
import no.nav.amt.lib.models.deltaker.INGENKOSTNADER_SUB_TYPE
import no.nav.amt.lib.testing.DatabaseTestExtension
import no.nav.amt.lib.testing.utils.TestData.lagNavAnsatt
import no.nav.amt.lib.testing.utils.TestData.lagNavEnhet
import no.nav.amt.lib.utils.database.Database
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.util.UUID

class PrisinfoRepositoryTest {
    @Nested
    inner class UpsertPrisinfoTests {
        @Test
        fun `lagrer prisinfo med alle felter`() {
            // Arrange
            TestRepository.insert(gjennomforingInTest)

            val prisinfoDbo = PrisinfoDbo(
                gjennomforingId = gjennomforingInTest.id,
                prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
                anskaffelsePris = 15000,
                tilleggsopplysninger = "Standard opplysning",
                begrunnelse = "~begrunnelse~",
            )

            // Act
            PrisinfoRepository.upsertPrisinfo(prisinfoDbo)

            PrisinfoGjennomforingLinkRepository.upsert(
                gjennomforingId = gjennomforingInTest.id,
                prisinformasjonId = prisinfoDbo.id,
                rolle = PrisinfoDbo.Rolle.ENDRING,
            )

            // Assert
            val result = PrisinfoRepository.hentPrisinfo(
                gjennomforingId = gjennomforingInTest.id,
                rolle = PrisinfoDbo.Rolle.ENDRING,
            )

            assertSoftly(result.shouldNotBeNull()) {
                gjennomforingId shouldBe gjennomforingInTest.id
                status shouldBe PrisinfoDbo.TotrinnskontrollStatus.KLADD_UTKAST
                prisinfoJsonSubtype shouldBe ANSKAFFELSE_SUB_TYPE
                anskaffelsePris shouldBe 15000
                tilleggsopplysninger shouldBe "Standard opplysning"
                begrunnelse shouldBe "~begrunnelse~"
            }
        }

        @Test
        fun `lagrer prisinfo med minimum felter satt`() {
            // Arrange
            val deltakerliste = lagDeltakerliste()
            TestRepository.insert(deltakerliste)

            val prisinfoDbo = PrisinfoDbo(
                gjennomforingId = deltakerliste.id,
                prisinfoJsonSubtype = INGENKOSTNADER_SUB_TYPE,
            )

            // Act
            PrisinfoRepository.upsertPrisinfo(prisinfoDbo = prisinfoDbo)

            PrisinfoGjennomforingLinkRepository.upsert(
                gjennomforingId = deltakerliste.id,
                prisinformasjonId = prisinfoDbo.id,
                rolle = PrisinfoDbo.Rolle.ENDRING,
            )

            // Assert
            val result = PrisinfoRepository.hentPrisinfo(
                gjennomforingId = deltakerliste.id,
                rolle = PrisinfoDbo.Rolle.ENDRING,
            )

            assertSoftly(result.shouldNotBeNull()) {
                prisinfoJsonSubtype shouldBe INGENKOSTNADER_SUB_TYPE
                anskaffelsePris shouldBe null
                tilleggsopplysninger shouldBe null
                begrunnelse shouldBe null
            }
        }

        @Test
        fun `oppdaterer eksisterende prisinfo med samme ID`() {
            // Arrange
            val deltakerliste = lagDeltakerliste()
            TestRepository.insert(deltakerliste)
            val prisinfo = PrisinfoDbo(
                gjennomforingId = deltakerliste.id,
                prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
                anskaffelsePris = 15000,
            )
            PrisinfoRepository.upsertPrisinfo(prisinfo)
            val oppdatertPrisinfo = prisinfo.copy(
                status = PrisinfoDbo.TotrinnskontrollStatus.SENDT,
                anskaffelsePris = 18000,
                begrunnelse = "Oppdatert pris",
            )

            // Act
            PrisinfoRepository.upsertPrisinfo(oppdatertPrisinfo)

            // Assert
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfo.id) shouldBe oppdatertPrisinfo
        }

        @Test
        fun `avviser oppdatering når pris-ID tilhører en annen gjennomføring`() {
            // Arrange
            val forsteGjennomforing = lagDeltakerliste()
            val andreGjennomforing = lagDeltakerliste()
            TestRepository.insertAll(forsteGjennomforing, andreGjennomforing)
            val prisinfo = PrisinfoDbo(
                gjennomforingId = forsteGjennomforing.id,
                prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
                anskaffelsePris = 15000,
            )
            PrisinfoRepository.upsertPrisinfo(prisinfo)
            val prisinfoForAnnenGjennomforing = prisinfo.copy(gjennomforingId = andreGjennomforing.id)

            // Act
            val feil = shouldThrow<IllegalStateException> {
                PrisinfoRepository.upsertPrisinfo(prisinfoForAnnenGjennomforing)
            }

            // Assert
            feil.message shouldBe "Prisinformasjon ${prisinfo.id} tilhører en annen gjennomføring"
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfo.id) shouldBe prisinfo
        }
    }

    @Nested
    inner class HentPrisinfoByIdTests {
        @Test
        fun `returnerer prisinfo med oppgitt ID`() {
            // Arrange
            val deltakerliste = lagDeltakerliste()
            TestRepository.insert(deltakerliste)
            val prisinfo = PrisinfoDbo(
                gjennomforingId = deltakerliste.id,
                prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
                anskaffelsePris = 15000,
                begrunnelse = "Begrunnelse",
            )
            PrisinfoRepository.upsertPrisinfo(prisinfo)

            // Act
            val result = PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfo.id)

            // Assert
            result shouldBe prisinfo
        }

        @Test
        fun `returnerer null når oppgitt prisinfo-ID ikke finnes`() {
            // Arrange
            val prisinformasjonId = UUID.randomUUID()

            // Act
            val result = PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinformasjonId)

            // Assert
            result shouldBe null
        }
    }

    @Nested
    inner class OppdaterStatusSomIkkeErGodkjentTests {
        @Test
        fun `oppdaterer status for prisinfo som ikke er godkjent`() {
            // Arrange
            val deltakerliste = lagDeltakerliste()
            TestRepository.insert(deltakerliste)
            val prisinfo = PrisinfoDbo(
                gjennomforingId = deltakerliste.id,
                prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
                anskaffelsePris = 15000,
            )
            PrisinfoRepository.upsertPrisinfo(prisinfo)

            // Act
            val antallOppdaterte = PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(
                prisinformasjonId = prisinfo.id,
                status = PrisinfoDbo.TotrinnskontrollStatus.RETURNERT,
            )

            // Assert
            antallOppdaterte shouldBe 1
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfo.id)?.status shouldBe
                PrisinfoDbo.TotrinnskontrollStatus.RETURNERT
        }

        @Test
        fun `returnerer 0 når prisinfo mangler`() {
            // Arrange
            val prisinformasjonId = UUID.randomUUID()

            // Act
            val antallOppdaterte = PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(
                prisinformasjonId = prisinformasjonId,
                status = PrisinfoDbo.TotrinnskontrollStatus.RETURNERT,
            )

            // Assert
            antallOppdaterte shouldBe 0
        }

        @Test
        fun `avviser oppdatering til godkjent status`() {
            // Arrange
            val prisinformasjonId = UUID.randomUUID()

            // Act
            val feil = shouldThrow<IllegalArgumentException> {
                PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(
                    prisinformasjonId = prisinformasjonId,
                    status = PrisinfoDbo.TotrinnskontrollStatus.GODKJENT,
                )
            }

            // Assert
            feil.message shouldBe "Status kan ikke settes til GODKJENT med denne metoden. Bruk settGodkjent()"
        }
    }

    @Nested
    inner class SettGodkjentTests {
        @Test
        fun `returnerer false og lagrer ikke godkjenner når prisinfo mangler`() {
            // Arrange
            val gjennomforingId = UUID.randomUUID()
            val prisinformasjonId = UUID.randomUUID()

            // Act
            val result = PrisinfoRepository.settGodkjent(
                gjennomforingId = gjennomforingId,
                prisinformasjonId = prisinformasjonId,
                godkjentAv = UUID.randomUUID(),
                godkjentAvEnhet = UUID.randomUUID(),
            )

            // Assert
            result shouldBe false
        }

        @Test
        fun `returnerer false når prisinfo tilhører en annen gjennomføring`() {
            // Arrange
            val gjennomforing = lagDeltakerliste()
            TestRepository.insert(gjennomforing)
            val prisinfo = PrisinfoDbo(
                gjennomforingId = gjennomforing.id,
                prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
                anskaffelsePris = 10000,
            )
            PrisinfoRepository.upsertPrisinfo(prisinfo)

            // Act
            val result = PrisinfoRepository.settGodkjent(
                gjennomforingId = UUID.randomUUID(),
                prisinformasjonId = prisinfo.id,
                godkjentAv = UUID.randomUUID(),
                godkjentAvEnhet = UUID.randomUUID(),
            )

            // Assert
            result shouldBe false
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfo.id)?.status shouldBe
                PrisinfoDbo.TotrinnskontrollStatus.KLADD_UTKAST
        }

        @Test
        fun `oppdaterer godkjenner ved ny godkjenning uten å åpne godkjent status`() {
            // Arrange
            val gjennomforing = lagDeltakerliste()
            val forsteEnhet = lagNavEnhet()
            val forsteAnsatt = lagNavAnsatt(navEnhetId = forsteEnhet.id)
            val nyEnhet = lagNavEnhet()
            val nyAnsatt = lagNavAnsatt(navEnhetId = nyEnhet.id)
            TestRepository.insertAll(gjennomforing, forsteEnhet, forsteAnsatt, nyEnhet, nyAnsatt)
            val prisinfo = PrisinfoDbo(
                gjennomforingId = gjennomforing.id,
                prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
                anskaffelsePris = 10000,
            )
            PrisinfoRepository.upsertPrisinfo(prisinfoDbo = prisinfo)
            val forsteGodkjenning = PrisinfoRepository.settGodkjent(
                gjennomforingId = gjennomforing.id,
                prisinformasjonId = prisinfo.id,
                godkjentAv = forsteAnsatt.id,
                godkjentAvEnhet = forsteEnhet.id,
            )

            // Act
            val oppdaterte = PrisinfoRepository.oppdaterStatusSomIkkeErGodkjent(
                prisinformasjonId = prisinfo.id,
                status = PrisinfoDbo.TotrinnskontrollStatus.RETURNERT,
            )

            val nyGodkjenning = PrisinfoRepository.settGodkjent(
                gjennomforingId = gjennomforing.id,
                prisinformasjonId = prisinfo.id,
                godkjentAv = nyAnsatt.id,
                godkjentAvEnhet = nyEnhet.id,
            )
            val lagretGodkjenner = Database.query { session ->
                session.run(
                    queryOf(
                        """
                        SELECT godkjent_av, godkjent_av_enhet
                        FROM prisinformasjon_godkjenning
                        WHERE prisinformasjon_id = ?
                        """.trimIndent(),
                        prisinfo.id,
                    ).map { row -> row.uuid("godkjent_av") to row.uuid("godkjent_av_enhet") }
                        .asSingle,
                )
            }

            // Assert
            forsteGodkjenning shouldBe true
            nyGodkjenning shouldBe true
            oppdaterte shouldBe 0
            PrisinfoRepository.hentPrisinfo(prisinformasjonId = prisinfo.id)?.status shouldBe PrisinfoDbo.TotrinnskontrollStatus.GODKJENT
            lagretGodkjenner shouldBe (nyAnsatt.id to nyEnhet.id)
        }
    }

    @Nested
    inner class HentPrisinfoTests {
        @Test
        fun `returnerer prisinfo koblet til gjennomføringen og rollen`() {
            // Arrange
            val deltakerliste = lagDeltakerliste()
            TestRepository.insert(deltakerliste)
            val prisinfo = PrisinfoDbo(
                gjennomforingId = deltakerliste.id,
                prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
                anskaffelsePris = 15000,
            )
            PrisinfoRepository.upsertPrisinfo(prisinfo)
            PrisinfoGjennomforingLinkRepository.upsert(
                gjennomforingId = deltakerliste.id,
                prisinformasjonId = prisinfo.id,
                rolle = PrisinfoDbo.Rolle.ENDRING,
            )

            // Act
            val result = PrisinfoRepository.hentPrisinfo(
                gjennomforingId = deltakerliste.id,
                rolle = PrisinfoDbo.Rolle.ENDRING,
            )

            // Assert
            result shouldBe prisinfo
        }

        @Test
        fun `returnerer null når prisinfo ikke finnes`() {
            // Arrange
            val deltakerliste = lagDeltakerliste()
            TestRepository.insert(deltakerliste)

            // Act
            val result = PrisinfoRepository.hentPrisinfo(
                gjennomforingId = deltakerliste.id,
                rolle = PrisinfoDbo.Rolle.ENDRING,
            )

            // Assert
            result shouldBe null
        }
    }

    @Nested
    inner class HentPrisinfoMapTests {
        @Test
        fun `returnerer tomt kart når gjennomføringen ikke har koblet prisinfo`() {
            // Arrange
            val deltakerliste = lagDeltakerliste()
            TestRepository.insert(deltakerliste)

            // Act
            val result = PrisinfoRepository.hentPrisinfoMap(deltakerliste.id)

            // Assert
            result shouldBe emptyMap()
        }

        @Test
        fun `returnerer prisinfo per koblet rolle`() {
            // Arrange
            val deltakerliste = lagDeltakerliste()
            TestRepository.insert(deltakerliste)
            val endring = PrisinfoDbo(
                gjennomforingId = deltakerliste.id,
                prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
                anskaffelsePris = 15000,
            )
            val gjeldende = PrisinfoDbo(
                gjennomforingId = deltakerliste.id,
                prisinfoJsonSubtype = INGENKOSTNADER_SUB_TYPE,
                tilleggsopplysninger = "Ingen kostnader",
            )
            PrisinfoRepository.upsertPrisinfo(endring)
            PrisinfoRepository.upsertPrisinfo(gjeldende)
            PrisinfoGjennomforingLinkRepository.upsert(
                gjennomforingId = deltakerliste.id,
                prisinformasjonId = endring.id,
                rolle = PrisinfoDbo.Rolle.ENDRING,
            )
            PrisinfoGjennomforingLinkRepository.upsert(
                gjennomforingId = deltakerliste.id,
                prisinformasjonId = gjeldende.id,
                rolle = PrisinfoDbo.Rolle.GJELDENDE,
            )

            // Act
            val result = PrisinfoRepository.hentPrisinfoMap(deltakerliste.id)

            // Assert
            result shouldBe mapOf(
                PrisinfoDbo.Rolle.ENDRING to endring,
                PrisinfoDbo.Rolle.GJELDENDE to gjeldende,
            )
        }
    }

    private companion object {
        @RegisterExtension
        val dbExtension = DatabaseTestExtension()

        val gjennomforingInTest = lagDeltakerliste()
    }
}
