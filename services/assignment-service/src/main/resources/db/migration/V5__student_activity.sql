CREATE TABLE student_activity (
    student_id uuid PRIMARY KEY,
    last_seen_at timestamptz
);

CREATE TABLE student_activity_day (
    student_id uuid NOT NULL REFERENCES student_activity(student_id),
    day date NOT NULL,
    visits integer NOT NULL CHECK (visits >= 0),
    active_millis bigint NOT NULL CHECK (active_millis >= 0),
    PRIMARY KEY (student_id, day)
);

CREATE TABLE student_task_activity (
    student_id uuid NOT NULL,
    task_id uuid NOT NULL,
    task_version_id uuid NOT NULL,
    started_at timestamptz NOT NULL,
    last_seen_at timestamptz NOT NULL,
    active_millis bigint NOT NULL DEFAULT 0 CHECK (active_millis >= 0),
    PRIMARY KEY (student_id, task_id)
);
