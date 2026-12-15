package no.nav.amt.lib.models.arrangor.melding

import io.kotest.matchers.shouldBe
import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.utils.objectMapper
import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.readValue
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class ForslagFraTiltaksarrangorTest {
    private val id = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val deltakerId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val ansattId = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val opprettet = LocalDateTime.of(2026, 1, 2, 10, 15, 30)
    private val sluttdato = LocalDate.of(2026, 2, 1)
    private val forslag =
        ForslagFraTiltaksarrangor(
            id = id,
            deltakerId = deltakerId,
            opprettetAvArrangorAnsattId = ansattId,
            opprettet = opprettet,
            begrunnelse = "Trenger mer tid",
            endring = ForslagFraTiltaksarrangor.ForlengDeltakelse(sluttdato),
            status = ForslagFraTiltaksarrangor.Status.VenterPaSvar,
        )
    private val gammelJson =
        """
        {
            "type": "Forslag",
            "id": "00000000-0000-0000-0000-000000000001",
            "deltakerId": "00000000-0000-0000-0000-000000000002",
            "opprettetAvArrangorAnsattId": "00000000-0000-0000-0000-000000000003",
            "opprettet": "2026-01-02T10:15:30",
            "begrunnelse": "Trenger mer tid",
            "endring": {"type": "ForlengDeltakelse", "sluttdato": "2026-02-01"},
            "status": {"type": "VenterPaSvar"}
        }
        """.trimIndent()

    @Test
    fun `gammel JSON med typen Forslag leses som omdøpt modell`() {
        objectMapper.readValue<Melding>(gammelJson) shouldBe forslag
        objectMapper.readValue<ForslagFraTiltaksarrangor>(gammelJson) shouldBe forslag
    }

    @Test
    fun `serialisering beholder gamle typenavn og felter`() {
        val json = objectMapper.writeValueAsString(forslag)
        val tre = objectMapper.readTree(json)

        objectMapper.readTree(gammelJson).properties().forEach { (navn, verdi) ->
            tre[navn] shouldBe verdi
        }
        objectMapper.readValue<Melding>(json) shouldBe forslag

        val meldingJson = objectMapper.writerFor(Melding::class.java).writeValueAsString(forslag)
        objectMapper.readTree(meldingJson) shouldBe tre
    }

    @Test
    fun `nøstede endringer og statuser beholder typenavn ved serialisering og deserialisering`() {
        val navAnsatt = ForslagFraTiltaksarrangor.NavAnsatt(ansattId, id)
        val statuser =
            listOf(
                "VenterPaSvar" to ForslagFraTiltaksarrangor.Status.VenterPaSvar,
                "Godkjent" to ForslagFraTiltaksarrangor.Status.Godkjent(navAnsatt, opprettet),
                "Avvist" to ForslagFraTiltaksarrangor.Status.Avvist(navAnsatt, opprettet, "Begrunnelse"),
                "Tilbakekalt" to ForslagFraTiltaksarrangor.Status.Tilbakekalt(ansattId, opprettet),
                "Erstattet" to ForslagFraTiltaksarrangor.Status.Erstattet(id, opprettet),
            )
        val endringer =
            listOf(
                "ForlengDeltakelse" to ForslagFraTiltaksarrangor.ForlengDeltakelse(sluttdato),
                "AvsluttDeltakelse" to ForslagFraTiltaksarrangor.AvsluttDeltakelse(sluttdato, EndringAarsak.Syk, true, false),
                "EndreAvslutning" to ForslagFraTiltaksarrangor.EndreAvslutning(EndringAarsak.FattJobb, true, true, sluttdato),
                "IkkeAktuell" to ForslagFraTiltaksarrangor.IkkeAktuell(EndringAarsak.Annet("Begrunnelse")),
                "Deltakelsesmengde" to ForslagFraTiltaksarrangor.Deltakelsesmengde(50, 2, sluttdato),
                "Startdato" to ForslagFraTiltaksarrangor.Startdato(opprettet.toLocalDate(), sluttdato),
                "Sluttdato" to ForslagFraTiltaksarrangor.Sluttdato(sluttdato),
                "Sluttarsak" to ForslagFraTiltaksarrangor.Sluttarsak(EndringAarsak.Utdanning),
                "FjernOppstartsdato" to ForslagFraTiltaksarrangor.FjernOppstartsdato,
            )

        endringer.forEach { (endringstype, endring) ->
            statuser.forEach { (statustype, status) ->
                val forventet = forslag.copy(endring = endring, status = status)
                val json = objectMapper.writeValueAsString(forventet)
                val tre = objectMapper.readTree(json)

                tre["type"].asString() shouldBe "Forslag"
                tre["endring"]["type"].asString() shouldBe endringstype
                tre["status"]["type"].asString() shouldBe statustype
                objectMapper.readValue<Melding>(json) shouldBe forventet
            }
        }
    }

    @Test
    fun `historikk beholder typen Forslag og feltnavnet forslag`() {
        val historikk = DeltakerHistorikk.Forslag(forslag)
        val gammelHistorikkJson = """{"type":"Forslag","forslag":$gammelJson}"""
        val json = objectMapper.writeValueAsString(historikk)
        val tre = objectMapper.readTree(json)

        tre["type"].asString() shouldBe "Forslag"
        tre["forslag"]["type"].asString() shouldBe "Forslag"
        objectMapper.readValue<DeltakerHistorikk>(gammelHistorikkJson) shouldBe historikk
        objectMapper.readValue<DeltakerHistorikk>(json) shouldBe historikk
    }
}
