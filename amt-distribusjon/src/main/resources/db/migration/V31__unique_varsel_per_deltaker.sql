CREATE UNIQUE INDEX varsel_active_deltaker_unique_idx
    ON varsel (deltaker_id)
    WHERE status = 'AKTIV';

CREATE UNIQUE INDEX varsel_waiting_deltaker_unique_idx
    ON varsel (deltaker_id)
    WHERE status = 'VENTER_PA_UTSENDELSE';
