package no.nav.amt.deltaker.repository

import kotliquery.Row
import kotliquery.queryOf
import no.nav.amt.deltaker.repository.dbo.GodkjentPrisinfoDbo
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo
import no.nav.amt.deltaker.repository.dbo.PrisinfoDbo.TotrinnskontrollStatus
import no.nav.amt.lib.utils.database.Database
import java.util.UUID

object PrisinfoRepository {
    /**
     * Sjekker om gjennomføringen har prisinformasjon, også historiske priser uten aktiv kobling.
     *
     * @param gjennomforingId Gjennomføringen som skal undersøkes før eventuell første Arena-pris.
     * @return `true` hvis minst én pris er lagret for gjennomføringen, uansett status og koblinger.
     */
    internal fun harPrisinfo(gjennomforingId: UUID): Boolean = Database.query { session ->
        session.run(
            queryOf(
                "SELECT EXISTS (SELECT 1 FROM prisinformasjon WHERE gjennomforing_id = ?) AS har_prisinfo",
                gjennomforingId,
            ).map { it.boolean("har_prisinfo") }.asSingle,
        ) ?: error("Kunne ikke undersøke prisinformasjon for gjennomføring $gjennomforingId")
    }

    fun hentPrisinfo(prisinformasjonId: UUID): PrisinfoDbo? {
        val sql =
            """
            SELECT
                id,
                gjennomforing_id,
                status,
                prisinformasjon_json_type,
                anskaffelse_pris,
                tilleggsopplysninger,
                begrunnelse
            FROM prisinformasjon
            WHERE id = ?
            """.trimIndent()

        return Database.query { session ->
            session.run(
                queryOf(sql, prisinformasjonId)
                    .map(::rowMapper)
                    .asSingle,
            )
        }
    }

    fun hentPrisinfoStatus(
        gjennomforingId: UUID,
        prisinformasjonId: UUID,
    ): TotrinnskontrollStatus? {
        val sql =
            """
            SELECT status 
            FROM prisinformasjon
            WHERE
                id = ?
                AND gjennomforing_id = ? 
            """.trimIndent()

        return Database.query { session ->
            session.run(
                queryOf(sql, prisinformasjonId, gjennomforingId)
                    .map { row ->
                        TotrinnskontrollStatus.valueOf(row.string("status"))
                    }.asSingle,
            )
        }
    }

    fun hentPrisinfo(
        gjennomforingId: UUID,
        rolle: PrisinfoDbo.Rolle,
    ): PrisinfoDbo? {
        val sql =
            """
            SELECT 
                prisinfo.id,
                prisinfo.gjennomforing_id,
                prisinfo.status,
                prisinfo.prisinformasjon_json_type,
                prisinfo.anskaffelse_pris,
                prisinfo.tilleggsopplysninger,
                prisinfo.begrunnelse
            FROM
                prisinformasjon_gjennomforing_link d2p
                JOIN prisinformasjon prisinfo ON d2p.prisinformasjon_id = prisinfo.id
            WHERE 
                d2p.gjennomforing_id = ? 
                AND d2p.rolle = ?
            """.trimIndent()

        return Database.query { session ->
            session.run(
                queryOf(sql, gjennomforingId, rolle.name)
                    .map(::rowMapper)
                    .asSingle,
            )
        }
    }

    fun hentPrisinfoMap(gjennomforingId: UUID): Map<PrisinfoDbo.Rolle, PrisinfoDbo> {
        val sql =
            """
            SELECT 
                d2p.rolle,
                prisinfo.id,
                prisinfo.gjennomforing_id,
                prisinfo.status,
                prisinfo.prisinformasjon_json_type,
                prisinfo.anskaffelse_pris,
                prisinfo.tilleggsopplysninger,
                prisinfo.begrunnelse
            FROM
                prisinformasjon_gjennomforing_link d2p
                JOIN prisinformasjon prisinfo ON d2p.prisinformasjon_id = prisinfo.id
            WHERE d2p.gjennomforing_id = ?
            """.trimIndent()

        return Database.query { session ->
            session
                .run(
                    queryOf(sql, gjennomforingId)
                        .map { row -> PrisinfoDbo.Rolle.valueOf(row.string("rolle")) to rowMapper(row) }
                        .asList,
                ).toMap()
        }
    }

    /**
     * Oppretter eller erstatter prisinnhold og status uten å endre hvilken gjennomføring prisen tilhører.
     *
     * @param prisinfoDbo Prisinnholdet og statusen som skal lagres med angitt ID og gjennomføring.
     * @throws IllegalStateException hvis pris-ID-en allerede tilhører en annen gjennomføring.
     */
    fun upsertPrisinfo(prisinfoDbo: PrisinfoDbo) {
        val sql =
            """
            INSERT INTO prisinformasjon (
                id,
                gjennomforing_id,
                status,
                prisinformasjon_json_type,
                anskaffelse_pris,
                tilleggsopplysninger,
                begrunnelse
            )
            VALUES (
                :id,
                :gjennomforing_id,
                :status,
                :prisinformasjon_json_type,
                :anskaffelse_pris,
                :tilleggsopplysninger,
                :begrunnelse
            )
            ON CONFLICT (id) DO UPDATE SET
                status = EXCLUDED.status,
                prisinformasjon_json_type = EXCLUDED.prisinformasjon_json_type,
                anskaffelse_pris = EXCLUDED.anskaffelse_pris,
                tilleggsopplysninger = EXCLUDED.tilleggsopplysninger,
                begrunnelse = EXCLUDED.begrunnelse,
                modified_at = now()
            WHERE prisinformasjon.gjennomforing_id = EXCLUDED.gjennomforing_id
            """.trimIndent()

        val params = mapOf(
            "id" to prisinfoDbo.id,
            "gjennomforing_id" to prisinfoDbo.gjennomforingId,
            "status" to prisinfoDbo.status.name,
            "prisinformasjon_json_type" to prisinfoDbo.prisinfoJsonSubtype,
            "anskaffelse_pris" to prisinfoDbo.anskaffelsePris,
            "tilleggsopplysninger" to prisinfoDbo.tilleggsopplysninger,
            "begrunnelse" to prisinfoDbo.begrunnelse,
        )

        Database.query { session ->
            check(
                session.update(
                    queryOf(sql, params),
                ) == 1,
            ) { "Prisinformasjon ${prisinfoDbo.id} tilhører en annen gjennomføring" }
        }
    }

    /**
     * Oppdaterer bare status for en eksisterende pris som ikke er GODKJENT.
     *
     * @param prisinformasjonId Prisen som skal få ny behandlingsstatus.
     * @param status Ny status, som ikke kan være GODKJENT.
     * @return Antall oppdaterte rader, eller 0 hvis prisen mangler eller allerede er godkjent.
     * @throws IllegalArgumentException hvis ønsket status er GODKJENT.
     */
    fun oppdaterStatusSomIkkeErGodkjent(
        prisinformasjonId: UUID,
        status: TotrinnskontrollStatus,
    ): Int {
        if (status == TotrinnskontrollStatus.GODKJENT) {
            throw IllegalArgumentException("Status kan ikke settes til GODKJENT med denne metoden. Bruk settGodkjent()")
        }
        return Database.query { session ->
            session.update(
                queryOf(
                    """
                    UPDATE prisinformasjon
                    SET 
                        status = ?,
                        modified_at = now()
                    WHERE 
                        id = ? 
                        AND status != 'GODKJENT'
                    """.trimIndent(),
                    status.name,
                    prisinformasjonId,
                ),
            )
        }
    }

    /**
     * Setter GODKJENT med Nav-ansatt og enhet og oppdaterer en eventuell tidligere lagret godkjenner.
     * Kalleren avgjør om en gjentatt godkjenningshendelse skal behandles.
     * Må inngå i kallerens transaksjon sammen med øvrige godkjenningsendringer.
     *
     * @param gjennomforingId Gjennomføringen som prisen må tilhøre.
     * @param prisinformasjonId Prisen som skal settes til GODKJENT.
     * @param godkjentAv ID-en til Nav-ansatt som godkjente prisen.
     * @param godkjentAvEnhet ID-en til enheten som godkjenneren representerte.
     * @return `true` hvis prisen finnes for gjennomføringen, også ved gjentatt godkjenning, ellers `false`.
     */
    fun settGodkjent(
        gjennomforingId: UUID,
        prisinformasjonId: UUID,
        godkjentAv: UUID,
        godkjentAvEnhet: UUID,
    ): Boolean = Database.query { session ->
        val prisinfoOppdatert = session.update(
            queryOf(
                """
                UPDATE prisinformasjon
                SET 
                    status = ?,
                    modified_at = now()
                WHERE 
                    id = ? 
                    AND gjennomforing_id = ?
                """.trimIndent(),
                TotrinnskontrollStatus.GODKJENT.name,
                prisinformasjonId,
                gjennomforingId,
            ),
        ) > 0

        // manglende prisinfo er en feilsituasjon som må håndteres av kallsted
        if (!prisinfoOppdatert) return@query false

        session.update(
            queryOf(
                """
                INSERT INTO prisinformasjon_godkjenning (
                    prisinformasjon_id, 
                    godkjent_av, 
                    godkjent_av_enhet
                )
                VALUES (?, ?, ?)
                ON CONFLICT (prisinformasjon_id) DO UPDATE SET
                    godkjent_av = EXCLUDED.godkjent_av,
                    godkjent_av_enhet = EXCLUDED.godkjent_av_enhet,
                    modified_at = now()
                """.trimIndent(),
                prisinformasjonId,
                godkjentAv,
                godkjentAvEnhet,
            ),
        )

        true
    }

    /**
     * Henter godkjente priser for en enkeltplassdeltaker, eldste endringstidspunkt først.
     *
     * @param deltakerId Enkeltplassdeltakeren som godkjente priser skal hentes for.
     * @return Godkjente priser med Nav-ansatt og enhet, eldste endring først.
     */
    fun hentGodkjentPrisinfoForDeltakerEldsteForst(deltakerId: UUID): List<GodkjentPrisinfoDbo> {
        val sql =
            """
            SELECT 
                prisinfo.id,
                prisinfo.gjennomforing_id,
                prisinfo.status,
                prisinfo.prisinformasjon_json_type,
                prisinfo.anskaffelse_pris,
                prisinfo.tilleggsopplysninger,
                prisinfo.begrunnelse,
                prisinfo.modified_at,
                godkjenning.godkjent_av,
                godkjenning.godkjent_av_enhet
            FROM
                deltaker                
                JOIN gjennomforing
                    ON gjennomforing.id = deltaker.gjennomforing_id
                    AND gjennomforing.gjennomforingstype = 'Enkeltplass'
                JOIN prisinformasjon prisinfo ON deltaker.gjennomforing_id = prisinfo.gjennomforing_id
                JOIN prisinformasjon_godkjenning godkjenning ON godkjenning.prisinformasjon_id = prisinfo.id
            WHERE 
                deltaker.id = ?
                AND prisinfo.status = 'GODKJENT'
            ORDER BY 
                prisinfo.modified_at, 
                prisinfo.id
            """.trimIndent()

        return Database.query { session ->
            session.run(
                queryOf(sql, deltakerId)
                    .map { row ->
                        GodkjentPrisinfoDbo(
                            prisinfo = rowMapper(row),
                            sistEndret = row.localDateTime("modified_at"),
                            godkjentAvNavAnsattId = row.uuid("godkjent_av"),
                            godkjentAvNavEnhetId = row.uuid("godkjent_av_enhet"),
                        )
                    }.asList,
            )
        }
    }

    private fun rowMapper(row: Row): PrisinfoDbo = PrisinfoDbo(
        id = row.uuid("id"),
        gjennomforingId = row.uuid("gjennomforing_id"),
        status = TotrinnskontrollStatus.valueOf(row.string("status")),
        prisinfoJsonSubtype = row.string("prisinformasjon_json_type"),
        anskaffelsePris = row.intOrNull("anskaffelse_pris"),
        tilleggsopplysninger = row.stringOrNull("tilleggsopplysninger"),
        begrunnelse = row.stringOrNull("begrunnelse"),
    )
}
