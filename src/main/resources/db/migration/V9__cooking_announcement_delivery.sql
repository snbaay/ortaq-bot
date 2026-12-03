ALTER TABLE cooking_event ADD COLUMN announcement_message_id INTEGER;
ALTER TABLE cooking_event ADD COLUMN announcement_attempts INTEGER NOT NULL DEFAULT 0;
ALTER TABLE cooking_event ADD COLUMN next_announcement_at TIMESTAMP;
