INSERT INTO import_source(code, name, enabled) VALUES ('MATH100', 'Math100', true);

UPDATE import_source SET enabled = false WHERE code = 'FIPI';

UPDATE task
SET source_id = (SELECT id FROM import_source WHERE code = 'MATH100')
WHERE source_id = (SELECT id FROM import_source WHERE code = 'FILE')
  AND subject_id = 1
  AND external_key ~ '^math100:algebra10-11:[0-9]+_[0-9]+:[0-9]+[а-яё]?$';

UPDATE deleted_imported_task
SET source_id = (SELECT id FROM import_source WHERE code = 'MATH100')
WHERE source_id = (SELECT id FROM import_source WHERE code = 'FILE')
  AND external_key ~ '^math100:algebra10-11:[0-9]+_[0-9]+:[0-9]+[а-яё]?$';
