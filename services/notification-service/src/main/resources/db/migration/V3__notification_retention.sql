CREATE INDEX binding_challenge_retention_idx ON binding_challenge ((coalesce(consumed_at, expires_at)));

CREATE INDEX notification_delivery_retention_idx ON notification_delivery (updated_at)
    WHERE status IN ('ACCEPTED', 'SKIPPED', 'FAILED', 'UNKNOWN');

CREATE INDEX notification_delivery_inbox_idx ON notification_delivery (source, event_id);

CREATE INDEX notification_inbox_retention_idx ON notification_inbox (received_at)
    WHERE status IN ('PROCESSED', 'REJECTED');
