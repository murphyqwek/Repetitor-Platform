UPDATE import_source
SET enabled = true
WHERE code IN ('FILE', 'MATH100') AND NOT enabled;

ALTER TABLE import_source
    ADD CONSTRAINT ck_import_source_always_enabled
    CHECK (code NOT IN ('FILE', 'MATH100') OR enabled);
