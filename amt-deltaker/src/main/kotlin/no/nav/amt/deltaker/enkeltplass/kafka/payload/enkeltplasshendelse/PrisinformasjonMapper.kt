package no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse

import no.nav.amt.lib.models.deltaker.PrisinformasjonDto

/**
 * Konverterer hendelsens prisinnhold og behandlingsbegrunnelse til intern DTO uten å validere.
 * Tilskudd sorteres etter type; IngenKostnader får tom begrunnelse når den mangler.
 *
 * @receiver Prisinnholdet fra enkeltplasshendelsen.
 * @param begrunnelse Behandlingsbegrunnelsen som skal følge prisen, eller `null` hvis den mangler.
 * @return Intern prisinformasjon med hendelsens verdier og oppgitt begrunnelse.
 */
internal fun Prisinformasjon.toDto(begrunnelse: String?): PrisinformasjonDto = when (this) {
    is Prisinformasjon.Anskaffelse -> PrisinformasjonDto.Anskaffelse(pris = pris, begrunnelse = begrunnelse)
    is Prisinformasjon.Tilskudd -> PrisinformasjonDto.Tilskudd(
        tilskudd = tilskudd
            .map { (type, pris) -> PrisinformasjonDto.Tilskudd.TilskuddInfo(type = type, pris = pris) }
            .sortedBy { it.type.sortOrder },
        tilleggsopplysninger = tilleggsopplysninger,
        begrunnelse = begrunnelse,
    )

    is Prisinformasjon.IngenKostnader -> PrisinformasjonDto.IngenKostnader(
        tilleggsopplysninger = tilleggsopplysninger,
        begrunnelse = begrunnelse.orEmpty(),
    )
}

/**
 * Returnerer om prisinnholdet er gyldig. Bekreftet Arena-import tillater en tom tilskuddsliste
 * for tilskudd etter søknad uten fastsatte beløp; oppgitte beløp valideres som vanlig.
 *
 * @receiver Prisinformasjonen som skal valideres.
 * @param erBekreftetArenaImport Om kalleren har bekreftet at hendelsen gjelder systemimport fra Arena.
 * @return `true` hvis innholdet oppfyller vanlig validering eller unntaket for tom tilskuddsliste.
 */
internal fun PrisinformasjonDto.erGyldigForHendelse(erBekreftetArenaImport: Boolean): Boolean = (
    erBekreftetArenaImport &&
        this is PrisinformasjonDto.Tilskudd &&
        tilskudd.isEmpty()
) || validate().isEmpty()
