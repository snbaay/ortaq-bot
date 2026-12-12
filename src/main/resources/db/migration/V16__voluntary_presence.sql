CREATE TABLE presence_status (
    household_id BIGINT NOT NULL REFERENCES household(id) ON DELETE CASCADE,
    member_id BIGINT NOT NULL REFERENCES member(id) ON DELETE CASCADE,
    status VARCHAR(8) NOT NULL CHECK (status IN ('HOME', 'AWAY')),
    expires_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    PRIMARY KEY (household_id, member_id)
);

CREATE INDEX idx_presence_expiry ON presence_status(expires_at);
