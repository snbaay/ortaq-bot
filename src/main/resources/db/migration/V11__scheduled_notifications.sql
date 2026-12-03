ALTER TABLE household_settings ADD COLUMN quiet_from TIME NOT NULL DEFAULT '22:00:00';
ALTER TABLE household_settings ADD COLUMN quiet_to TIME NOT NULL DEFAULT '08:00:00';
ALTER TABLE household_settings ADD COLUMN cooking_reminder_enabled BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE household_settings ADD COLUMN cooking_reminder_time TIME NOT NULL DEFAULT '18:30:00';
ALTER TABLE household_settings ADD CONSTRAINT cooking_reminder_window
    CHECK (cooking_reminder_time BETWEEN TIME '17:00:00' AND TIME '21:00:00');

CREATE TABLE notification_delivery (
    id VARCHAR(32) PRIMARY KEY,
    household_id BIGINT NOT NULL REFERENCES household(id),
    kind VARCHAR(24) NOT NULL,
    event_key VARCHAR(100) NOT NULL,
    recipient_key BIGINT NOT NULL DEFAULT 0,
    recipient_member_id BIGINT REFERENCES member(id),
    state VARCHAR(8) NOT NULL CHECK (state IN ('SENDING', 'SENT', 'FAILED', 'SKIPPED')),
    attempts INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL,
    sent_at TIMESTAMP,
    telegram_message_id INTEGER,
    CHECK ((recipient_member_id IS NULL AND recipient_key = 0) OR recipient_key = recipient_member_id),
    UNIQUE (household_id, kind, event_key, recipient_key)
);
