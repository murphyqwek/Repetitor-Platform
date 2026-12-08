CREATE TABLE assignment_template (
    id uuid PRIMARY KEY,
    teacher_id uuid NOT NULL,
    subject_id smallint NOT NULL REFERENCES subject(id),
    title varchar(255) NOT NULL,
    description varchar(4000),
    revision integer NOT NULL CHECK (revision > 0),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    deleted_at timestamptz
);
CREATE INDEX assignment_template_teacher_page ON assignment_template(teacher_id, updated_at DESC, id DESC)
    WHERE deleted_at IS NULL;

CREATE TABLE template_item (
    id uuid PRIMARY KEY,
    template_id uuid NOT NULL REFERENCES assignment_template(id) ON DELETE CASCADE,
    task_id uuid NOT NULL,
    task_version_id uuid NOT NULL,
    position integer NOT NULL CHECK (position BETWEEN 1 AND 100),
    max_score integer NOT NULL CHECK (max_score BETWEEN 1 AND 100),
    FOREIGN KEY (task_id, task_version_id) REFERENCES task_version(task_id, id),
    UNIQUE (template_id, position),
    UNIQUE (template_id, task_id)
);
CREATE INDEX template_item_task ON template_item(task_id);

CREATE TABLE assignment (
    id uuid PRIMARY KEY,
    template_id uuid NOT NULL REFERENCES assignment_template(id),
    teacher_id uuid NOT NULL,
    teacher_name text NOT NULL,
    subject_id smallint NOT NULL REFERENCES subject(id),
    title varchar(255) NOT NULL,
    comment varchar(4000),
    reveal_policy text NOT NULL CHECK (reveal_policy IN ('AFTER_DEADLINE','AFTER_REVIEW','AFTER_SUBMISSION','NEVER')),
    due_at timestamptz NOT NULL,
    published_at timestamptz NOT NULL,
    recipient_count integer NOT NULL CHECK (recipient_count BETWEEN 1 AND 500),
    task_count integer NOT NULL CHECK (task_count BETWEEN 1 AND 100),
    max_score integer NOT NULL CHECK (max_score > 0),
    idempotency_key varchar(128) NOT NULL,
    request_hash text NOT NULL,
    receipt jsonb NOT NULL,
    CHECK (due_at > published_at),
    UNIQUE (teacher_id, idempotency_key),
    UNIQUE (id, template_id)
);
CREATE INDEX assignment_teacher_page ON assignment(teacher_id, published_at DESC, id DESC);
CREATE INDEX assignment_template_ref ON assignment(template_id);

CREATE TABLE assigned_item (
    id uuid PRIMARY KEY,
    assignment_id uuid NOT NULL REFERENCES assignment(id),
    task_id uuid NOT NULL,
    task_version_id uuid NOT NULL,
    position integer NOT NULL CHECK (position BETWEEN 1 AND 100),
    max_score integer NOT NULL CHECK (max_score BETWEEN 1 AND 100),
    FOREIGN KEY (task_id, task_version_id) REFERENCES task_version(task_id, id),
    UNIQUE (assignment_id, position),
    UNIQUE (assignment_id, task_id)
);
CREATE INDEX assigned_item_task ON assigned_item(task_id);

CREATE TABLE assignment_course (
    assignment_id uuid NOT NULL REFERENCES assignment(id),
    course_id uuid NOT NULL,
    title text NOT NULL,
    PRIMARY KEY (assignment_id, course_id)
);

CREATE TABLE submission (
    id uuid PRIMARY KEY,
    assignment_id uuid NOT NULL,
    template_id uuid NOT NULL,
    student_id uuid NOT NULL,
    assigned_at timestamptz NOT NULL,
    selected_individually boolean NOT NULL,
    FOREIGN KEY (assignment_id, template_id) REFERENCES assignment(id, template_id),
    UNIQUE (template_id, student_id),
    UNIQUE (id, assignment_id)
);
CREATE INDEX submission_student_page ON submission(student_id, assigned_at DESC, id DESC);

CREATE TABLE submission_course (
    submission_id uuid NOT NULL,
    assignment_id uuid NOT NULL,
    course_id uuid NOT NULL,
    FOREIGN KEY (submission_id, assignment_id) REFERENCES submission(id, assignment_id),
    FOREIGN KEY (assignment_id, course_id) REFERENCES assignment_course(assignment_id, course_id),
    PRIMARY KEY (submission_id, course_id)
);
