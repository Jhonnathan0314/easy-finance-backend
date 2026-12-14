-- EF-18 is additive. No historical movements, alerts or recurrence rules are backfilled.
CREATE TABLE IF NOT EXISTS recurrence_rules (
    id BIGSERIAL PRIMARY KEY, account_id BIGINT NOT NULL, participant_id BIGINT NULL,
    kind VARCHAR(20) NOT NULL, description VARCHAR(200) NOT NULL, amount NUMERIC(19,2) NOT NULL,
    currency VARCHAR(3) NOT NULL DEFAULT 'COP', category_id BIGINT NULL, payment_method_id BIGINT NULL,
    financial_account_id BIGINT NULL, frequency VARCHAR(20) NOT NULL, day_spec VARCHAR(40) NOT NULL,
    start_on DATE NOT NULL, end_on DATE NULL, timezone VARCHAR(64) NOT NULL DEFAULT 'America/Bogota',
    state VARCHAR(20) NOT NULL DEFAULT 'ACTIVE', version BIGINT NOT NULL DEFAULT 0,
    idempotency_key VARCHAR(100) NOT NULL, request_hash VARCHAR(64) NOT NULL,
    created_by BIGINT NULL, updated_by BIGINT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(), updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_recurrence_kind CHECK (kind IN ('INCOME','EXPENSE')),
    CONSTRAINT chk_recurrence_frequency CHECK (frequency IN ('CYCLE','WEEKLY','BIWEEKLY','MONTHLY','QUARTERLY','YEARLY')),
    CONSTRAINT chk_recurrence_state CHECK (state IN ('ACTIVE','PAUSED','CLOSED')),
    CONSTRAINT chk_recurrence_amount CHECK (amount > 0), CONSTRAINT chk_recurrence_dates CHECK (end_on IS NULL OR end_on >= start_on),
    CONSTRAINT uq_recurrence_account_id UNIQUE (account_id, id),
    CONSTRAINT fk_recurrence_account FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE,
    CONSTRAINT fk_recurrence_participant FOREIGN KEY (account_id, participant_id) REFERENCES account_participants(account_id, participant_id) ON DELETE RESTRICT
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_recurrence_account_key ON recurrence_rules(account_id, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_recurrence_active ON recurrence_rules(account_id, state, start_on);

CREATE TABLE IF NOT EXISTS recurrence_occurrences (
    id BIGSERIAL PRIMARY KEY, account_id BIGINT NOT NULL, rule_id BIGINT NOT NULL, occurrence_key VARCHAR(80) NOT NULL,
    scheduled_on DATE NOT NULL, amount NUMERIC(19,2) NOT NULL, state VARCHAR(30) NOT NULL DEFAULT 'PLANNED',
    linked_record_type VARCHAR(40) NULL, linked_record_id BIGINT NULL, source_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(), updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_occurrence_rule_key UNIQUE (account_id, rule_id, occurrence_key),
    CONSTRAINT chk_occurrence_state CHECK (state IN ('PLANNED','DUE','SKIPPED','CANCELLED','CONFIRMED_EXTERNALLY')),
    CONSTRAINT fk_occurrence_rule FOREIGN KEY (account_id, rule_id) REFERENCES recurrence_rules(account_id, id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_occurrences_due ON recurrence_occurrences(account_id, scheduled_on, state);

CREATE TABLE IF NOT EXISTS financial_alerts (
    id BIGSERIAL PRIMARY KEY, account_id BIGINT NOT NULL, kind VARCHAR(40) NOT NULL, source_type VARCHAR(50) NOT NULL,
    source_id BIGINT NULL, occurrence_key VARCHAR(80) NULL, source_revision VARCHAR(128) NULL,
    severity VARCHAR(20) NOT NULL DEFAULT 'INFO', basis VARCHAR(20) NOT NULL DEFAULT 'CONFIRMED',
    title VARCHAR(200) NOT NULL, details TEXT NULL, due_at TIMESTAMPTZ NULL, dedup_key VARCHAR(300) NOT NULL,
    content_hash VARCHAR(64) NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_alert_dedup UNIQUE (account_id, dedup_key), CONSTRAINT fk_alert_account FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE,
    CONSTRAINT chk_alert_severity CHECK (severity IN ('INFO','WARNING','CRITICAL')), CONSTRAINT chk_alert_basis CHECK (basis IN ('CONFIRMED','ESTIMATED','UNKNOWN'))
);
CREATE INDEX IF NOT EXISTS idx_alerts_account_created ON financial_alerts(account_id, created_at DESC);

CREATE TABLE IF NOT EXISTS financial_alert_recipients (
    alert_id BIGINT NOT NULL REFERENCES financial_alerts(id) ON DELETE CASCADE, account_id BIGINT NOT NULL, participant_id BIGINT NOT NULL,
    state VARCHAR(20) NOT NULL DEFAULT 'UNREAD', snoozed_until DATE NULL, read_at TIMESTAMPTZ NULL, dismissed_at TIMESTAMPTZ NULL,
    PRIMARY KEY (alert_id, participant_id), CONSTRAINT fk_alert_recipient_member FOREIGN KEY (account_id, participant_id) REFERENCES account_participants(account_id, participant_id) ON DELETE CASCADE,
    CONSTRAINT chk_alert_recipient_state CHECK (state IN ('UNREAD','READ','SNOOZED','DISMISSED','RESOLVED'))
);
CREATE INDEX IF NOT EXISTS idx_alert_recipient_page ON financial_alert_recipients(account_id, participant_id, state, alert_id DESC);

CREATE TABLE IF NOT EXISTS alert_preferences (
    account_id BIGINT NOT NULL, participant_id BIGINT NOT NULL, enabled BOOLEAN NOT NULL DEFAULT TRUE,
    due_days_before INTEGER NOT NULL DEFAULT 3, budget_threshold_percent NUMERIC(7,2) NULL, budget_threshold_amount NUMERIC(19,2) NULL,
    digest_frequency VARCHAR(20) NOT NULL DEFAULT 'NONE', updated_by BIGINT NULL, updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (account_id, participant_id), CONSTRAINT fk_alert_preferences_member FOREIGN KEY (account_id, participant_id) REFERENCES account_participants(account_id, participant_id) ON DELETE CASCADE,
    CONSTRAINT chk_alert_digest CHECK (digest_frequency IN ('NONE','DAILY','CYCLE')), CONSTRAINT chk_alert_due_days CHECK (due_days_before BETWEEN 0 AND 60)
);

ALTER TABLE receivable_idempotency_keys DROP CONSTRAINT IF EXISTS chk_receivable_idempotency_operation;
ALTER TABLE receivable_idempotency_keys ADD CONSTRAINT chk_receivable_idempotency_operation CHECK (operation IN (
 'CREATE_COUNTERPARTY','DEACTIVATE_COUNTERPARTY','REACTIVATE_COUNTERPARTY','CREATE_RECEIVABLE','CANCEL_RECEIVABLE','REGISTER_MOVEMENT','CANCEL_MOVEMENT','REPLACE_MOVEMENT','REGISTER_TERMS','VOID_TERMS',
 'CREATE_EXPENSE','CREATE_INSTALLMENT_EXPENSE','DUPLICATE_EXPENSE','UPDATE_EXPENSE','CANCEL_EXPENSE','CREATE_INCOME','DUPLICATE_INCOME','UPDATE_INCOME','CANCEL_INCOME','REGISTER_DEBT_PAYMENT','UPDATE_DEBT_PAYMENT','CANCEL_DEBT_PAYMENT',
 'CREATE_DEBT','CANCEL_DEBT','UPDATE_BUDGET','CREATE_CATEGORY','UPDATE_CATEGORY','DEACTIVATE_CATEGORY','CREATE_RECURRENCE','UPDATE_RECURRENCE','REFRESH_ALERTS','UPDATE_ALERT','CONFIRM_OCCURRENCE'));
ALTER TABLE receivable_idempotency_keys DROP CONSTRAINT IF EXISTS chk_receivable_idempotency_resource;
ALTER TABLE receivable_idempotency_keys ADD CONSTRAINT chk_receivable_idempotency_resource CHECK ((resource_type IS NULL AND resource_id IS NULL) OR (resource_type IS NOT NULL AND resource_id IS NOT NULL AND resource_id > 0 AND resource_type IN ('COUNTERPARTY','RECEIVABLE','RECEIVABLE_MOVEMENT','RECEIVABLE_TERMS','EXPENSE','INCOME','DEBT_PAYMENT','DEBT','BUDGET','CATEGORY','RECURRENCE','ALERT','OCCURRENCE')));
