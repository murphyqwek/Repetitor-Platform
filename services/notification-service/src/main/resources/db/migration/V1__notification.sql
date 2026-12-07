CREATE TABLE notification_profile (
    user_id uuid PRIMARY KEY,
    last_email_request_at timestamptz
);

CREATE TABLE notification_channel (
    user_id uuid NOT NULL REFERENCES notification_profile(user_id),
    channel text NOT NULL,
    email text,
    email_key text,
    telegram_chat_id bigint,
    bound_at timestamptz NOT NULL,
    enabled boolean NOT NULL,
    revision bigint NOT NULL CHECK (revision > 0),
    updated_at timestamptz NOT NULL,
    PRIMARY KEY (user_id, channel),
    CHECK (
        (channel = 'EMAIL' AND email IS NOT NULL AND email_key IS NOT NULL AND telegram_chat_id IS NULL)
        OR
        (channel = 'TELEGRAM' AND email IS NULL AND email_key IS NULL AND telegram_chat_id IS NOT NULL AND telegram_chat_id > 0)
    )
);
CREATE UNIQUE INDEX notification_channel_email_uq ON notification_channel(email_key) WHERE email_key IS NOT NULL;
CREATE UNIQUE INDEX notification_channel_telegram_uq ON notification_channel(telegram_chat_id) WHERE telegram_chat_id IS NOT NULL;

CREATE TABLE binding_challenge (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES notification_profile(user_id),
    channel text NOT NULL CHECK (channel IN ('EMAIL', 'TELEGRAM')),
    secret_digest bytea NOT NULL CHECK (octet_length(secret_digest) = 32),
    pending_email text,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    status text NOT NULL CHECK (status IN ('ACTIVE', 'CONSUMED', 'SUPERSEDED', 'EXPIRED')),
    consumed_at timestamptz,
    UNIQUE (channel, secret_digest),
    CHECK ((channel = 'EMAIL') = (pending_email IS NOT NULL)),
    CHECK ((status = 'CONSUMED') = (consumed_at IS NOT NULL))
);
CREATE UNIQUE INDEX binding_challenge_active_uq ON binding_challenge(user_id, channel) WHERE status = 'ACTIVE';

CREATE TABLE notification_inbox (
    source text NOT NULL,
    event_id uuid NOT NULL,
    event_type text NOT NULL,
    payload jsonb,
    occurred_at timestamptz,
    received_at timestamptz NOT NULL,
    status text NOT NULL CHECK (status IN ('PENDING', 'PROCESSING', 'RETRY', 'PROCESSED', 'REJECTED')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at timestamptz NOT NULL,
    lease_until timestamptz,
    lease_id uuid,
    error_code text,
    PRIMARY KEY (source, event_id)
);
CREATE INDEX notification_inbox_ready_idx ON notification_inbox(next_attempt_at)
    WHERE status IN ('PENDING', 'RETRY');

CREATE TABLE notification_delivery (
    id uuid PRIMARY KEY,
    kind text NOT NULL,
    user_id uuid NOT NULL REFERENCES notification_profile(user_id),
    channel text NOT NULL CHECK (channel IN ('EMAIL', 'TELEGRAM')),
    channel_revision bigint CHECK (channel_revision > 0),
    source text,
    event_id uuid,
    challenge_id uuid REFERENCES binding_challenge(id) ON DELETE SET NULL,
    encrypted_token bytea,
    status text NOT NULL CHECK (status IN ('PENDING', 'PROCESSING', 'RETRY', 'ACCEPTED', 'SKIPPED', 'FAILED', 'UNKNOWN')),
    available_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    lease_until timestamptz,
    lease_id uuid,
    send_started_at timestamptz,
    provider_message_id text,
    error_code text,
    updated_at timestamptz NOT NULL,
    FOREIGN KEY (source, event_id) REFERENCES notification_inbox(source, event_id),
    CHECK (
        (kind = 'EVENT' AND source IS NOT NULL AND event_id IS NOT NULL AND channel_revision IS NOT NULL
            AND challenge_id IS NULL AND encrypted_token IS NULL)
        OR
        (kind = 'EMAIL_BINDING' AND channel = 'EMAIL' AND source IS NULL AND event_id IS NULL AND channel_revision IS NULL
            AND ((status IN ('PENDING', 'PROCESSING', 'RETRY') AND challenge_id IS NOT NULL AND encrypted_token IS NOT NULL)
                OR (status IN ('ACCEPTED', 'SKIPPED', 'FAILED', 'UNKNOWN') AND encrypted_token IS NULL)))
    )
);
CREATE UNIQUE INDEX notification_delivery_event_uq ON notification_delivery(source, event_id, user_id, channel)
    WHERE kind = 'EVENT';
CREATE UNIQUE INDEX notification_delivery_binding_uq ON notification_delivery(challenge_id)
    WHERE challenge_id IS NOT NULL;
CREATE INDEX notification_delivery_ready_idx ON notification_delivery(available_at)
    WHERE status IN ('PENDING', 'RETRY');
