CREATE TABLE dinner_poll (
    id VARCHAR(32) PRIMARY KEY,
    household_id BIGINT NOT NULL REFERENCES household(id),
    poll_date DATE NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    status VARCHAR(12) NOT NULL CHECK (status IN ('OPEN', 'EXPIRED', 'FAILED')),
    message_id INTEGER,
    UNIQUE (household_id, poll_date)
);

CREATE TABLE dinner_response (
    poll_id VARCHAR(32) NOT NULL REFERENCES dinner_poll(id),
    member_id BIGINT NOT NULL REFERENCES member(id),
    choice VARCHAR(12) NOT NULL CHECK (choice IN ('YES', 'NO', 'UNSURE')),
    updated_at TIMESTAMP NOT NULL,
    PRIMARY KEY (poll_id, member_id)
);
