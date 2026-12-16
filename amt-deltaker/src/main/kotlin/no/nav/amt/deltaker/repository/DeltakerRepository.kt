package no.nav.amt.deltaker.repository

import kotliquery.Row
import kotliquery.queryOf
import no.nav.amt.deltaker.enkeltplass.EnkeltplassDeltakerUpdateDbo
import no.nav.amt.deltaker.model.Deltaker
import no.nav.amt.deltaker.model.IKKE_AVSLUTTENDE_STATUSER
import no.nav.amt.deltaker.model.Vedtaksinformasjon
import no.nav.amt.deltaker.repository.DbUtils.nullWhenNearNow
import no.nav.amt.deltaker.repository.DbUtils.sqlPlaceholders
import no.nav.amt.deltaker.repository.dbo.DeltakerKladdUpsertDbo
import no.nav.amt.lib.models.deltaker.DeltakerStatus
import no.nav.amt.lib.models.deltaker.Innsatsgruppe
import no.nav.amt.lib.models.deltaker.Kilde
import no.nav.amt.lib.models.deltakerliste.GjennomforingStatusType
import no.nav.amt.lib.models.deltakerliste.GjennomforingType
import no.nav.amt.lib.models.deltakerliste.tiltakstype.Tiltakskode
import no.nav.amt.lib.models.person.NavBruker
import no.nav.amt.lib.models.person.address.Adressebeskyttelse
import no.nav.amt.lib.utils.database.Database
import no.nav.amt.lib.utils.objectMapper
import no.nav.amt.lib.utils.toPGObject
import org.slf4j.LoggerFactory
import tools.jackson.module.kotlin.readValue
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

internal const val DELTAKER_STATUS_UPDATE_BATCH_SIZE = 500

class DeltakerRepository {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Henter ID-ene til deltakere med aktiv KLADD-status som ble endret før [sistEndret].
     *
     * Resultatet brukes som kandidater for sletting av utdaterte kladder.
     */
    fun getUtdaterteKladder(sistEndret: LocalDateTime): Set<UUID> = Database.query { session ->
        val aktiveKladdIder = session
            .run(
                queryOf(
                    """
                    SELECT deltaker_id
                    FROM deltaker_status
                    WHERE
                        deltaker_id IS NOT NULL
                        AND gyldig_til IS NULL
                        AND gyldig_fra <= CURRENT_TIMESTAMP
                        AND type = ?
                """,
                    DeltakerStatus.Type.KLADD.name,
                ).map { it.uuid("deltaker_id") }.asList,
            ).toSet()

        if (aktiveKladdIder.isEmpty()) return@query emptySet()

        session
            .run(
                queryOf(
                    """
                    SELECT id
                    FROM deltaker
                    WHERE 
                        modified_at < :sist_endret
                        AND id = ANY(:aktive_kladd_ider)
                """,
                    mapOf(
                        "sist_endret" to sistEndret,
                        "aktive_kladd_ider" to aktiveKladdIder.toTypedArray(),
                    ),
                ).map { it.uuid("id") }.asList,
            ).toSet()
    }

    fun getKladdForDeltakerliste(
        gjennomforingId: UUID,
        personident: String,
    ): Deltaker? {
        val sql = buildDeltakerSql(
            "getKladdForDeltakerliste",
            """
            d.gjennomforing_id = :gjennomforing_id
            AND nb.personident = :personident
            AND ds.type = :status_type
            """.trimIndent(),
            orderBy = "ds.gyldig_fra DESC, ds.created_at DESC",
            limit = 1,
        )

        return Database.query { session ->
            session.run(
                queryOf(
                    sql,
                    mapOf(
                        "gjennomforing_id" to gjennomforingId,
                        "personident" to personident,
                        "status_type" to DeltakerStatus.Type.KLADD.name,
                    ),
                ).map(::deltakerRowMapper).asSingle,
            )
        }
    }

    fun getKladderForDeltakerliste(gjennomforingId: UUID): List<Deltaker> {
        val sql = buildDeltakerSql(
            "getKladderForDeltakerliste",
            """
            d.gjennomforing_id = ?
            AND ds.type = 'KLADD'
            """.trimIndent(),
            limit = null,
        )

        return Database.query { session ->
            session.run(
                queryOf(
                    sql,
                    gjennomforingId,
                ).map(::deltakerRowMapper).asList,
            )
        }
    }

    fun getEnkeltplassKladd(
        personident: String,
        tiltakskode: Tiltakskode,
    ): Deltaker? {
        val sql = buildDeltakerSql(
            "getEnkeltplassKladd",
            """
            nb.personident = :personident
            AND t.tiltakskode = :tiltakskode
            AND ds.type = :status_type
            AND dl.gjennomforingstype = :gjennomforingstype
            """.trimIndent(),
            orderBy = "ds.gyldig_fra DESC, ds.created_at DESC",
            limit = 1,
        )

        return Database.query { session ->
            session.run(
                queryOf(
                    sql,
                    mapOf(
                        "personident" to personident,
                        "tiltakskode" to tiltakskode.name,
                        "status_type" to DeltakerStatus.Type.KLADD.name,
                        "gjennomforingstype" to GjennomforingType.Enkeltplass.name,
                    ),
                ).map(::deltakerRowMapper).asSingle,
            )
        }
    }

    fun getAntallDeltakereForDeltakerliste(gjennomforingId: UUID): Int = Database.query { session ->
        session.run(
            queryOf(
                "SELECT COUNT(*) FROM deltaker WHERE gjennomforing_id = :gjennomforing_id",
                mapOf("gjennomforing_id" to gjennomforingId),
            ).map { it.int(1) }.asSingle,
        ) ?: 0
    }

    fun getPersonidentForDeltaker(deltakerId: UUID): String = Database.query { session ->
        val sql =
            """
            select nb.personident as personident
            from deltaker d
            join nav_bruker nb on d.person_id = nb.person_id
            where d.id = :deltaker_id
            """.trimIndent()
        session.run(
            queryOf(
                sql,
                mapOf("deltaker_id" to deltakerId),
            ).map { it.string("personident") }.asSingle,
        ) ?: throw NoSuchElementException("Ingen deltaker med id $deltakerId")
    }

    fun getPersonidentForForslag(forslagId: UUID): String = Database.query { session ->
        val sql =
            """
            select nb.personident as personident
            from forslag f
            join deltaker d on f.deltaker_id = d.id
            join nav_bruker nb on d.person_id = nb.person_id
            where f.id = :forslag_id
            """.trimIndent()
        session.run(
            queryOf(
                sql,
                mapOf("forslag_id" to forslagId),
            ).map { it.string("personident") }.asSingle,
        ) ?: throw NoSuchElementException("Ingen forslag med id $forslagId")
    }

    fun upsert(deltaker: Deltaker) {
        val sql =
            """
            INSERT INTO deltaker (
                id, 
                person_id, 
                gjennomforing_id, 
                startdato, 
                sluttdato, 
                dager_per_uke, 
                deltakelsesprosent, 
                bakgrunnsinformasjon, 
                innhold, 
                kilde, 
                er_manuelt_delt_med_arrangor,
                modified_at
            )
            VALUES (
                :id, 
                :person_id, 
                :gjennomforing_id, 
                :startdato, 
                :sluttdato, 
                :dagerPerUke, 
                :deltakelsesprosent, 
                :bakgrunnsinformasjon, 
                :innhold, 
                :kilde,
                :er_manuelt_delt_med_arrangor,
                COALESCE(:modified_at, CURRENT_TIMESTAMP)
            )
            ON CONFLICT (id) DO UPDATE SET 
                person_id            = EXCLUDED.person_id,
                startdato            = EXCLUDED.startdato,
                sluttdato            = EXCLUDED.sluttdato,
                dager_per_uke        = EXCLUDED.dager_per_uke,
                deltakelsesprosent   = EXCLUDED.deltakelsesprosent,
                bakgrunnsinformasjon = EXCLUDED.bakgrunnsinformasjon,
                innhold              = EXCLUDED.innhold,
                kilde                = EXCLUDED.kilde,
                er_manuelt_delt_med_arrangor = EXCLUDED.er_manuelt_delt_med_arrangor,
                modified_at          = EXCLUDED.modified_at
            """.trimIndent()

        val parameters = mapOf(
            "id" to deltaker.id,
            "person_id" to deltaker.navBruker.personId,
            "gjennomforing_id" to deltaker.gjennomforing.id,
            "startdato" to deltaker.startdato,
            "sluttdato" to deltaker.sluttdato,
            "dagerPerUke" to deltaker.dagerPerUke,
            "deltakelsesprosent" to deltaker.deltakelsesprosent,
            "bakgrunnsinformasjon" to deltaker.bakgrunnsinformasjon,
            "innhold" to deltaker.deltakelsesinnhold?.let { objectMapper.toPGObject(it) },
            "kilde" to deltaker.kilde.name,
            "er_manuelt_delt_med_arrangor" to deltaker.erManueltDeltMedArrangor,
            "modified_at" to nullWhenNearNow(deltaker.sistEndret),
        )

        Database.query { session ->
            session.update(queryOf(sql, parameters))
        }
        log.info("Opprettet/oppdaterte deltaker med id ${deltaker.id}")
    }

    fun upsertKladd(deltaker: DeltakerKladdUpsertDbo) {
        val sql =
            """
            INSERT INTO deltaker (
                id, 
                person_id, 
                gjennomforing_id, 
                dager_per_uke, 
                deltakelsesprosent, 
                bakgrunnsinformasjon, 
                innhold, 
                kilde, 
                er_manuelt_delt_med_arrangor
            )
            VALUES (
                :id, 
                :person_id, 
                :gjennomforing_id,
                :dager_per_uke, 
                :deltakelsesprosent, 
                :bakgrunnsinformasjon, 
                :innhold, 
                :kilde, 
                :er_manuelt_delt_med_arrangor
            )
            ON CONFLICT (id) DO UPDATE SET 
                dager_per_uke        = :dager_per_uke,
                deltakelsesprosent   = :deltakelsesprosent,
                bakgrunnsinformasjon = :bakgrunnsinformasjon,
                innhold              = :innhold,
                kilde                = :kilde,
                modified_at          = CURRENT_TIMESTAMP,
                er_manuelt_delt_med_arrangor = :er_manuelt_delt_med_arrangor
            """.trimIndent()

        val parameters = mapOf(
            "id" to deltaker.id,
            "person_id" to deltaker.navBrukerId,
            "gjennomforing_id" to deltaker.gjennomforingId,
            "dager_per_uke" to deltaker.dagerPerUke,
            "deltakelsesprosent" to deltaker.deltakelsesprosent,
            "bakgrunnsinformasjon" to deltaker.bakgrunnsinformasjon,
            "innhold" to deltaker.deltakelsesinnhold?.let { objectMapper.toPGObject(it) },
            "kilde" to deltaker.kilde.name,
            "er_manuelt_delt_med_arrangor" to deltaker.erManueltDeltMedArrangor,
        )

        Database.query { session -> session.update(queryOf(sql, parameters)) }
        log.info("Opprettet/oppdaterte deltaker kladd med id ${deltaker.id}")
    }

    fun updateEnkeltplass(deltaker: EnkeltplassDeltakerUpdateDbo) {
        val sql =
            """
            UPDATE deltaker
            SET startdato            = :startdato,
                sluttdato            = :sluttdato,
                dager_per_uke        = :dagerPerUke,
                innhold              = :innhold,
                modified_at          = CURRENT_TIMESTAMP
            WHERE id = :id
            """.trimIndent()

        val parameters = mapOf(
            "id" to deltaker.id,
            "startdato" to deltaker.startdato,
            "sluttdato" to deltaker.sluttdato,
            "dagerPerUke" to deltaker.dagerPerUke,
            "innhold" to deltaker.deltakelsesinnhold?.let { objectMapper.toPGObject(it) },
        )

        Database.query { session -> session.update(queryOf(sql, parameters)) }
        log.info("Oppdaterte kladd deltaker med id ${deltaker.id}")
    }

    /*
        Bruk DeltakerService.get for å få riktig arrangør underenhet/hovedenhet
        for alle visningsformål
     */
    fun get(id: UUID): Deltaker? = Database.query { session ->
        session.run(
            queryOf(
                buildDeltakerSql(
                    methodName = "get",
                    whereClause = "d.id = :id",
                    orderBy = "ds.gyldig_fra DESC, ds.created_at DESC",
                    limit = 1,
                ),
                mapOf("id" to id),
            ).map(::deltakerRowMapper).asSingle,
        )
    }

    fun getEnkeltplassdeltakerOrThrow(gjennomforingId: UUID): Deltaker = Database.query { session ->
        session.run(
            queryOf(
                buildDeltakerSql(
                    methodName = "getEnkeltplassdeltakerOrThrow",
                    whereClause = "d.gjennomforing_id = :gjennomforing_id AND dl.gjennomforingstype = 'Enkeltplass'",
                    limit = 1,
                ),
                mapOf("gjennomforing_id" to gjennomforingId),
            ).map(::deltakerRowMapper).asSingle,
        ) ?: throw NoSuchElementException("Ingen enkeltplassdeltaker for deltakerliste $gjennomforingId")
    }

    /*
        Returnerer deltakere med arrangør som er koblet til deltakerliste.
        Brukes kun direkte for visning av deltakelser for tiltakskoordinator, hvor
        arrangør på underordnet/overordnet enhet ikke har betydning
     */
    fun getMany(deltakerIder: Set<UUID>): List<Deltaker> {
        if (deltakerIder.isEmpty()) return emptyList()

        return Database.query { session ->
            session.run(
                queryOf(
                    buildDeltakerSql(
                        methodName = "getMany",
                        whereClause = "d.id IN (${sqlPlaceholders(deltakerIder.size)})",
                        limit = deltakerIder.size,
                    ),
                    *deltakerIder.toTypedArray(),
                ).map(::deltakerRowMapper).asList,
            )
        }
    }

    /*
      Bruk DeltakerService.getFlereForPerson for å få riktig arrangør underenhet/hovedenhet
      for alle visningsformål
     */
    fun getFlereForPerson(personIdent: String): List<Deltaker> = Database.query { session ->
        session.run(
            queryOf(
                buildDeltakerSql("getFlereForPerson", "nb.personident = :personident"),
                mapOf("personident" to personIdent),
            ).map(::deltakerRowMapper).asList,
        )
    }

    fun getFlereForPerson(
        personIdent: String,
        gjennomforingId: UUID,
    ): List<Deltaker> = Database.query { session ->
        session.run(
            queryOf(
                buildDeltakerSql(
                    "getFlereForPersonDeltakerliste",
                    "nb.personident = :personident AND d.gjennomforing_id = :gjennomforing_id",
                ),
                mapOf(
                    "personident" to personIdent,
                    "gjennomforing_id" to gjennomforingId,
                ),
            ).map(::deltakerRowMapper).asList,
        )
    }

    /**
     * Spisset variant for låse-sjekken i [no.nav.amt.deltaker.veileder.DeltakerLaaseService].
     *
     * Bygger IKKE en full [Deltaker] — henter kun de feltene som faktisk brukes i låse-logikken
     * (id, personident, status-type, status-gyldigFra, vedtak.fattet, innsøktDato fra arena).
     * Unngår dermed tunge JOIN-er til `deltakerliste`, `tiltakstype`, `arrangor` og hele
     * `nav_bruker`-modellen som [buildDeltakerSql] gjør.
     *
     * Ett kall henter låsedata for alle [personIdenter] i [gjennomforingId].
     *
     * @return Map fra personident til alle deltakelser i deltakerlisten for den personen.
     */
    fun getDeltakelserForLaaseSjekk(
        personIdenter: Set<String>,
        gjennomforingId: UUID,
    ): Map<String, List<DeltakelseLaaseInfo>> {
        if (personIdenter.isEmpty()) return emptyMap()

        val sql =
            """
            SELECT
                d.id AS id,
                nb.personident AS personident,
                ds.type AS status_type,
                ds.gyldig_fra AS status_gyldig_fra,
                v.fattet AS vedtak_fattet,
                (ifa.deltaker_ved_import->>'innsoktDato')::date AS innsoekt_dato_arena
            FROM 
                deltaker d
                JOIN nav_bruker nb ON d.person_id = nb.person_id
                JOIN deltaker_status ds ON
                    d.id = ds.deltaker_id
                    AND ds.gyldig_til IS NULL
                    AND ds.gyldig_fra <= CURRENT_TIMESTAMP
                LEFT JOIN vedtak v ON
                    d.id = v.deltaker_id
                    AND v.gyldig_til IS NULL
                LEFT JOIN importert_fra_arena ifa ON ifa.deltaker_id = d.id
            WHERE 
                nb.personident = ANY(:personidenter)
                AND d.gjennomforing_id = :gjennomforing_id
            """.trimIndent()

        return Database
            .query { session ->
                session.run(
                    queryOf(
                        sql,
                        mapOf(
                            "personidenter" to personIdenter.toTypedArray(),
                            "gjennomforing_id" to gjennomforingId,
                        ),
                    ).map { row ->
                        DeltakelseLaaseInfo(
                            id = row.uuid("id"),
                            personident = row.string("personident"),
                            statusType = DeltakerStatus.Type.valueOf(row.string("status_type")),
                            statusGyldigFra = row.localDateTime("status_gyldig_fra"),
                            vedtakFattet = row.localDateTimeOrNull("vedtak_fattet"),
                            innsoektDatoFraArena = row.localDateOrNull("innsoekt_dato_arena"),
                        )
                    }.asList,
                )
            }.groupBy { it.personident }
    }

    fun getSoktInnDato(deltakerId: UUID): LocalDate? {
        val deltakerIdToSoktInnDatoMap = getSoktInnDatoer(setOf(deltakerId))
        return deltakerIdToSoktInnDatoMap[deltakerId]
    }

    /**
     * Bulk-variant for henting av "søkt inn"-dato. Erstatter 3 sekvensielle DB-oppslag per deltaker
     * ([ImportertFraArenaRepository.getForDeltaker], [no.nav.amt.deltaker.veileder.InnsokRepository.getForDeltaker]
     * og [VedtakRepository.getForDeltaker]) med **ett** kall som returnerer datoen for alle deltakere.
     *
     * Speiler prioriteten i [getSoktInnDato]:
     *   1. `importert_fra_arena.deltaker_ved_import.innsoktDato` (JSONB)
     *   2. `innsok.innsokt::date`
     *   3. `vedtak.created_at::date`
     *
     * `COALESCE` velger første ikke-null kandidat i denne rekkefølgen.
     *
     * @return Map fra deltaker-id til søkt-inn-dato (kan være `null` hvis deltakeren mangler både
     * Arena-import, innsøk på felles oppstart og vedtak).
     */
    fun getSoktInnDatoer(deltakerIder: Set<UUID>): Map<UUID, LocalDate?> {
        if (deltakerIder.isEmpty()) return emptyMap()

        val sql =
            """
            SELECT
                d.id AS deltaker_id,
                COALESCE(
                    (ifa.deltaker_ved_import->>'innsoktDato')::date,
                    ipfo.innsokt::date,
                    v.created_at::date
                ) AS sokt_inn_dato
            FROM 
                deltaker d
                LEFT JOIN importert_fra_arena ifa ON ifa.deltaker_id = d.id
                LEFT JOIN innsok ipfo ON ipfo.deltaker_id = d.id
                LEFT JOIN vedtak v ON v.deltaker_id = d.id
            WHERE 
                d.id = ANY(:deltaker_ider)
            """.trimIndent()

        return Database
            .query { session ->
                session.run(
                    queryOf(
                        sql,
                        mapOf("deltaker_ider" to deltakerIder.toTypedArray()),
                    ).map { row ->
                        row.uuid("deltaker_id") to row.localDateOrNull("sokt_inn_dato")
                    }.asList,
                )
            }.toMap()
    }

    fun getDeltakerHvorSluttdatoSkalEndres(gjennomforingId: UUID): List<Deltaker> = Database.query { session ->
        session.run(
            queryOf(
                buildDeltakerSql(
                    methodName = "getDeltakerHvorSluttdatoSkalEndres",
                    whereClause =
                        """
                        d.gjennomforing_id = :gjennomforing_id 
                        AND ds.type IN ($IKKE_AVSLUTTENDE_STATUSER_DELIMITED)
                        AND d.sluttdato IS NOT NULL
                        AND dl.slutt_dato IS NOT NULL
                        AND d.sluttdato > dl.slutt_dato
                        """.trimIndent(),
                ),
                mapOf("gjennomforing_id" to gjennomforingId),
            ).map(::deltakerRowMapper).asList,
        )
    }

    fun getDeltakereForAvsluttetDeltakerliste(gjennomforingId: UUID): List<Deltaker> = Database.query { session ->
        session.run(
            queryOf(
                buildDeltakerSql(
                    methodName = "getDeltakereForAvbruttDeltakerliste",
                    whereClause = "d.gjennomforing_id = :gjennomforing_id AND ds.type != '${DeltakerStatus.Type.KLADD.name}'",
                    limit = 5_000, // enkelte deltakerlister kan inneholde mange deltakere
                ),
                mapOf("gjennomforing_id" to gjennomforingId),
            ).map(::deltakerRowMapper).asList,
        )
    }

    fun getDeltakerIderForTiltakskode(tiltakskode: Tiltakskode): List<UUID> {
        val sql =
            """ 
            SELECT d.id
            FROM 
                deltaker d
                JOIN gjennomforing dl ON d.gjennomforing_id = dl.id
                JOIN tiltakstype t ON t.id = dl.tiltakstype_id
            WHERE t.tiltakskode = :tiltakskode
            """.trimIndent()

        return Database.query { session ->
            session.run(
                queryOf(
                    sql,
                    mapOf("tiltakskode" to tiltakskode.name),
                ).map { it.uuid("id") }.asList,
            )
        }
    }

    fun skalHaStatusDeltar(
        ekskluderteDeltakerIder: Set<UUID> = emptySet(),
        batchSize: Int = DELTAKER_STATUS_UPDATE_BATCH_SIZE,
    ): List<Deltaker> {
        val sql = buildDeltakerSql(
            "skalHaStatusDeltar",
            """
            ds.type = '${DeltakerStatus.Type.VENTER_PA_OPPSTART.name}'
            AND d.startdato <= CURRENT_DATE
            AND (d.sluttdato IS NULL OR d.sluttdato >= CURRENT_DATE)
            AND NOT (d.id = ANY(:ekskluderte_deltaker_ider))
            """.trimIndent(),
            limit = batchSize,
        )

        return Database.query { session ->
            session
                .run(
                    queryOf(
                        sql,
                        mapOf("ekskluderte_deltaker_ider" to ekskluderteDeltakerIder.toTypedArray()),
                    ).map(::deltakerRowMapper).asList,
                )
        }
    }

    fun getDeltakereHvorSluttdatoHarPassert(
        ekskluderteDeltakerIder: Set<UUID> = emptySet(),
        batchSize: Int = DELTAKER_STATUS_UPDATE_BATCH_SIZE,
    ): List<Deltaker> {
        val sql = buildDeltakerSql(
            "getSluttdatoHarPassert",
            """
            ds.type IN ($SLUTTDATO_PASSERT_STATUSER_DELIMITED)
            AND d.sluttdato < CURRENT_DATE
            AND NOT (d.id = ANY(:ekskluderte_deltaker_ider))
            """.trimIndent(),
            limit = batchSize,
        )

        return Database.query { session ->
            session
                .run(
                    queryOf(
                        sql,
                        mapOf("ekskluderte_deltaker_ider" to ekskluderteDeltakerIder.toTypedArray()),
                    ).map(::deltakerRowMapper).asList,
                )
        }
    }

    fun getDeltakereSomDeltarPaAvsluttetDeltakerliste(
        ekskluderteDeltakerIder: Set<UUID> = emptySet(),
        batchSize: Int = DELTAKER_STATUS_UPDATE_BATCH_SIZE,
    ): List<Deltaker> {
        val sql = buildDeltakerSql(
            "getDeltakereSomDeltar",
            """
            ds.type IN ($IKKE_AVSLUTTENDE_STATUSER_DELIMITED)
            AND dl.status IN ($AVSLUTTENDE_DELTAKERLISTE_STATUSER_DELIMITED)
            AND NOT (dl.gjennomforingstype = 'Enkeltplass' AND t.tiltakskode IN ($ARENA_ENKELTPLASS_TILTAKSKODER_DELIMITED))
            AND ds.type != '${DeltakerStatus.Type.KLADD.name}'
            AND NOT (d.id = ANY(:ekskluderte_deltaker_ider))
            """.trimIndent(),
            limit = batchSize,
        )

        return Database.query { session ->
            session
                .run(
                    queryOf(
                        sql,
                        mapOf("ekskluderte_deltaker_ider" to ekskluderteDeltakerIder.toTypedArray()),
                    ).map(::deltakerRowMapper).asList,
                )
        }
    }

    fun slettDeltaker(deltakerId: UUID) {
        Database.query { session ->
            session.update(
                queryOf(
                    "DELETE FROM deltaker WHERE id = :deltaker_id",
                    mapOf("deltaker_id" to deltakerId),
                ),
            )
        }
    }

    private companion object {
        val IKKE_AVSLUTTENDE_STATUSER_DELIMITED = IKKE_AVSLUTTENDE_STATUSER.joinToString { "'${it.name}'" }

        val SLUTTDATO_PASSERT_STATUSER_DELIMITED = setOf(
            DeltakerStatus.Type.VENTER_PA_OPPSTART,
            DeltakerStatus.Type.DELTAR,
        ).joinToString { "'${it.name}'" }

        val AVSLUTTENDE_DELTAKERLISTE_STATUSER_DELIMITED = setOf(
            GjennomforingStatusType.AVSLUTTET,
            GjennomforingStatusType.AVBRUTT,
            GjennomforingStatusType.AVLYST,
        ).joinToString { "'${it.name}'" }

        // Arena-enkeltplasstiltakene har 1-1 mellom gjennomforing og deltaker.
        // Statusen på gjennomforingen i Arena skal ikke styre deltakerstatus.
        val ARENA_ENKELTPLASS_TILTAKSKODER_DELIMITED = setOf(
            Tiltakskode.ENKELTPLASS_ARBEIDSMARKEDSOPPLAERING,
            Tiltakskode.ENKELTPLASS_FAG_OG_YRKESOPPLAERING,
            Tiltakskode.HOYERE_UTDANNING,
        ).joinToString { "'${it.name}'" }

        fun deltakerRowMapper(row: Row): Deltaker {
            val status = DeltakerStatus.Type.valueOf(row.string("ds.type"))
            val deltakerliste = GjennomforingRepository.rowMapper(row)
            val deltaker = Deltaker(
                id = row.uuid("d.id"),
                navBruker = NavBruker(
                    personId = row.uuid("d.person_id"),
                    personident = row.string("nb.personident"),
                    fornavn = row.string("nb.fornavn"),
                    mellomnavn = row.stringOrNull("nb.mellomnavn"),
                    etternavn = row.string("nb.etternavn"),
                    navVeilederId = row.uuidOrNull("nb.nav_veileder_id"),
                    navEnhetId = row.uuidOrNull("nb.nav_enhet_id"),
                    telefon = row.stringOrNull("nb.telefonnummer"),
                    epost = row.stringOrNull("nb.epost"),
                    erSkjermet = row.boolean("nb.er_skjermet"),
                    adresse = row.stringOrNull("nb.adresse")?.let { objectMapper.readValue(it) },
                    adressebeskyttelse = row.stringOrNull("nb.adressebeskyttelse")?.let { Adressebeskyttelse.valueOf(it) },
                    oppfolgingsperioder = row.stringOrNull("nb.oppfolgingsperioder")?.let { objectMapper.readValue(it) } ?: emptyList(),
                    innsatsgruppe = row.stringOrNull("nb.innsatsgruppe")?.let { Innsatsgruppe.valueOf(it) },
                ),
                gjennomforing = deltakerliste,
                startdato = row.localDateOrNull("d.startdato"),
                sluttdato = row.localDateOrNull("d.sluttdato"),
                dagerPerUke = row.floatOrNull("d.dager_per_uke"),
                deltakelsesprosent = row.floatOrNull("d.deltakelsesprosent"),
                bakgrunnsinformasjon = row.stringOrNull("d.bakgrunnsinformasjon"),
                deltakelsesinnhold = row.stringOrNull("d.innhold")?.let { objectMapper.readValue(it) },
                status = DeltakerStatus(
                    id = row.uuid("ds.id"),
                    type = status,
                    aarsak = row.stringOrNull("ds.aarsak")?.let { objectMapper.readValue(it) },
                    gyldigFra = row.localDateTime("ds.gyldig_fra"),
                    gyldigTil = row.localDateTimeOrNull("ds.gyldig_til"),
                    opprettet = row.localDateTime("ds.created_at"),
                ),
                vedtaksinformasjon = row.localDateTimeOrNull("v.opprettet")?.let { opprettet ->
                    Vedtaksinformasjon(
                        fattet = row.localDateTimeOrNull("v.fattet"),
                        fattetAvNav = row.boolean("v.fattet_av_nav"),
                        opprettet = opprettet,
                        opprettetAv = row.uuid("v.opprettet_av"),
                        opprettetAvEnhet = row.uuid("v.opprettet_av_enhet"),
                        sistEndret = row.localDateTime("v.sist_endret"),
                        sistEndretAv = row.uuid("v.sist_endret_av"),
                        sistEndretAvEnhet = row.uuid("v.sist_endret_av_enhet"),
                    )
                },
                sistEndret = row.localDateTime("d.modified_at"),
                kilde = Kilde.valueOf(row.string("d.kilde")),
                erManueltDeltMedArrangor = row.boolean("d.er_manuelt_delt_med_arrangor"),
                opprettet = row.localDateTime("d.created_at"),
            )

            return if (status == DeltakerStatus.Type.FEILREGISTRERT) {
                deltaker.copy(
                    startdato = null,
                    sluttdato = null,
                    dagerPerUke = null,
                    deltakelsesprosent = null,
                    bakgrunnsinformasjon = null,
                    deltakelsesinnhold = null,
                )
            } else {
                deltaker
            }
        }

        fun buildDeltakerSql(
            methodName: String,
            whereClause: String,
            limit: Int? = DELTAKER_STATUS_UPDATE_BATCH_SIZE,
            orderBy: String? = null,
        ): String = """
        SELECT 
            1 AS "$methodName",
            d.id AS "d.id",
            d.person_id AS "d.person_id",
            d.gjennomforing_id AS "d.gjennomforing_id",
            d.startdato AS "d.startdato",
            d.sluttdato AS "d.sluttdato",
            d.dager_per_uke AS "d.dager_per_uke",
            d.deltakelsesprosent AS "d.deltakelsesprosent",
            d.bakgrunnsinformasjon AS "d.bakgrunnsinformasjon",
            d.innhold AS "d.innhold",
            d.modified_at AS "d.modified_at",
            d.kilde AS "d.kilde",
            d.er_manuelt_delt_med_arrangor AS "d.er_manuelt_delt_med_arrangor",
            d.created_at AS "d.created_at",
            nb.personident AS "nb.personident",
            nb.fornavn AS "nb.fornavn",
            nb.mellomnavn AS "nb.mellomnavn",
            nb.etternavn AS "nb.etternavn",
            nb.nav_veileder_id AS "nb.nav_veileder_id",
            nb.nav_enhet_id AS "nb.nav_enhet_id",
            nb.telefonnummer AS "nb.telefonnummer",
            nb.epost AS "nb.epost",
            nb.er_skjermet AS "nb.er_skjermet",
            nb.adresse AS "nb.adresse",
            nb.adressebeskyttelse AS "nb.adressebeskyttelse",
            nb.oppfolgingsperioder AS "nb.oppfolgingsperioder",
            nb.innsatsgruppe AS "nb.innsatsgruppe",
            ds.id AS "ds.id",
            ds.deltaker_id AS "ds.deltaker_id",
            ds.type AS "ds.type",
            ds.aarsak AS "ds.aarsak",
            ds.gyldig_fra AS "ds.gyldig_fra",
            ds.gyldig_til AS "ds.gyldig_til",
            ds.created_at AS "ds.created_at",
            ds.modified_at AS "ds.modified_at",
            dl.id AS "dl.id",
            dl.navn AS "dl.navn",
            dl.gjennomforingstype AS "dl.gjennomforingstype",
            dl.status AS "dl.status",
            dl.start_dato AS "dl.start_dato",
            dl.antall_plasser AS "dl.antall_plasser",
            dl.slutt_dato AS "dl.slutt_dato",
            dl.oppstart AS "dl.oppstart",
            dl.apent_for_pamelding AS "dl.apent_for_pamelding",
            dl.oppmote_sted AS "dl.oppmote_sted",
            dl.pameldingstype AS "dl.pameldingstype",
            dl.lopenummer AS "dl.lopenummer",
            dl.tilgjengelig_fom AS "dl.tilgjengelig_fom",
            a.navn AS "a.navn",
            a.id AS "a.id",
            a.organisasjonsnummer AS "a.organisasjonsnummer",
            a.overordnet_arrangor_id AS "a.overordnet_arrangor_id",
            t.id AS "t.id",
            t.navn AS "t.navn",
            t.tiltakskode AS "t.tiltakskode",
            t.innsatsgrupper AS "t.innsatsgrupper",
            t.innhold AS "t.innhold",
            v.fattet AS "v.fattet",
            v.fattet_av_nav AS "v.fattet_av_nav",
            v.created_at AS "v.opprettet",
            v.opprettet_av AS "v.opprettet_av",
            v.opprettet_av_enhet AS "v.opprettet_av_enhet",
            v.modified_at AS "v.sist_endret",
            v.sist_endret_av AS "v.sist_endret_av",
            v.sist_endret_av_enhet AS "v.sist_endret_av_enhet"
        FROM 
            deltaker d 
            JOIN nav_bruker nb ON d.person_id = nb.person_id
            JOIN deltaker_status ds ON 
                d.id = ds.deltaker_id
                AND ds.gyldig_til IS NULL 
                AND ds.gyldig_fra <= CURRENT_TIMESTAMP                
            JOIN gjennomforing dl ON d.gjennomforing_id = dl.id
            JOIN tiltakstype t ON t.id = dl.tiltakstype_id
            LEFT JOIN arrangor a ON a.id = dl.arrangor_id
            LEFT JOIN vedtak v ON 
                d.id = v.deltaker_id 
                AND v.gyldig_til IS NULL
            WHERE $whereClause
            ${orderBy?.let { "ORDER BY $it" } ?: ""}
            ${limit?.let { "LIMIT $limit" } ?: ""}
      """
    }
}
