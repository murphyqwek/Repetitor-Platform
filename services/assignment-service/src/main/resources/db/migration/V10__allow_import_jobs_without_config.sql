ALTER TABLE import_job
    ALTER COLUMN config_id DROP NOT NULL,
    ADD CONSTRAINT ck_scheduled_import_job_has_config CHECK (trigger_type <> 'SCHEDULED' OR config_id IS NOT NULL);
