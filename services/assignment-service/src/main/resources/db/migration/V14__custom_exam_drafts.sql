ALTER TABLE assignment_template
    ADD COLUMN duration_minutes integer CHECK (duration_minutes BETWEEN 1 AND 1440),
    ADD CHECK (exam_structure_version_id IS NULL OR duration_minutes IS NULL);

ALTER TABLE assignment
    DROP CONSTRAINT assignment_check2,
    ADD CONSTRAINT assignment_mode_duration_check CHECK (
        (mode = 'HOMEWORK' AND duration_minutes IS NULL) OR
        (mode = 'EXAM' AND duration_minutes IS NOT NULL AND duration_minutes BETWEEN 1 AND 1440));
