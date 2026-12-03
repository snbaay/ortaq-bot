CREATE TABLE household_settings (
    household_id BIGINT PRIMARY KEY REFERENCES household(id),
    manager_member_id BIGINT REFERENCES member(id),
    version INTEGER NOT NULL DEFAULT 0
);
