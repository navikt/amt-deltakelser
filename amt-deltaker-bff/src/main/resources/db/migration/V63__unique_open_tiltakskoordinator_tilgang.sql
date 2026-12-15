CREATE UNIQUE INDEX tiltakskoordinator_deltakerliste_tilgang_open_unique_idx
    ON tiltakskoordinator_deltakerliste_tilgang (nav_ansatt_id, deltakerliste_id)
    WHERE gyldig_til IS NULL;
