alter table chat_message add column announcement boolean not null default false;

create index idx_chat_message_feed on chat_message (course_id, announcement, created_at desc, id desc)
    where state = 'ACTIVE';
