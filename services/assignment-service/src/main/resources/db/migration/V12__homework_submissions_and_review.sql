ALTER TABLE assignment_outbox_event
    ADD COLUMN aggregate_sequence bigint NOT NULL DEFAULT 1 CHECK (aggregate_sequence > 0),
    DROP CONSTRAINT assignment_outbox_event_aggregate_id_key,
    ADD UNIQUE (aggregate_id,aggregate_sequence);
CREATE INDEX assignment_outbox_pending_sequence ON assignment_outbox_event(aggregate_id,aggregate_sequence)
    WHERE published_at IS NULL;

ALTER TABLE submission
    ADD COLUMN student_name text,
    ADD COLUMN status text NOT NULL DEFAULT 'NOT_STARTED'
        CHECK (status IN ('NOT_STARTED','IN_PROGRESS','SUBMITTED','IN_REVIEW','REVIEWED','MISSED')),
    ADD COLUMN started_at timestamptz,
    ADD COLUMN submitted_at timestamptz,
    ADD COLUMN reviewed_at timestamptz,
    ADD COLUMN reviewed_by uuid,
    ADD COLUMN automatic_score integer CHECK (automatic_score >= 0),
    ADD COLUMN final_score integer CHECK (final_score >= 0),
    ADD COLUMN teacher_comment varchar(4000),
    ADD COLUMN review_revision integer NOT NULL DEFAULT 0 CHECK (review_revision >= 0),
    ADD COLUMN event_sequence bigint NOT NULL DEFAULT 1 CHECK (event_sequence > 0),
    ADD CONSTRAINT submission_finish_state CHECK (
        (submitted_at IS NOT NULL AND automatic_score IS NOT NULL) = (status IN ('SUBMITTED','IN_REVIEW','REVIEWED'))
        AND (reviewed_at IS NOT NULL AND final_score IS NOT NULL) = (status='REVIEWED')
    );

CREATE INDEX submission_pending ON submission(assignment_id, id) WHERE status IN ('NOT_STARTED','IN_PROGRESS');
CREATE INDEX submission_submitted ON submission(submitted_at,id) WHERE submitted_at IS NOT NULL;
CREATE INDEX assignment_due ON assignment(due_at,id);

ALTER TABLE assigned_item ADD UNIQUE (id,assignment_id);

CREATE TABLE homework_answer (
    submission_id uuid NOT NULL,
    item_id uuid NOT NULL,
    assignment_id uuid NOT NULL,
    body jsonb CHECK (body IS NULL OR jsonb_typeof(body)='object'),
    revision integer NOT NULL DEFAULT 0 CHECK (revision >= 0),
    updated_at timestamptz,
    automatic_score integer CHECK (automatic_score BETWEEN 0 AND 100),
    manual_score integer CHECK (manual_score BETWEEN 0 AND 100),
    comment varchar(4000),
    PRIMARY KEY (submission_id,item_id),
    FOREIGN KEY (submission_id,assignment_id) REFERENCES submission(id,assignment_id),
    FOREIGN KEY (item_id,assignment_id) REFERENCES assigned_item(id,assignment_id)
);

CREATE TABLE homework_attachment (
    id uuid PRIMARY KEY,
    submission_id uuid NOT NULL,
    item_id uuid NOT NULL,
    assignment_id uuid NOT NULL,
    file_id uuid NOT NULL UNIQUE REFERENCES stored_file(id),
    position integer NOT NULL CHECK (position BETWEEN 1 AND 10),
    UNIQUE (submission_id,item_id,position),
    FOREIGN KEY (submission_id,assignment_id) REFERENCES submission(id,assignment_id),
    FOREIGN KEY (item_id,assignment_id) REFERENCES assigned_item(id,assignment_id)
);
CREATE INDEX homework_attachment_submission ON homework_attachment(submission_id,item_id,position);
