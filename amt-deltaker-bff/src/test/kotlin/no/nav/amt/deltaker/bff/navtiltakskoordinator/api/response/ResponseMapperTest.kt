@file:Suppress("ktlint:standard:no-wildcard-imports")

package no.nav.amt.deltaker.bff.navtiltakskoordinator.api.response

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.amt.deltaker.bff.navtiltakskoordinator.api.response.ResponseMapper.getDeltakelsesinnholdAnnet
import no.nav.amt.deltaker.bff.navtiltakskoordinator.ulestdeltakerhendelse.model.UlestHendelse
import no.nav.amt.deltaker.bff.navtiltakskoordinator.ulestdeltakerhendelse.model.UlestHendelseType
import no.nav.amt.deltaker.bff.utils.TestData
import no.nav.amt.internapi.deltaker.annetInnholdselement
import no.nav.amt.internapi.deltaker.response.DeltakerEndringAarsakResponse
import no.nav.amt.internapi.deltaker.response.DeltakerStatusResponse.Aarsak
import no.nav.amt.internapi.deltaker.response.EndringAarsakResponse
import no.nav.amt.internapi.deltaker.response.ForslagEndringResponse
import no.nav.amt.internapi.deltaker.response.NavVeilederResponse
import no.nav.amt.internapi.deltaker.response.VurderingResponse
import no.nav.amt.lib.models.arrangor.melding.EndringAarsak
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.amt.lib.models.arrangor.melding.Vurderingstype
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltaker.DeltakerEndring
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Innhold
import no.nav.amt.lib.models.deltakerliste.GjennomforingPameldingType
import no.nav.amt.lib.models.person.address.Adressebeskyttelse
import no.nav.amt.lib.utils.objectMapper
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class ResponseMapperTest {
    @Nested
    inner class BuildDeltakerDetaljerResponse {
        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `fritekst i detaljer følger persontilgangen for skjermede og adressebeskyttede deltakere`(harTilgang: Boolean) {
            // Arrange
            val statusbeskrivelse = "Fritekst i statusårsak"
            val vurderingsbegrunnelse = "Fritekst i vurdering"
            val forslag = TestData.lagForslag(
                begrunnelse = "Fritekst i forslag",
                endring = ForslagFraTiltaksarrangor.IkkeAktuell(EndringAarsak.Annet("Fritekst i forslagsårsak")),
            )
            val deltakere = (
                listOf(TestData.lagNavBrukerResponse(erSkjermet = true)) +
                    Adressebeskyttelse.entries.map { TestData.lagNavBrukerResponse(adressebeskyttelse = it) }
            ).map { navBruker ->
                TestData
                    .lagDeltakerModel(
                        navBrukerResponse = navBruker,
                        status = TestData.lagDeltakerStatus(
                            DeltakerStatus.Type.IKKE_AKTUELL,
                            DeltakerStatus.Aarsak(DeltakerStatus.Aarsak.Type.ANNET, statusbeskrivelse),
                        ),
                        endringsforslagFraArrangor = listOf(forslag),
                    ).copy(sisteVurdering = VurderingResponse(Vurderingstype.OPPFYLLER_IKKE_KRAVENE, vurderingsbegrunnelse))
            }

            deltakere.forEach { deltaker ->
                val hendelser = listOf(
                    UlestHendelse(
                        id = UUID.randomUUID(),
                        opprettet = LocalDateTime.now(),
                        deltakerId = deltaker.id,
                        ansvarlig = null,
                        hendelse = UlestHendelseType.IkkeAktuell(
                            aarsak = DeltakerEndring.Aarsak(DeltakerEndring.Aarsak.Type.ANNET, "Fritekst i hendelsesårsak"),
                            begrunnelseFraNav = "Fritekst fra Nav",
                            begrunnelseFraArrangor = "Fritekst fra arrangør",
                            endringFraForslag = forslag.endring,
                        ),
                    ),
                )

                // Act
                val response = ResponseMapper.buildDeltakerDetaljerResponse(deltaker, harTilgang, hendelser)
                val json = objectMapper.writeValueAsString(response)

                // Assert
                response.tilgangTilBruker shouldBe harTilgang
                response.status.type shouldBe DeltakerStatus.Type.IKKE_AKTUELL
                response.status.aarsak shouldBe Aarsak(DeltakerStatus.Aarsak.Type.ANNET, statusbeskrivelse.takeIf { harTilgang })
                response.vurdering shouldBe VurderingResponse(
                    Vurderingstype.OPPFYLLER_IKKE_KRAVENE,
                    vurderingsbegrunnelse.takeIf { harTilgang },
                )
                response.aktiveForslag.map { it.id } shouldBe if (harTilgang) listOf(forslag.id) else emptyList()
                response.ulesteHendelser.single().id shouldBe hendelser.single().id
                response.ulesteHendelser.single().opprettet shouldBe hendelser.single().opprettet
                response.ulesteHendelser.single().deltakerId shouldBe deltaker.id
                val hendelse = response.ulesteHendelser
                    .single()
                    .hendelse
                    .shouldBeInstanceOf<UlestHendelseTypeResponse.IkkeAktuell>()
                hendelse.aarsak.type shouldBe DeltakerEndringAarsakResponse.Type.ANNET
                hendelse.aarsak.beskrivelse shouldBe "Fritekst i hendelsesårsak".takeIf { harTilgang }
                hendelse.begrunnelseFraNav shouldBe "Fritekst fra Nav".takeIf { harTilgang }
                hendelse.begrunnelseFraArrangor shouldBe "Fritekst fra arrangør".takeIf { harTilgang }
                hendelse.endringFraForslag shouldBe ForslagEndringResponse.IkkeAktuell(
                    EndringAarsakResponse.Annet(if (harTilgang) "Fritekst i forslagsårsak" else ""),
                )
                listOf(
                    statusbeskrivelse,
                    vurderingsbegrunnelse,
                    "Fritekst i forslag",
                    "Fritekst i forslagsårsak",
                    "Fritekst i hendelsesårsak",
                    "Fritekst fra Nav",
                    "Fritekst fra arrangør",
                ).forEach { tekst -> json.contains(tekst) shouldBe harTilgang }
            }
        }

        @Test
        fun `skal bruke delte typer for veileder, vurdering og statusårsak`() {
            val veileder = NavVeilederResponse("Veileder", "12345678", "veileder@nav.no")
            val vurdering = VurderingResponse(Vurderingstype.OPPFYLLER_IKKE_KRAVENE, "Begrunnelse")
            val deltaker = TestData
                .lagDeltakerModel(
                    status = TestData.lagDeltakerStatus(
                        DeltakerStatus.Type.HAR_SLUTTET,
                        DeltakerStatus.Aarsak(DeltakerStatus.Aarsak.Type.ANNET, "Beskrivelse"),
                    ),
                ).let { it.copy(navBruker = it.navBruker.copy(navVeileder = veileder), sisteVurdering = vurdering) }

            val response = ResponseMapper.buildDeltakerDetaljerResponse(deltaker, true, emptyList())
            response.navVeileder shouldBe veileder
            response.vurdering shouldBe vurdering
            response.status shouldBe
                DeltakerStatusResponse(
                    DeltakerStatus.Type.HAR_SLUTTET,
                    Aarsak(DeltakerStatus.Aarsak.Type.ANNET, "Beskrivelse"),
                )
        }

        @Test
        fun `skal gi tom veileder, ingen vurdering og ingen statusårsak når de mangler`() {
            val deltaker = TestData
                .lagDeltakerModel()
                .let { it.copy(navBruker = it.navBruker.copy(navVeileder = null), sisteVurdering = null) }

            val response = ResponseMapper.buildDeltakerDetaljerResponse(deltaker, true, emptyList())
            response.navVeileder shouldBe NavVeilederResponse(null, null, null)
            response.vurdering shouldBe null
            response.status.aarsak shouldBe null
        }
    }

    @Nested
    inner class UlesteHendelserUtenFritekst {
        @Test
        fun `beholder alle hendelsestyper og metadata mens friteksten fjernes`() {
            // Arrange
            val fritekst = "Identifiserende fritekst"
            val dato = LocalDate.now()
            val aarsak = DeltakerEndringAarsakResponse(DeltakerEndringAarsakResponse.Type.ANNET, fritekst)
            val maskertAarsak = aarsak.copy(beskrivelse = null)
            val forslag = ForslagEndringResponse.IkkeAktuell(EndringAarsakResponse.Annet(fritekst))
            val maskertForslag = ForslagEndringResponse.IkkeAktuell(EndringAarsakResponse.Annet(""))
            val hendelser = listOf(
                UlestHendelseTypeResponse.InnbyggerGodkjennUtkast to UlestHendelseTypeResponse.InnbyggerGodkjennUtkast,
                UlestHendelseTypeResponse.NavGodkjennUtkast to UlestHendelseTypeResponse.NavGodkjennUtkast,
                UlestHendelseTypeResponse.LeggTilOppstartsdato(dato, null) to
                    UlestHendelseTypeResponse.LeggTilOppstartsdato(dato, null),
                UlestHendelseTypeResponse.FjernOppstartsdato(fritekst, fritekst, forslag) to
                    UlestHendelseTypeResponse.FjernOppstartsdato(null, null, maskertForslag),
                UlestHendelseTypeResponse.EndreStartdato(dato, dato.plusMonths(1), fritekst, fritekst, forslag) to
                    UlestHendelseTypeResponse.EndreStartdato(dato, dato.plusMonths(1), null, null, maskertForslag),
                UlestHendelseTypeResponse.IkkeAktuell(aarsak, fritekst, fritekst, forslag) to
                    UlestHendelseTypeResponse.IkkeAktuell(maskertAarsak, null, null, maskertForslag),
                UlestHendelseTypeResponse.AvsluttDeltakelse(aarsak, dato, fritekst, fritekst, forslag) to
                    UlestHendelseTypeResponse.AvsluttDeltakelse(maskertAarsak, dato, null, null, maskertForslag),
                UlestHendelseTypeResponse.AvbrytDeltakelse(aarsak, dato, fritekst, fritekst, forslag) to
                    UlestHendelseTypeResponse.AvbrytDeltakelse(maskertAarsak, dato, null, null, maskertForslag),
                UlestHendelseTypeResponse.ReaktiverDeltakelse(fritekst) to UlestHendelseTypeResponse.ReaktiverDeltakelse(""),
                UlestHendelseTypeResponse.AvsluttDeltakelse(null, dato, null, null, null) to
                    UlestHendelseTypeResponse.AvsluttDeltakelse(null, dato, null, null, null),
                UlestHendelseTypeResponse.AvbrytDeltakelse(null, dato, null, null, null) to
                    UlestHendelseTypeResponse.AvbrytDeltakelse(null, dato, null, null, null),
            )

            hendelser.forEach { (hendelse, forventetHendelse) ->
                val response = UlestHendelseResponse(
                    id = UUID.randomUUID(),
                    opprettet = LocalDateTime.now(),
                    deltakerId = UUID.randomUUID(),
                    ansvarlig = UlestHendelseResponse.AnsvarligNavnOgEnhetResponse("Nav-veileder", "Nav-enhet"),
                    hendelse = hendelse,
                )

                // Act
                val maskert = response.utenFritekst()

                // Assert
                maskert shouldBe response.copy(hendelse = forventetHendelse)
                objectMapper.writeValueAsString(maskert).contains(fritekst) shouldBe false
                response.hendelse shouldBe hendelse
            }
        }

        @Test
        fun `beholder strukturerte forslag og årsakstyper i uleste hendelser`() {
            // Arrange
            val fritekst = "Identifiserende fritekst i forslag"
            val dato = LocalDate.now()
            val aarsak = EndringAarsakResponse.Annet(fritekst)
            val maskertAarsak = EndringAarsakResponse.Annet("")
            val forslag = listOf(
                ForslagEndringResponse.AvsluttDeltakelse(dato, aarsak, true, false) to
                    ForslagEndringResponse.AvsluttDeltakelse(dato, maskertAarsak, true, false),
                ForslagEndringResponse.EndreAvslutning(aarsak, true, false, dato) to
                    ForslagEndringResponse.EndreAvslutning(maskertAarsak, true, false, dato),
                ForslagEndringResponse.IkkeAktuell(aarsak) to ForslagEndringResponse.IkkeAktuell(maskertAarsak),
                ForslagEndringResponse.Sluttarsak(aarsak) to ForslagEndringResponse.Sluttarsak(maskertAarsak),
                ForslagEndringResponse.ForlengDeltakelse(dato) to ForslagEndringResponse.ForlengDeltakelse(dato),
                ForslagEndringResponse.Deltakelsesmengde(50, 3, dato) to ForslagEndringResponse.Deltakelsesmengde(50, 3, dato),
                ForslagEndringResponse.Startdato(dato, null) to ForslagEndringResponse.Startdato(dato, null),
                ForslagEndringResponse.Sluttdato(dato) to ForslagEndringResponse.Sluttdato(dato),
                ForslagEndringResponse.FjernOppstartsdato to ForslagEndringResponse.FjernOppstartsdato,
                ForslagEndringResponse.AvsluttDeltakelse(null, null, null, null) to
                    ForslagEndringResponse.AvsluttDeltakelse(null, null, null, null),
                ForslagEndringResponse.EndreAvslutning(null, null, null) to ForslagEndringResponse.EndreAvslutning(null, null, null),
            ) + listOf(
                EndringAarsakResponse.Syk,
                EndringAarsakResponse.FattJobb,
                EndringAarsakResponse.TrengerAnnenStotte,
                EndringAarsakResponse.Utdanning,
                EndringAarsakResponse.IkkeMott,
            ).map { ForslagEndringResponse.IkkeAktuell(it) to ForslagEndringResponse.IkkeAktuell(it) }

            forslag.forEach { (endring, forventetEndring) ->
                val response = UlestHendelseResponse(
                    id = UUID.randomUUID(),
                    opprettet = LocalDateTime.now(),
                    deltakerId = UUID.randomUUID(),
                    ansvarlig = null,
                    hendelse = UlestHendelseTypeResponse.FjernOppstartsdato(fritekst, fritekst, endring),
                )

                // Act
                val maskert = response.utenFritekst()

                // Assert
                maskert.hendelse shouldBe UlestHendelseTypeResponse.FjernOppstartsdato(null, null, forventetEndring)
                objectMapper.writeValueAsString(maskert).contains(fritekst) shouldBe false
            }
        }
    }

    @Nested
    inner class GetDeltakelsesinnholdAnnet {
        @Test
        fun `skal returnere null hvis harTilgangTilBruker er false`() {
            getDeltakelsesinnholdAnnet(false, GjennomforingPameldingType.TRENGER_GODKJENNING, null) shouldBe null
        }

        @Test
        fun `skal returnere null hvis påmeldingstype er null`() {
            getDeltakelsesinnholdAnnet(true, null, null) shouldBe null
        }

        @Test
        fun `skal returnere null hvis påmeldingstype er DIREKTE_VEDTAK`() {
            getDeltakelsesinnholdAnnet(true, GjennomforingPameldingType.DIREKTE_VEDTAK, null) shouldBe null
        }

        @Test
        fun `skal returnere null hvis deltakelsesinnhold er null`() {
            getDeltakelsesinnholdAnnet(true, GjennomforingPameldingType.TRENGER_GODKJENNING, null) shouldBe null
        }

        @Test
        fun `skal returnere null hvis deltakelsesinnhold er tomt`() {
            val deltakelsesinnhold = Deltakelsesinnhold(ledetekst = null, innhold = emptyList())
            getDeltakelsesinnholdAnnet(true, GjennomforingPameldingType.TRENGER_GODKJENNING, deltakelsesinnhold) shouldBe null
        }

        @Test
        fun `skal returnere null hvis annetInnholdselement ikke finnes`() {
            val deltakelsesinnhold = Deltakelsesinnhold(
                ledetekst = null,
                innhold = listOf(Innhold(innholdskode = "IKKE_ANNET", beskrivelse = "beskrivelse", valgt = true, tekst = "IKKE annet")),
            )
            getDeltakelsesinnholdAnnet(true, GjennomforingPameldingType.TRENGER_GODKJENNING, deltakelsesinnhold) shouldBe null
        }

        @Test
        fun `skal returnere beskrivelse hvis annetInnholdselement finnes`() {
            val deltakelsesinnhold = Deltakelsesinnhold(
                ledetekst = null,
                innhold = listOf(
                    Innhold(innholdskode = annetInnholdselement.innholdskode, beskrivelse = "beskrivelse", valgt = true, tekst = "Annet"),
                ),
            )

            getDeltakelsesinnholdAnnet(true, GjennomforingPameldingType.TRENGER_GODKJENNING, deltakelsesinnhold) shouldBe "beskrivelse"
        }

        @Test
        fun `skal returnere null hvis beskrivelse er tom eller whitespace`() {
            val deltakelsesinnhold = Deltakelsesinnhold(
                ledetekst = null,
                innhold = listOf(
                    Innhold(innholdskode = annetInnholdselement.innholdskode, beskrivelse = "   ", valgt = true, tekst = "Annet"),
                ),
            )
            getDeltakelsesinnholdAnnet(true, GjennomforingPameldingType.TRENGER_GODKJENNING, deltakelsesinnhold) shouldBe null
        }

        @Test
        fun `skal returnere null hvis beskrivelse er null`() {
            val deltakelsesinnhold = Deltakelsesinnhold(
                ledetekst = null,
                innhold = listOf(
                    Innhold(innholdskode = annetInnholdselement.innholdskode, beskrivelse = null, valgt = true, tekst = "Annet"),
                ),
            )
            getDeltakelsesinnholdAnnet(true, GjennomforingPameldingType.TRENGER_GODKJENNING, deltakelsesinnhold) shouldBe null
        }

        @Test
        fun `skal returnere beskrivelse for riktig element selv om flere finnes`() {
            val deltakelsesinnhold = Deltakelsesinnhold(
                ledetekst = null,
                innhold = listOf(
                    Innhold(innholdskode = "IKKE_ANNET", beskrivelse = "feil", valgt = true, tekst = "Feil"),
                    Innhold(innholdskode = annetInnholdselement.innholdskode, beskrivelse = "riktig", valgt = true, tekst = "Annet"),
                ),
            )
            getDeltakelsesinnholdAnnet(true, GjennomforingPameldingType.TRENGER_GODKJENNING, deltakelsesinnhold) shouldBe "riktig"
        }
    }
}
