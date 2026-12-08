ALTER TABLE assignment_template
    ADD COLUMN exam_structure_version_id uuid REFERENCES exam_structure_version(id);

ALTER TABLE template_item
    ADD COLUMN exam_position_id uuid,
    ADD FOREIGN KEY (task_version_id,exam_position_id)
        REFERENCES task_version_exam_position(task_version_id,exam_position_id);

ALTER TABLE grading_scale_version ADD UNIQUE (structure_version_id,id);

ALTER TABLE assignment
    ADD COLUMN mode text NOT NULL DEFAULT 'HOMEWORK' CHECK (mode IN ('HOMEWORK','EXAM')),
    ADD COLUMN exam_structure_version_id uuid REFERENCES exam_structure_version(id),
    ADD COLUMN scale_version_id uuid,
    ADD COLUMN duration_minutes integer,
    ADD FOREIGN KEY (exam_structure_version_id,scale_version_id) REFERENCES grading_scale_version(structure_version_id,id),
    ADD CHECK ((exam_structure_version_id IS NULL) = (scale_version_id IS NULL)),
    ADD CHECK ((mode='HOMEWORK' AND duration_minutes IS NULL) OR
        (mode='EXAM' AND exam_structure_version_id IS NOT NULL AND duration_minutes IS NOT NULL
            AND duration_minutes BETWEEN 1 AND 1440));

ALTER TABLE assigned_item
    ADD COLUMN exam_position_id uuid,
    ADD FOREIGN KEY (task_version_id,exam_position_id)
        REFERENCES task_version_exam_position(task_version_id,exam_position_id);

ALTER TABLE submission
    ADD COLUMN effective_deadline_at timestamptz,
    ADD COLUMN test_score smallint CHECK (test_score BETWEEN 0 AND 100),
    ADD COLUMN school_mark smallint CHECK (school_mark BETWEEN 2 AND 5),
    ADD CHECK (test_score IS NULL OR school_mark IS NULL);

UPDATE submission s SET effective_deadline_at=a.due_at FROM assignment a WHERE a.id=s.assignment_id;
ALTER TABLE submission ALTER COLUMN effective_deadline_at SET NOT NULL;
CREATE INDEX submission_effective_deadline ON submission(effective_deadline_at,id) WHERE status IN ('NOT_STARTED','IN_PROGRESS');
