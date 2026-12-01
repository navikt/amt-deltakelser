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
    JsonSubTypes.Type(value = EnkeltplassHendelsePayload.PrisinformasjonTilBehandling::class, name = "PrisinformasjonTilBehandling"),
    JsonSubTypes.Type(value = EnkeltplassHendelsePayload.PrisinformasjonGodkjent::class, name = "PrisinformasjonGodkjent"),
    JsonSubTypes.Type(value = EnkeltplassHendelsePayload.PrisinformasjonSattPaVent::class, name = "PrisinformasjonSattPaVent"),
    JsonSubTypes.Type(value = EnkeltplassHendelsePayload.PrisinformasjonReturnert::class, name = "PrisinformasjonReturnert"),
)
sealed interface EnkeltplassHendelsePayload {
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
        val payload: PrisinformasjonTilBehandlingPayload,
    ) : EnkeltplassHendelsePayload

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
    ) : EnkeltplassHendelsePayload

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
    ) : EnkeltplassHendelsePayload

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
        val payload: PrisinformasjonBesluttetPayload,
    ) : EnkeltplassHendelsePayload

    /**
     * Prisinnhold og behandlingsopplysninger før en beslutning er tatt.
     *
     * @param totrinnskontrollId ID for totrinnskontrollen, også brukt som lokal prisinformasjons-ID.
     * @param prisinformasjon Prisinnholdet som er sendt til behandling.
     * @param behandletAv Aktøren som sendte prisforslaget til behandling.
     * @param behandletBegrunnelse Behandlerens begrunnelse, eller `null` hvis den mangler.
     */
    data class PrisinformasjonTilBehandlingPayload(
        val totrinnskontrollId: UUID,
        val prisinformasjon: Prisinformasjon,
        val behandletAv: HendelseAgent,
        val behandletBegrunnelse: String?,
    )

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
        val behandletAv: HendelseAgent,
        val behandletBegrunnelse: String?,
        val besluttetAv: HendelseAgent,
        val besluttetBegrunnelse: String?,
    )
}
