package no.nav.amt.deltaker.tiltaksarrangor.forslag

import kotliquery.Row
import kotliquery.queryOf
import no.nav.amt.deltaker.utils.prefixColumn
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.amt.lib.utils.database.Database
import no.nav.amt.lib.utils.objectMapper
import no.nav.amt.lib.utils.toPGObject
import tools.jackson.module.kotlin.readValue
import java.util.UUID

class ForslagRepository {
    fun getForDeltaker(deltakerId: UUID): List<ForslagFraTiltaksarrangor> {
        val sql =
            """
            SELECT 
                f.id AS "f.id",
                f.deltaker_id AS "f.deltaker_id",
                f.arrangoransatt_id AS "f.arrangoransatt_id",
                f.opprettet AS "f.opprettet",
                f.begrunnelse AS "f.begrunnelse",
                f.endring AS "f.endring",
                f.status AS "f.status"
            FROM forslag f 
            WHERE f.deltaker_id = :deltaker_id
            """.trimIndent()

        return Database.query { session ->
            session.run(
                queryOf(
                    sql,
                    mapOf("deltaker_id" to deltakerId),
                ).map(::rowMapper).asList,
            )
        }
    }

    fun getOrThrow(id: UUID): ForslagFraTiltaksarrangor {
        val sql =
            """
            SELECT 
                f.id AS "f.id",
                f.deltaker_id AS "f.deltaker_id",
                f.arrangoransatt_id AS "f.arrangoransatt_id",
                f.opprettet AS "f.opprettet",
                f.begrunnelse AS "f.begrunnelse",
                f.endring AS "f.endring",
                f.status AS "f.status"
            FROM forslag f 
            WHERE f.id = :id
            """.trimIndent()

        return Database.query { session ->
            session.run(
                queryOf(
                    sql,
                    mapOf("id" to id),
                ).map(::rowMapper).asSingle,
            ) ?: throw NoSuchElementException("Ingen forslag med id $id")
        }
    }

    /**
     * Setter inn forslaget. Ved ID-konflikt oppdateres raden bare hvis forslaget ikke har status
     * [ForslagFraTiltaksarrangor.Status.VenterPaSvar].
     *
     * BFF-en genererer en ny UUID når et forslag opprettes. Et innkommende ventende forslag med en
     * ID som allerede finnes, behandles derfor som en duplikatlevering, ikke som en korrigering.
     * Forslag med andre statuser oppdaterer raden med samme ID.
     *
     * @return `true` hvis en rad ble satt inn eller oppdatert, ellers `false` hvis en ID-konflikt
     * gjorde at forslaget ble ignorert.
     */
    fun upsert(forslag: ForslagFraTiltaksarrangor): Boolean {
        val sql =
            """
            INSERT INTO forslag (
                id, 
                deltaker_id, 
                arrangoransatt_id, 
                opprettet, 
                begrunnelse, 
                endring,  
                status
            )
            VALUES (
                :id,
                :deltaker_id,
                :arrangoransatt_id,
                :opprettet,
                :begrunnelse,
                :endring,
                :status
            )
            ON CONFLICT (id) DO UPDATE SET
                deltaker_id     	= EXCLUDED.deltaker_id,
                arrangoransatt_id	= EXCLUDED.arrangoransatt_id,
                opprettet 			= EXCLUDED.opprettet,
                begrunnelse			= EXCLUDED.begrunnelse,
                endring				= EXCLUDED.endring,
                status              = EXCLUDED.status,
                modified_at         = CURRENT_TIMESTAMP
            WHERE
               EXCLUDED.status ->> 'type' <> 'VenterPaSvar'      
            """.trimIndent()

        val params = mapOf(
            "id" to forslag.id,
            "deltaker_id" to forslag.deltakerId,
            "arrangoransatt_id" to forslag.opprettetAvArrangorAnsattId,
            "opprettet" to forslag.opprettet,
            "begrunnelse" to forslag.begrunnelse,
            "endring" to objectMapper.toPGObject(forslag.endring),
            "status" to objectMapper.toPGObject(forslag.status),
        )

        return Database.query { session -> session.update(queryOf(sql, params)) } > 0
    }

    fun delete(id: UUID) = Database.query { session ->
        session.update(
            queryOf(
                "DELETE FROM forslag WHERE id = :id",
                mapOf("id" to id),
            ),
        )
    }

    fun deleteForDeltaker(deltakerId: UUID) = Database.query { session ->
        session.update(
            queryOf(
                "DELETE FROM forslag WHERE deltaker_id = :deltaker_id",
                mapOf("deltaker_id" to deltakerId),
            ),
        )
    }

    fun kanLagres(deltakerId: UUID): Boolean = Database.query { session ->
        session.run(
            queryOf(
                "SELECT id FROM deltaker WHERE id = :id",
                mapOf("id" to deltakerId),
            ).map { row -> row.uuid("id") }.asSingle,
        ) != null
    }

    companion object {
        private val col = prefixColumn("f")

        fun rowMapper(row: Row): ForslagFraTiltaksarrangor = ForslagFraTiltaksarrangor(
            id = row.uuid(col("id")),
            deltakerId = row.uuid(col("deltaker_id")),
            opprettetAvArrangorAnsattId = row.uuid(col("arrangoransatt_id")),
            opprettet = row.localDateTime(col("opprettet")),
            begrunnelse = row.stringOrNull(col("begrunnelse")),
            endring = objectMapper.readValue(row.string(col("endring"))),
            status = objectMapper.readValue(row.string(col("status"))),
        )
    }
}
