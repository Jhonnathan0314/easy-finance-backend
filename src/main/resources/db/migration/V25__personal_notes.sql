CREATE TABLE personal_notes (
    user_id BIGINT PRIMARY KEY,
    content TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    CONSTRAINT fk_personal_notes_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
);
