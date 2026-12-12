-- EF-10 (1/3): funds (derived reserves of money) and the history of their targets / renewals. Additive: new tables only, no change to existing tables or rows, no backfill.
-- A fund is NOT money: its balance is never stored, it is the sum of its ACTIVE movements (V44). Re-runnable: every statement guards on existence.
-- Every compound CHECK is written as "(expr) IS TRUE" so a NULL operand can never make the predicate UNKNOWN (accepted by PostgreSQL).
CREATE TABLE IF NOT EXISTS funds (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    name VARCHAR(120) NOT NULL,
    normalized_name VARCHAR(120) NOT NULL,
    kind VARCHAR(20) NOT NULL,
    scope VARCHAR(20) NOT NULL,
    owner_participant_id BIGINT NULL,
    held_financial_account_id BIGINT NULL,
    target_amount NUMERIC(19, 2) NULL,
    target_date DATE NULL,
    target_date_precision VARCHAR(10) NOT NULL DEFAULT 'NONE',
    recurrence_months INTEGER NULL,
    expected_amount NUMERIC(19, 2) NULL,
    state VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    notes VARCHAR(1000) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    renewal_count INTEGER NOT NULL DEFAULT 0,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    closed_at TIMESTAMPTZ NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    CONSTRAINT uq_funds_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_funds_account FOREIGN KEY (account_id) REFERENCES accounts (id) ON DELETE RESTRICT,
    CONSTRAINT fk_funds_owner FOREIGN KEY (account_id, owner_participant_id) REFERENCES account_participants (account_id, participant_id) ON DELETE RESTRICT,
    CONSTRAINT fk_funds_held_account FOREIGN KEY (account_id, held_financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_funds_kind CHECK ((kind IN ('FUTURE_EXPENSE', 'RECURRING', 'CONTINGENCY')) IS TRUE),
    CONSTRAINT chk_funds_scope CHECK ((scope IN ('FAMILY', 'INDIVIDUAL')) IS TRUE),
    CONSTRAINT chk_funds_owner CHECK (((scope = 'FAMILY' AND owner_participant_id IS NULL) OR (scope = 'INDIVIDUAL' AND owner_participant_id IS NOT NULL)) IS TRUE),
    CONSTRAINT chk_funds_state CHECK ((state IN ('ACTIVE', 'CLOSED', 'ARCHIVED')) IS TRUE),
    CONSTRAINT chk_funds_precision CHECK ((target_date_precision IN ('EXACT', 'MONTH', 'NONE')) IS TRUE),
    CONSTRAINT chk_funds_target_date CHECK (((target_date_precision = 'NONE' AND target_date IS NULL) OR (target_date_precision <> 'NONE' AND target_date IS NOT NULL)) IS TRUE),
    CONSTRAINT chk_funds_target_amount CHECK ((target_amount IS NULL OR (target_amount > 0 AND target_amount < 1000000000000000)) IS TRUE),
    CONSTRAINT chk_funds_recurring CHECK (((kind = 'RECURRING' AND expected_amount IS NOT NULL AND expected_amount > 0 AND expected_amount < 1000000000000000 AND recurrence_months BETWEEN 1 AND 120
                                            AND target_amount = expected_amount AND target_date IS NOT NULL)
                                           OR (kind <> 'RECURRING' AND expected_amount IS NULL AND recurrence_months IS NULL)) IS TRUE),
    CONSTRAINT chk_funds_name CHECK ((char_length(btrim(name)) > 0 AND char_length(btrim(normalized_name)) > 0) IS TRUE),
    CONSTRAINT chk_funds_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_funds_counters CHECK ((version >= 0 AND renewal_count >= 0) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_funds_key ON funds (account_id, idempotency_key);
CREATE UNIQUE INDEX IF NOT EXISTS uq_funds_live_name ON funds (account_id, normalized_name) WHERE state <> 'ARCHIVED';
CREATE INDEX IF NOT EXISTS idx_funds_account_state ON funds (account_id, state);
CREATE INDEX IF NOT EXISTS idx_funds_held_account ON funds (account_id, held_financial_account_id) WHERE held_financial_account_id IS NOT NULL;

-- History of the targets of a fund: every renewal (new goal / due date, keeping movements and the remaining balance) and every adjustment of the target keeps the previous
-- values, the balance at that moment, the reason and who did it. Rows are immutable (trigger below).
CREATE TABLE IF NOT EXISTS fund_target_history (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    fund_id BIGINT NOT NULL,
    change_type VARCHAR(20) NOT NULL,
    sequence_number INTEGER NOT NULL,
    previous_target_amount NUMERIC(19, 2) NULL,
    previous_target_date DATE NULL,
    previous_target_date_precision VARCHAR(10) NOT NULL,
    previous_expected_amount NUMERIC(19, 2) NULL,
    previous_recurrence_months INTEGER NULL,
    previous_state VARCHAR(20) NOT NULL,
    new_target_amount NUMERIC(19, 2) NULL,
    new_target_date DATE NULL,
    new_target_date_precision VARCHAR(10) NOT NULL,
    new_expected_amount NUMERIC(19, 2) NULL,
    new_recurrence_months INTEGER NULL,
    balance_at_change NUMERIC(19, 2) NOT NULL,
    reason VARCHAR(500) NULL,
    idempotency_key VARCHAR(100) NULL,
    request_hash VARCHAR(64) NULL,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    changed_by BIGINT NULL,
    CONSTRAINT fk_fund_target_history_fund FOREIGN KEY (account_id, fund_id) REFERENCES funds (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_fund_target_history_type CHECK ((change_type IN ('RENEWAL', 'ADJUSTMENT')) IS TRUE),
    CONSTRAINT chk_fund_target_history_key CHECK ((idempotency_key IS NULL OR char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_fund_target_history_key ON fund_target_history (account_id, fund_id, idempotency_key) WHERE idempotency_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_fund_target_history_fund ON fund_target_history (account_id, fund_id, id);

CREATE OR REPLACE FUNCTION fund_target_history_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'fund_target_history rows are immutable (trg_fund_target_history_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_fund_target_history_immutable';
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_fund_target_history_immutable ON fund_target_history;
CREATE TRIGGER trg_fund_target_history_immutable BEFORE UPDATE OR DELETE ON fund_target_history FOR EACH ROW EXECUTE FUNCTION fund_target_history_immutable();
