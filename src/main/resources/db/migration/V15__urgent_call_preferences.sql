ALTER TABLE social_event ADD COLUMN private_requested BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE social_urgent_recipient (
    event_id BIGINT NOT NULL REFERENCES social_event(id),
    member_id BIGINT NOT NULL REFERENCES member(id),
    PRIMARY KEY (event_id, member_id)
);

CREATE TABLE private_bot_start (
    telegram_user_id BIGINT PRIMARY KEY,
    private_chat_id BIGINT NOT NULL UNIQUE,
    first_started_at TIMESTAMP NOT NULL,
    CHECK (telegram_user_id = private_chat_id)
);

CREATE TABLE member_private_opt_in (
    member_id BIGINT PRIMARY KEY REFERENCES member(id),
    private_chat_id BIGINT NOT NULL REFERENCES private_bot_start(private_chat_id),
    enabled BOOLEAN NOT NULL,
    updated_at TIMESTAMP NOT NULL
);
