package no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelseV1.PrisinformasjonBesluttetPayload
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelseV1.PrisinformasjonGodkjent
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelseV1.PrisinformasjonReturnert
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelseV1.PrisinformasjonSattPaVent
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelseV1.PrisinformasjonTilBehandling
import no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse.EnkeltplassHendelseV1.PrisinformasjonTilBehandling.Payload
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
                  "behandletAv": "A123456",
                  "behandletBegrunnelse": null
                }
                """.trimIndent(),
        )

        objectMapper.readValue<EnkeltplassHendelseV1>(json) shouldBe PrisinformasjonTilBehandling(
            hendelseId = hendelseId,
            gjennomforingId = gjennomforingId,
            tidspunkt = tidspunkt,
            payload = Payload(
                totrinnskontrollId = totrinnskontrollId,
                prisinformasjon = Prisinformasjon.Anskaffelse(4200),
                behandletAv = "A123456",
                behandletBegrunnelse = null,
            ),
        )
    }

    @Test
    fun `deserialiserer prisinformasjon opprettet`() {
        val json = hendelseJson(
            "PrisinformasjonOpprettet",
            """
            {
              "totrinnskontrollId": "$totrinnskontrollId",
              "prisinformasjon": { "type": "Anskaffelse", "pris": 4200 },
              "opprettetAv": "A123456",
              "opprettetBegrunnelse": "Overført fra Arena"
            }
            """.trimIndent(),
        )

        objectMapper.readValue<EnkeltplassHendelseV1>(json) shouldBe
            EnkeltplassHendelseV1.PrisinformasjonOpprettet(
                hendelseId = hendelseId,
                gjennomforingId = gjennomforingId,
                tidspunkt = tidspunkt,
                payload = EnkeltplassHendelseV1.PrisinformasjonOpprettet.Payload(
                    totrinnskontrollId = totrinnskontrollId,
                    prisinformasjon = Prisinformasjon.Anskaffelse(4200),
                    opprettetAv = "A123456",
                    opprettetBegrunnelse = "Overført fra Arena",
                ),
            )
    }

    @Test
    fun `deserialiserer godkjenning med ulike ansatte og null beslutningsbegrunnelse`() {
        val json = hendelseJson("PrisinformasjonGodkjent", besluttetPayloadJson())

        objectMapper.readValue<EnkeltplassHendelseV1>(json) shouldBe PrisinformasjonGodkjent(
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

        objectMapper.readValue<EnkeltplassHendelseV1>(json) shouldBe PrisinformasjonSattPaVent(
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

        objectMapper.readValue<EnkeltplassHendelseV1>(json) shouldBe PrisinformasjonReturnert(
            hendelseId = hendelseId,
            gjennomforingId = gjennomforingId,
            tidspunkt = tidspunkt,
            payload = EnkeltplassHendelseV1.PrisinformasjonReturnert.Payload(
                totrinnskontrollId = totrinnskontrollId,
                prisinformasjon = Prisinformasjon.Anskaffelse(4200),
                behandletAv = "A123456",
                behandletBegrunnelse = "Oppdatert pris",
                besluttetAv = HendelseAgent.System("Tiltaksadministrasjon"),
                besluttetBegrunnelse = "Erstattet av en nyere prisendring",
            ),
        )
    }

    @Test
    fun `deserialiserer opprettet prisinformasjon uten begrunnelse`() {
        val json = hendelseJson(
            "PrisinformasjonOpprettet",
            """
            {
              "totrinnskontrollId": "$totrinnskontrollId",
              "prisinformasjon": { "type": "Anskaffelse", "pris": 4200 },
              "opprettetAv": "A123456",
              "opprettetBegrunnelse": null
            }
            """.trimIndent(),
        )

        val hendelse = objectMapper.readValue<EnkeltplassHendelseV1>(json)
        val opprettet = hendelse.shouldBeInstanceOf<EnkeltplassHendelseV1.PrisinformasjonOpprettet>()

        opprettet.payload.opprettetBegrunnelse shouldBe null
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

        val hendelse = objectMapper.readValue<EnkeltplassHendelseV1>(json).shouldBeInstanceOf<PrisinformasjonGodkjent>()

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

        val hendelse = objectMapper.readValue<EnkeltplassHendelseV1>(json).shouldBeInstanceOf<PrisinformasjonGodkjent>()

        hendelse.payload.prisinformasjon shouldBe Prisinformasjon.IngenKostnader("Ingen utgifter")
    }

    @Test
    fun `avviser ukjent hendelsestype`() {
        val json = hendelseJson("UkjentHendelse", besluttetPayloadJson())

        shouldThrow<InvalidTypeIdException> {
            objectMapper.readValue<EnkeltplassHendelseV1>(json)
        }
    }

    @Test
    fun `avviser arrangør som agent`() {
        val json = hendelseJson(
            "PrisinformasjonReturnert",
            besluttetPayloadJson(besluttetAv = """{ "type": "ARRANGOR" }"""),
        )

        shouldThrow<InvalidTypeIdException> {
            objectMapper.readValue<EnkeltplassHendelseV1>(json)
        }
    }

    @Test
    fun `avviser ukjent prisinformasjonstype`() {
        val json = hendelseJson(
            "PrisinformasjonGodkjent",
            besluttetPayloadJson(prisinformasjon = """{ "type": "UkjentPrisinformasjon" }"""),
        )

        shouldThrow<InvalidTypeIdException> {
            objectMapper.readValue<EnkeltplassHendelseV1>(json)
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
            objectMapper.readValue<EnkeltplassHendelseV1>(json)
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
        besluttetAv: String = "\"B654321\"",
        besluttetBegrunnelse: String = "null",
    ): String =
        """
        {
          "totrinnskontrollId": "$totrinnskontrollId",
          "prisinformasjon": $prisinformasjon,
          "behandletAv": "A123456",
          "behandletBegrunnelse": "Oppdatert pris",
          "besluttetAv": $besluttetAv,
          "besluttetBegrunnelse": $besluttetBegrunnelse
        }
        """.trimIndent()

    private fun forventetBesluttetPayload() = PrisinformasjonBesluttetPayload(
        totrinnskontrollId = totrinnskontrollId,
        prisinformasjon = Prisinformasjon.Anskaffelse(4200),
        behandletAv = "A123456",
        behandletBegrunnelse = "Oppdatert pris",
        besluttetAv = "B654321",
        besluttetBegrunnelse = null,
    )
}
