package no.nav.amt.deltaker.kafka.payload

import no.nav.amt.lib.models.deltaker.DeltakerHistorikk
import no.nav.amt.lib.models.kafka.SisteEndring
import java.time.LocalDateTime
import java.util.UUID

/**
 * Mapper deltakerhistorikk til siste endring i deltakerens Kafka-payload uten databaseoppslag.
 */
internal object DeltakerSisteEndringMapper {
    /**
     * Henter ansatt og enhet fra første vedtak eller deltakerendring i historikkens rekkefølge.
     *
     * Historikken sorteres ikke her, og andre historikktyper ignoreres. Tidsstempelet hentes
     * fra deltakeren, ikke fra den valgte historikkoppføringen.
     *
     * @param historikk deltakerens historikk i ønsket prioritetsrekkefølge, normalt nyeste først
     * @param sistEndret deltakerens sist endret-tidspunkt, som brukes som tidsstempel i metadataene
     * @return endringsmetadata, eller `null` hvis historikken mangler vedtak og deltakerendringer
     */
    fun build(
        historikk: List<DeltakerHistorikk>,
        sistEndret: LocalDateTime,
    ): SisteEndring? = historikk.getSisteEndring()?.let { sisteEndring ->
        SisteEndring(
            utfortAvNavAnsattId = sisteEndring.getSistEndretAv(),
            navEnhetId = sisteEndring.getSistEndretAvEnhet(),
            timestamp = sistEndret,
        )
    }

    private fun DeltakerHistorikk.getSistEndretAv(): UUID = when (this) {
        is DeltakerHistorikk.Vedtak -> vedtak.sistEndretAv

        is DeltakerHistorikk.Endring -> endring.endretAv

        is DeltakerHistorikk.EndringFraTiltakskoordinator -> endringFraTiltakskoordinator.endretAv

        is DeltakerHistorikk.InnsokPaaFellesOppstart -> data.innsoktAv

        is DeltakerHistorikk.EnkeltplassOkonomiGodkjent -> okonomiGodkjent.sistEndretAvNavAnsattId

        is DeltakerHistorikk.Forslag,
        is DeltakerHistorikk.EndringFraArrangor,
        is DeltakerHistorikk.ImportertFraArena,
        is DeltakerHistorikk.VurderingFraArrangor,
        -> throw IllegalStateException("Siste endring kan ikke være et forslag eller endring fra arrangør")
    }

    private fun DeltakerHistorikk.getSistEndretAvEnhet(): UUID? = when (this) {
        is DeltakerHistorikk.Vedtak -> vedtak.sistEndretAvEnhet

        is DeltakerHistorikk.Endring -> endring.endretAvEnhet

        is DeltakerHistorikk.InnsokPaaFellesOppstart -> data.innsoktAvEnhet

        is DeltakerHistorikk.EnkeltplassOkonomiGodkjent -> okonomiGodkjent.sistEndretAvNavEnhetId

        is DeltakerHistorikk.EndringFraTiltakskoordinator -> null

        is DeltakerHistorikk.Forslag,
        is DeltakerHistorikk.EndringFraArrangor,
        is DeltakerHistorikk.ImportertFraArena,
        is DeltakerHistorikk.VurderingFraArrangor,
        -> throw IllegalStateException("Siste endring kan ikke være et forslag eller endring fra arrangør")
    }

    private fun List<DeltakerHistorikk>.getSisteEndring() = this.firstOrNull {
        it is DeltakerHistorikk.Vedtak || it is DeltakerHistorikk.Endring
    }
}
