ALTER TABLE social_event ADD COLUMN cooking_event_id BIGINT UNIQUE REFERENCES cooking_event(id);
