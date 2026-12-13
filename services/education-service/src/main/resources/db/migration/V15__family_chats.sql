create table family_chat (
    id uuid primary key,
    teacher_id uuid not null,
    student_id uuid not null,
    parent_id uuid not null,
    teacher_name text not null,
    student_name text not null,
    parent_name text not null,
    updated_at timestamptz not null default clock_timestamp(),
    unique (teacher_id, student_id, parent_id),
    check (teacher_id <> student_id and teacher_id <> parent_id and student_id <> parent_id)
);
create index family_chat_student on family_chat(student_id);
create index family_chat_parent on family_chat(parent_id);

create table family_message (
    id bigint generated always as identity primary key,
    chat_id uuid not null references family_chat(id) on delete cascade,
    author_id uuid not null,
    client_id uuid not null,
    body text not null check (char_length(body) between 1 and 4000),
    created_at timestamptz not null default clock_timestamp(),
    unique (chat_id, author_id, client_id)
);
create index family_message_history on family_message(chat_id, id desc);
