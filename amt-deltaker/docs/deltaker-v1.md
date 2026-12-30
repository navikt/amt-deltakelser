# Kafka-topicet `amt.deltaker-v1`

## Innhold

1. [Beskrivelse](#beskrivelse)
2. [Meldinger](#meldinger)
3. [Skjema](#skjema)

## Beskrivelse

`amt-deltaker` (Komet) publiserer øyeblikksbilder av tiltaksdeltakelser på `amt.deltaker-v1`.
Arena leser topicet for å oppdatere tabellen `TILTAKDELTAKER`.

Oppdateringer publiseres kun for tiltakstyper Komet er master for. Deltakelser med status `KLADD` eller deltakelser med 
tiltakskode `TILRETTELAGT_ARBEID_ORDINAER` publiseres ikke.

Koden som kaller `produce()`, kan velge å hoppe over publisering til `amt.deltaker-v1` ved å sette `publiserTilDeltakerV1`
til `false`.

Se [DeltakerProducerService](../src/main/kotlin/no/nav/amt/deltaker/kafka/DeltakerProducerService.kt)
for publiseringsregler i Komet.

Topicet kan inneholde deltakere med **adressebeskyttelse** (kode 6 eller 7) eller skjerming (egen ansatt).

Ved sletting publiseres som standard tombstone til `amt.deltaker-v1`.
Koden som kaller `tombstone()`, kan hoppe over publisering ved å sette `publiserTilDeltakerV1` til `false`.
En tombstone-melding har deltaker-ID som meldingsnøkkel og `null` som meldingsverdi.

Topicet har ingen tidsbasert sletting, men Kafka kan fjerne eldre meldinger med samme meldingsnøkkel (compaction).
Topicet gir derfor ikke en fullstendig endringshistorikk.
Slettede deltakelser kan forsvinne fra topicet etter compaction.

## Meldinger

### Key

Meldingsnøkkel er deltaker-ID på UUID-format og har samme verdi som feltet `id` i meldinger med verdi.

### Eksempel med fiktiv personident

```json
{
  "id": "bd3b6087-2029-481b-bcf0-e37354c00286",
  "gjennomforingId": "1487f7fe-156c-41d7-8d90-bf108dd1b4d2",
  "personIdent": "00000000000",
  "startDato": "2026-02-25",
  "sluttDato": "2026-05-20",
  "status": {
    "type": "HAR_SLUTTET",
    "statusTekst": "Har sluttet",
    "aarsak": "FATT_JOBB",
    "aarsakTekst": "Fått jobb",
    "opprettetDato": "2026-05-20T11:47:48.254204"
  },
  "registrertDato": "2026-01-27T16:13:39",
  "dagerPerUke": 3,
  "prosentStilling": 50,
  "endretDato": "2026-05-20T11:47:48.254204",
  "kilde": "KOMET",
  "innhold": {
    "innhold": [
      {
        "tekst": "Karriereveiledning",
        "innholdskode": "karriereveiledning"
      }
    ],
    "ledetekst": "Arbeidsforberedende trening er et tilbud for deg som først ønsker å jobbe i et tilrettelagt arbeidsmiljø."
  },
  "deltakelsesmengder": [
    {
      "deltakelsesprosent": 50,
      "dagerPerUke": 3,
      "gyldigFra": "2026-02-25",
      "opprettet": "2026-01-27T16:13:39"
    }
  ]
}
```

### Deltaker

| Felt                 | Format         | Beskrivelse                                                                                                                                                                                                                              |
|----------------------|----------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `id`                 | `uuid`         | ID for deltakelsen. Samme verdi som meldingsnøkkel.                                                                                                                                                                                      |
| `gjennomforingId`    | `uuid`         | ID for tiltaksgjennomføringen fra [Mulighetsrommet](https://github.com/navikt/mulighetsrommet).                                                                                                                                          |
| `personIdent`        | `string`       | Gjeldende personident. Eldre Arena-data kan inneholde NPID eller aktør-ID når folkeregisteridenten mangler.                                                                                                                              |
| `startDato`          | `date\|null`   | Startdato for deltakelsen.                                                                                                                                                                                                               |
| `sluttDato`          | `date\|null`   | Sluttdato for deltakelsen.                                                                                                                                                                                                               |
| `status`             | `object`       | Gjeldende [status](#status) for deltakelsen.                                                                                                                                                                                             |
| `registrertDato`     | `datetime`     | Innsøkingsdato fra importert Arena-historikk med klokkeslett 00:00. Hvis dato mangler, benyttes tidspunkt for første innsøk på tiltak med felles oppstart. Hvis også denne mangler, benyttes tidspunkt for opprettelse av første vedtak. |
| `dagerPerUke`        | `number\|null` | Antall dager i uka deltakeren deltar på tiltaket. Verdien kan være et desimaltall.                                                                                                                                                       |
| `prosentStilling`    | `number\|null` | Deltakerens gjeldende deltakelsesprosent. Verdien kan være et desimaltall.                                                                                                                                                               |
| `endretDato`         | `datetime`     | Det seneste av to tidspunkter: når deltakelsen sist ble endret, og når den gjeldende statusen ble opprettet.                                                                                                                             |
| `kilde`              | `string\|null` | Systemet hvor deltakelsen ble opprettet: KOMET for Komet, ARENA eller `null` for Arena.                                                                                                                                                  |
| `innhold`            | `object\|null` | Strukturert [deltakelsesinnhold](#deltakelsesinnhold).                                                                                                                                                                                   |
| `deltakelsesmengder` | `array`        | Liste med [periodiserte deltakelsesmengder](#deltakelsesmengde). For deltakelser med startdato avgrenses listen til deltakelsesperioden. Listen er tom for tiltakstyper uten deltakelsesmengde. Feltet kan mangle i eldre meldinger.     |

`date` inneholder kun dato, f.eks. 2026-02-25. `datetime` inneholder dato og klokkeslett, f.eks.
2026-05-20T11:47:48.254204 uten tidssone eller UTC-offset.

#### Status

| Felt            | Format         | Beskrivelse                                                                            |
|-----------------|----------------|----------------------------------------------------------------------------------------|
| `type`          | `string`       | Statuskode. Se [statusmodellene](#skjema). Status `KLADD` publiseres ikke til topicet. |
| `statusTekst`   | `string`       | Statustekst for visning.                                                               |
| `aarsak`        | `string\|null` | Årsakskode når status har årsak. Se [statusmodellene](#skjema).                        |
| `aarsakTekst`   | `string\|null` | Tekst for visning av årsak.                                                            |
| `opprettetDato` | `datetime`     | Tidspunkt for opprettelse av status.                                                   |

Tiltakstype avgjør statuser som brukes.
`FULLFORT` og `AVBRUTT` brukes normalt for tiltak med felles oppstart.
`HAR_SLUTTET` brukes for tiltak med løpende oppstart.
Se [dokumentasjonen om deltakerstatuser i Confluence](https://confluence.adeo.no/pages/viewpage.action?pageId=573710206).

#### Deltakelsesinnhold

| Felt        | Format         | Beskrivelse                                                                                                                                                                                                                                                 |
|-------------|----------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `ledetekst` | `string\|null` | Generell informasjon om tiltakstypen fra Mulighetsrommet.                                                                                                                                                                                                   |
| `innhold`   | `array`        | Liste over valgte innholdselementer i opprinnelig rekkefølge. Hvert element har to tekstfelt: `tekst` og `innholdskode`. For fritekstelementer inneholder `tekst` standardteksten (for eksempel `Annet`), ikke det deltakeren eller veilederen har skrevet. |

#### Deltakelsesmengde

| Felt                 | Format         | Beskrivelse                                       |
|----------------------|----------------|---------------------------------------------------|
| `deltakelsesprosent` | `number\|null` | Deltakelsesprosenten for perioden som starter på `gyldigFra`. |
| `dagerPerUke`        | `number\|null` | Antall dager i uka deltakeren deltar på tiltaket. |
| `gyldigFra`          | `date`         | Startdato for deltakelsesmengde.                  |
| `opprettet`          | `datetime`     | Tidspunkt for opprettelse av endringen.           |

Se [dokumentasjonen om deltakelsesmengder](deltakelsesmengder.md) for hvordan de periodiseres.

## Skjema

Se [DeltakerV1Dto](../src/main/kotlin/no/nav/amt/deltaker/kafka/payload/DeltakerV1Dto.kt)
for meldingsskjemaet og
[DeltakerStatus](../../amt-lib/models/src/main/kotlin/no/nav/amt/lib/models/deltaker/DeltakerStatus.kt)
for status- og årsakskodene.
