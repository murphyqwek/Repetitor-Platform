CREATE TABLE lesson_execution_guard (
    attempt_id uuid PRIMARY KEY,
    course_id uuid,
    lesson_id uuid,
    original_date date,
    teacher_id uuid,
    starts_at timestamptz,
    ends_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    released_at timestamptz,
    CONSTRAINT lesson_execution_guard_snapshot CHECK (released_at IS NOT NULL OR (
        course_id IS NOT NULL AND lesson_id IS NOT NULL AND teacher_id IS NOT NULL
        AND starts_at IS NOT NULL AND ends_at IS NOT NULL AND starts_at < ends_at
    ))
);

CREATE UNIQUE INDEX lesson_execution_guard_active_occurrence
    ON lesson_execution_guard (course_id, lesson_id, original_date) NULLS NOT DISTINCT
    WHERE released_at IS NULL;
