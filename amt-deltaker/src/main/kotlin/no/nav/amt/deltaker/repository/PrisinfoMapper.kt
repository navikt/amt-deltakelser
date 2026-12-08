package no.nav.amt.deltaker.repository

import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.deltaker.repository.dbo.Priskomponent
import no.nav.amt.lib.models.deltaker.ANSKAFFELSE_SUB_TYPE
import no.nav.amt.lib.models.deltaker.INGENKOSTNADER_SUB_TYPE
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Anskaffelse
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.IngenKostnader
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Tilskudd
import no.nav.amt.lib.models.deltaker.PrisinformasjonDto.Tilskudd.TilskuddInfo
import no.nav.amt.lib.models.deltaker.TILSKUDD_SUB_TYPE
import java.util.UUID

/**
 * Konverterer en prisinfo-rad fra databasen til en DTO.
 *
 * Tilskuddsbeløp lagres separat og må sendes inn som [belop].
 *
 * @receiver Prisinfo-raden som skal konverteres.
 * @param belop Priskomponentene som hører til prisinfoen.
 * @return Prisinformasjonen som DTO.
 * @throws IllegalStateException hvis subtypen er ukjent eller anskaffelsesprisen mangler.
 */
internal fun PrisinfoDbo.toPrisinformasjonDto(belop: List<Priskomponent>): PrisinformasjonDto = when (prisinfoJsonSubtype) {
    ANSKAFFELSE_SUB_TYPE -> Anskaffelse(
        this.anskaffelsePris
            ?: throw IllegalStateException("Anskaffelsepris kan ikke være null"),
        begrunnelse = this.begrunnelse,
    )

    TILSKUDD_SUB_TYPE -> Tilskudd(
        tilleggsopplysninger = this.tilleggsopplysninger,
        begrunnelse = this.begrunnelse,
        tilskudd = belop
            .map {
                TilskuddInfo(
                    type = it.type,
                    pris = it.pris,
                )
            }.sortedBy { it.type.sortOrder },
    )

    INGENKOSTNADER_SUB_TYPE -> IngenKostnader(
        tilleggsopplysninger = this.tilleggsopplysninger.orEmpty(),
        begrunnelse = this.begrunnelse.orEmpty(),
    )

    else -> throw IllegalStateException("Ukjent prisinfoJsonSubtype: ${this.prisinfoJsonSubtype}")
}

/**
 * Konverterer liste av tilskuddskomponenter fra DTO til dbo.
 *
 * Brukes internt for å lagre tilskuddsinformasjon i `prisinfo_belop`-tabellen.
 *
 * @return Sett av `Priskomponent`
 */
internal fun Tilskudd.toPriskomponentSet(): Set<Priskomponent> = this.tilskudd
    .map {
        Priskomponent(
            type = it.type,
            pris = it.pris,
        )
    }.toSet()

/**
 * Konverterer prisinformasjon fra DTO til database-format (DBO).
 *
 * Håndterer tre typer prisinfo:
 * - **Anskaffelse:** Lagrer `anskaffelsePris`
 * - **Tilskudd:** Lagrer `tilleggsopplysninger` (beløpene lagres separat via `lagrePrisinfoBelop`)
 * - **IngenKostnader:** Lagrer tilleggsopplysninger
 *
 * @return [PrisinfoDbo]
 */
internal fun PrisinformasjonDto.toPrisinfoDbo(
    prisinfoId: UUID,
    gjennomforingId: UUID,
    status: PrisinfoDbo.TotrinnskontrollStatus = PrisinfoDbo.TotrinnskontrollStatus.KLADD_UTKAST,
    begrunnelse: String? = null,
): PrisinfoDbo = when (this) {
    is Anskaffelse -> PrisinfoDbo(
        id = prisinfoId,
        gjennomforingId = gjennomforingId,
        status = status,
        begrunnelse = begrunnelse,
        prisinfoJsonSubtype = ANSKAFFELSE_SUB_TYPE,
        anskaffelsePris = this.pris,
    )

    is Tilskudd -> PrisinfoDbo(
        id = prisinfoId,
        gjennomforingId = gjennomforingId,
        status = status,
        begrunnelse = begrunnelse,
        prisinfoJsonSubtype = TILSKUDD_SUB_TYPE,
        tilleggsopplysninger = this.tilleggsopplysninger,
    )

    is IngenKostnader -> PrisinfoDbo(
        id = prisinfoId,
        gjennomforingId = gjennomforingId,
        status = status,
        begrunnelse = begrunnelse,
        prisinfoJsonSubtype = INGENKOSTNADER_SUB_TYPE,
        tilleggsopplysninger = this.tilleggsopplysninger,
    )
}
