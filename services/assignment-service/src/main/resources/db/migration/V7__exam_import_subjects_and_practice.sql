INSERT INTO subject(id, name) VALUES
    (2, 'Русский язык'), (3, 'Физика'), (4, 'Информатика'), (5, 'Химия'),
    (6, 'Биология'), (7, 'История'), (8, 'Обществознание'), (9, 'География'),
    (10, 'Литература'), (11, 'Английский язык')
ON CONFLICT DO NOTHING;

INSERT INTO import_source(code, name, enabled) VALUES
    ('FILE', 'Загрузка файла', true),
    ('LARIN', 'Варианты Александра Ларина', true);

ALTER TABLE import_config ADD COLUMN subject_id smallint REFERENCES subject(id);

UPDATE import_source SET enabled = false WHERE code = 'DEMO';
UPDATE import_config
SET enabled = false, next_run_at = NULL, deleted_at = now(), updated_at = now()
WHERE deleted_at IS NULL AND source_id = (SELECT id FROM import_source WHERE code = 'DEMO');
UPDATE task SET deleted_at = now()
WHERE deleted_at IS NULL AND source_id = (SELECT id FROM import_source WHERE code = 'DEMO');
UPDATE import_job
SET status = 'FAILED', error_code = 'SOURCE_RETIRED', finished_at = now(), lease_token = NULL, lease_until = NULL
WHERE status IN ('PENDING','PROCESSING') AND source_id = (SELECT id FROM import_source WHERE code = 'DEMO');

CREATE TABLE student_task_solution (
    student_id uuid NOT NULL,
    task_id uuid NOT NULL,
    task_version_id uuid NOT NULL,
    answer jsonb NOT NULL,
    score integer NOT NULL,
    max_score integer NOT NULL,
    submitted_at timestamptz NOT NULL,
    PRIMARY KEY (student_id, task_id),
    CHECK (score >= 0 AND score <= max_score)
);
