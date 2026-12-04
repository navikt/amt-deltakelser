package no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import java.time.Instant
import java.util.UUID

/**
 * Jackson-modell for versjon 1 av Mulighetsrommets enkeltplasshendelser, med hendelsestype i feltet `type`.
 * Hendelses-ID identifiserer meldingen, mens payloadens totrinnskontroll-ID identifiserer prisinformasjonen.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes(
    JsonSubTypes.Type(value = EnkeltplassHendelseV1.PrisinformasjonTilBehandling::class, name = "PrisinformasjonTilBehandling"),
    JsonSubTypes.Type(value = EnkeltplassHendelseV1.PrisinformasjonGodkjent::class, name = "PrisinformasjonGodkjent"),
    JsonSubTypes.Type(value = EnkeltplassHendelseV1.PrisinformasjonOpprettet::class, name = "PrisinformasjonOpprettet"),
    JsonSubTypes.Type(value = EnkeltplassHendelseV1.PrisinformasjonSattPaVent::class, name = "PrisinformasjonSattPaVent"),
    JsonSubTypes.Type(value = EnkeltplassHendelseV1.PrisinformasjonReturnert::class, name = "PrisinformasjonReturnert"),
)
sealed interface EnkeltplassHendelseV1 {
    val hendelseId: UUID
    val gjennomforingId: UUID
    val tidspunkt: Instant

    /**
     * Prisforslag sendt til behandling.
     *
     * @param hendelseId Unik ID for hendelsen.
     * @param gjennomforingId Enkeltplassen som prisinformasjonen gjelder.
     * @param tidspunkt Tidspunktet behandlingen ble registrert i Mulighetsrommet.
     * @param payload Prisforslaget og opplysninger om behandleren.
     */
    data class PrisinformasjonTilBehandling(
        override val hendelseId: UUID,
        override val gjennomforingId: UUID,
        override val tidspunkt: Instant,
        val payload: Payload,
    ) : EnkeltplassHendelseV1 {
        data class Payload(
            val totrinnskontrollId: UUID,
            val prisinformasjon: Prisinformasjon,
            val behandletAv: String,
            val behandletBegrunnelse: String?,
        )
    }

    /**
     * Godkjent prisinformasjon, inkludert godkjenninger ved Arena-migrering.
     *
     * @param hendelseId Unik ID for hendelsen.
     * @param gjennomforingId Enkeltplassen som prisinformasjonen gjelder.
     * @param tidspunkt Tidspunktet godkjenningen ble registrert i Mulighetsrommet.
     * @param payload Godkjent prisinnhold og opplysninger om behandler og beslutter.
     */
    data class PrisinformasjonGodkjent(
        override val hendelseId: UUID,
        override val gjennomforingId: UUID,
        override val tidspunkt: Instant,
        val payload: PrisinformasjonBesluttetPayload,
    ) : EnkeltplassHendelseV1

    /**
     * Systemopprettet prisinformasjon ved bekreftet Arena-migrering.
     *
     * @param hendelseId Unik ID for hendelsen.
     * @param gjennomforingId Enkeltplassen som prisinformasjonen gjelder.
     * @param tidspunkt Tidspunktet opprettelsen ble registrert i Mulighetsrommet.
     * @param payload Prisinnhold, ID og opplysninger om hvem som opprettet prisinformasjonen.
     */
    data class PrisinformasjonOpprettet(
        override val hendelseId: UUID,
        override val gjennomforingId: UUID,
        override val tidspunkt: Instant,
        val payload: Payload,
    ) : EnkeltplassHendelseV1 {
        data class Payload(
            val totrinnskontrollId: UUID,
            val prisinformasjon: Prisinformasjon,
            val opprettetAv: String,
            val opprettetBegrunnelse: String?,
        )
    }

    /**
     * Prisforslag satt på vent av beslutteren.
     *
     * @param hendelseId Unik ID for hendelsen.
     * @param gjennomforingId Enkeltplassen som prisinformasjonen gjelder.
     * @param tidspunkt Tidspunktet beslutningen ble registrert i Mulighetsrommet.
     * @param payload Prisforslaget og opplysninger om beslutningen.
     */
    data class PrisinformasjonSattPaVent(
        override val hendelseId: UUID,
        override val gjennomforingId: UUID,
        override val tidspunkt: Instant,
        val payload: PrisinformasjonBesluttetPayload,
    ) : EnkeltplassHendelseV1

    /**
     * Prisforslag returnert til behandleren.
     *
     * @param hendelseId Unik ID for hendelsen.
     * @param gjennomforingId Enkeltplassen som prisinformasjonen gjelder.
     * @param tidspunkt Tidspunktet returen ble registrert i Mulighetsrommet.
     * @param payload Prisforslaget og opplysninger om beslutningen.
     */
    data class PrisinformasjonReturnert(
        override val hendelseId: UUID,
        override val gjennomforingId: UUID,
        override val tidspunkt: Instant,
        val payload: Payload,
    ) : EnkeltplassHendelseV1 {
        data class Payload(
            val totrinnskontrollId: UUID,
            val prisinformasjon: Prisinformasjon,
            val behandletAv: String,
            val behandletBegrunnelse: String?,
            val besluttetAv: HendelseAgent,
            val besluttetBegrunnelse: String?,
        )
    }

    //
    // payloads herfra
    //

    /**
     * Prisinnhold og beslutningsopplysninger ved godkjenning, venting eller retur.
     *
     * @param totrinnskontrollId ID for totrinnskontrollen, også brukt som lokal prisinformasjons-ID.
     * @param prisinformasjon Prisinnholdet som beslutningen gjelder.
     * @param behandletAv Aktøren som sendte prisforslaget til behandling.
     * @param behandletBegrunnelse Behandlerens begrunnelse, eller `null` hvis den mangler.
     * @param besluttetAv Aktøren som godkjente, satte på vent eller returnerte prisforslaget.
     * @param besluttetBegrunnelse Beslutterens begrunnelse, eller `null` hvis den mangler.
     */
    data class PrisinformasjonBesluttetPayload(
        val totrinnskontrollId: UUID,
        val prisinformasjon: Prisinformasjon,
        val behandletAv: String,
        val behandletBegrunnelse: String?,
        val besluttetAv: String,
        val besluttetBegrunnelse: String?,
    )
}
