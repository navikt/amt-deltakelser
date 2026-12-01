package no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload.PrisinformasjonBesluttetPayload
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload.PrisinformasjonGodkjent
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload.PrisinformasjonReturnert
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload.PrisinformasjonSattPaVent
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload.PrisinformasjonTilBehandling
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelsePayload.PrisinformasjonTilBehandlingPayload
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Tilskudd.Tilskuddstype
import no.nav.amt.lib.utils.objectMapper
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tools.jackson.databind.exc.InvalidTypeIdException
import tools.jackson.databind.exc.MismatchedInputException
import tools.jackson.module.kotlin.readValue
import java.time.Instant
import java.util.UUID

class EnkeltplassHendelsePayloadTest {
    private val hendelseId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val gjennomforingId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val totrinnskontrollId = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val tidspunkt = Instant.parse("2026-11-18T12:00:00.123456Z")

    @Test
    fun `deserialiserer innsending uten beslutning eller begrunnelse`() {
        val json = hendelseJson(
            type = "PrisinformasjonTilBehandling",
            payload =
                """
                {
                  "totrinnskontrollId": "$totrinnskontrollId",
                  "prisinformasjon": { "type": "Anskaffelse", "pris": 4200 },
                  "behandletAv": { "type": "NAV_ANSATT", "navIdent": "A123456" },
                  "behandletBegrunnelse": null
                }
                """.trimIndent(),
        )

        objectMapper.readValue<EnkeltplassHendelsePayload>(json) shouldBe PrisinformasjonTilBehandling(
            hendelseId = hendelseId,
            gjennomforingId = gjennomforingId,
            tidspunkt = tidspunkt,
            payload = PrisinformasjonTilBehandlingPayload(
                totrinnskontrollId = totrinnskontrollId,
                prisinformasjon = Prisinformasjon.Anskaffelse(4200),
                behandletAv = HendelseAgent.NavAnsatt("A123456"),
                behandletBegrunnelse = null,
            ),
        )
    }

    @Test
    fun `deserialiserer godkjenning med ulike ansatte og null beslutningsbegrunnelse`() {
        val json = hendelseJson("PrisinformasjonGodkjent", besluttetPayloadJson())

        objectMapper.readValue<EnkeltplassHendelsePayload>(json) shouldBe PrisinformasjonGodkjent(
            hendelseId = hendelseId,
            gjennomforingId = gjennomforingId,
            tidspunkt = tidspunkt,
            payload = forventetBesluttetPayload(),
        )
    }

    @Test
    fun `deserialiserer prisinformasjon satt på vent med begrunnelse`() {
        val json = hendelseJson(
            "PrisinformasjonSattPaVent",
            besluttetPayloadJson(besluttetBegrunnelse = "\"Trenger dokumentasjon\""),
        )

        objectMapper.readValue<EnkeltplassHendelsePayload>(json) shouldBe PrisinformasjonSattPaVent(
            hendelseId = hendelseId,
            gjennomforingId = gjennomforingId,
            tidspunkt = tidspunkt,
            payload = forventetBesluttetPayload().copy(besluttetBegrunnelse = "Trenger dokumentasjon"),
        )
    }

    @Test
    fun `deserialiserer prisinformasjon returnert av systemet`() {
        val json = hendelseJson(
            "PrisinformasjonReturnert",
            besluttetPayloadJson(
                besluttetAv = """{ "type": "SYSTEM", "system": "Tiltaksadministrasjon" }""",
                besluttetBegrunnelse = "\"Erstattet av en nyere prisendring\"",
            ),
        )

        objectMapper.readValue<EnkeltplassHendelsePayload>(json) shouldBe PrisinformasjonReturnert(
            hendelseId = hendelseId,
            gjennomforingId = gjennomforingId,
            tidspunkt = tidspunkt,
            payload = forventetBesluttetPayload().copy(
                besluttetAv = HendelseAgent.System("Tiltaksadministrasjon"),
                besluttetBegrunnelse = "Erstattet av en nyere prisendring",
            ),
        )
    }

    @Test
    fun `deserialiserer systemgodkjenning ved migrering`() {
        val json = hendelseJson(
            "PrisinformasjonGodkjent",
            besluttetPayloadJson(besluttetAv = """{ "type": "SYSTEM", "system": "Tiltaksadministrasjon" }"""),
        )

        val hendelse = objectMapper.readValue<EnkeltplassHendelsePayload>(json).shouldBeInstanceOf<PrisinformasjonGodkjent>()

        hendelse.payload.besluttetAv shouldBe HendelseAgent.System("Tiltaksadministrasjon")
    }

    @Test
    fun `deserialiserer alle tilskuddstyper fra map med null tilleggsopplysninger`() {
        val json = hendelseJson(
            "PrisinformasjonGodkjent",
            besluttetPayloadJson(
                prisinformasjon =
                    """
                    {
                      "type": "Tilskudd",
                      "tilskudd": {
                        "SKOLEPENGER": 12000,
                        "STUDIEREISE": 2000,
                        "EKSAMENSGEBYR": 500,
                        "SEMESTERAVGIFT": 800,
                        "INTEGRERT_BOTILBUD": 3000
                      },
                      "tilleggsopplysninger": null
                    }
                    """.trimIndent(),
            ),
        )

        val hendelse = objectMapper.readValue<EnkeltplassHendelsePayload>(json).shouldBeInstanceOf<PrisinformasjonGodkjent>()

        hendelse.payload.prisinformasjon shouldBe Prisinformasjon.Tilskudd(
            tilskudd = mapOf(
                Tilskuddstype.SKOLEPENGER to 12000,
                Tilskuddstype.STUDIEREISE to 2000,
                Tilskuddstype.EKSAMENSGEBYR to 500,
                Tilskuddstype.SEMESTERAVGIFT to 800,
                Tilskuddstype.INTEGRERT_BOTILBUD to 3000,
            ),
            tilleggsopplysninger = null,
        )
    }

    @Test
    fun `deserialiserer ingen kostnader uten årsak`() {
        val json = hendelseJson(
            "PrisinformasjonGodkjent",
            besluttetPayloadJson(
                prisinformasjon = """{ "type": "IngenKostnader", "tilleggsopplysninger": "Ingen utgifter" }""",
            ),
        )

        val hendelse = objectMapper.readValue<EnkeltplassHendelsePayload>(json).shouldBeInstanceOf<PrisinformasjonGodkjent>()

        hendelse.payload.prisinformasjon shouldBe Prisinformasjon.IngenKostnader("Ingen utgifter")
    }

    @Test
    fun `avviser ukjent hendelsestype`() {
        val json = hendelseJson("UkjentHendelse", besluttetPayloadJson())

        shouldThrow<InvalidTypeIdException> {
            objectMapper.readValue<EnkeltplassHendelsePayload>(json)
        }
    }

    @Test
    fun `avviser arrangør som agent`() {
        val json = hendelseJson(
            "PrisinformasjonGodkjent",
            besluttetPayloadJson(besluttetAv = """{ "type": "ARRANGOR" }"""),
        )

        shouldThrow<InvalidTypeIdException> {
            objectMapper.readValue<EnkeltplassHendelsePayload>(json)
        }
    }

    @Test
    fun `avviser ukjent prisinformasjonstype`() {
        val json = hendelseJson(
            "PrisinformasjonGodkjent",
            besluttetPayloadJson(prisinformasjon = """{ "type": "UkjentPrisinformasjon" }"""),
        )

        shouldThrow<InvalidTypeIdException> {
            objectMapper.readValue<EnkeltplassHendelsePayload>(json)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["PrisinformasjonGodkjent", "PrisinformasjonSattPaVent", "PrisinformasjonReturnert"])
    fun `avviser besluttet hendelse uten beslutningstaker`(type: String) {
        val json = hendelseJson(
            type,
            """
            {
              "totrinnskontrollId": "$totrinnskontrollId",
              "prisinformasjon": { "type": "Anskaffelse", "pris": 4200 },
              "behandletAv": { "type": "NAV_ANSATT", "navIdent": "A123456" },
              "behandletBegrunnelse": null,
              "besluttetBegrunnelse": null
            }
            """.trimIndent(),
        )

        shouldThrow<MismatchedInputException> {
            objectMapper.readValue<EnkeltplassHendelsePayload>(json)
        }
    }

    private fun hendelseJson(
        type: String,
        payload: String,
    ): String =
        """
        {
          "type": "$type",
          "hendelseId": "$hendelseId",
          "gjennomforingId": "$gjennomforingId",
          "tidspunkt": "$tidspunkt",
          "payload": $payload
        }
        """.trimIndent()

    private fun besluttetPayloadJson(
        prisinformasjon: String = """{ "type": "Anskaffelse", "pris": 4200 }""",
        besluttetAv: String = """{ "type": "NAV_ANSATT", "navIdent": "B654321" }""",
        besluttetBegrunnelse: String = "null",
    ): String =
        """
        {
          "totrinnskontrollId": "$totrinnskontrollId",
          "prisinformasjon": $prisinformasjon,
          "behandletAv": { "type": "NAV_ANSATT", "navIdent": "A123456" },
          "behandletBegrunnelse": "Oppdatert pris",
          "besluttetAv": $besluttetAv,
          "besluttetBegrunnelse": $besluttetBegrunnelse
        }
        """.trimIndent()

    private fun forventetBesluttetPayload() = PrisinformasjonBesluttetPayload(
        totrinnskontrollId = totrinnskontrollId,
        prisinformasjon = Prisinformasjon.Anskaffelse(4200),
        behandletAv = HendelseAgent.NavAnsatt("A123456"),
        behandletBegrunnelse = "Oppdatert pris",
        besluttetAv = HendelseAgent.NavAnsatt("B654321"),
        besluttetBegrunnelse = null,
    )
}
