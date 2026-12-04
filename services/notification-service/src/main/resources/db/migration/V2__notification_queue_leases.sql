CREATE INDEX notification_inbox_leased_idx ON notification_inbox(lease_until)
    WHERE status = 'PROCESSING';

CREATE INDEX notification_delivery_leased_idx ON notification_delivery(lease_until)
    WHERE status = 'PROCESSING';
