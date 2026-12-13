-- EF-14: a savings goal is a profile over exactly one EF-10 fund. No second balance or movement ledger.
CREATE TABLE IF NOT EXISTS fund_goal_profiles (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    fund_id BIGINT NOT NULL,
    purpose VARCHAR(500) NULL,
    priority VARCHAR(20) NOT NULL DEFAULT 'MEDIUM',
    goal_state VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    achieved_at TIMESTAMPTZ NULL,
    closed_at TIMESTAMPTZ NULL,
    close_reason VARCHAR(500) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    CONSTRAINT uq_fund_goal_profiles_account_id_id UNIQUE (account_id, id),
    CONSTRAINT uq_fund_goal_profiles_fund UNIQUE (account_id, fund_id),
    CONSTRAINT uq_fund_goal_profiles_key UNIQUE (account_id, idempotency_key),
    CONSTRAINT fk_fund_goal_profiles_fund FOREIGN KEY (account_id, fund_id) REFERENCES funds(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_fund_goal_priority CHECK ((priority IN ('LOW','MEDIUM','HIGH','CRITICAL')) IS TRUE),
    CONSTRAINT chk_fund_goal_state CHECK ((goal_state IN ('ACTIVE','PAUSED','ACHIEVED','CLOSED')) IS TRUE),
    CONSTRAINT chk_fund_goal_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE)
);
CREATE INDEX IF NOT EXISTS idx_fund_goal_profiles_account_state ON fund_goal_profiles(account_id, goal_state, priority);

CREATE TABLE IF NOT EXISTS fund_goal_revisions (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    goal_id BIGINT NOT NULL,
    change_type VARCHAR(20) NOT NULL,
    previous_purpose VARCHAR(500) NULL,
    new_purpose VARCHAR(500) NULL,
    previous_priority VARCHAR(20) NOT NULL,
    new_priority VARCHAR(20) NOT NULL,
    previous_state VARCHAR(20) NOT NULL,
    new_state VARCHAR(20) NOT NULL,
    reason VARCHAR(500) NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    changed_by BIGINT NULL,
    CONSTRAINT fk_fund_goal_revisions_goal FOREIGN KEY (account_id, goal_id) REFERENCES fund_goal_profiles(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_fund_goal_revisions_key UNIQUE (account_id, idempotency_key),
    CONSTRAINT chk_fund_goal_revision_type CHECK ((change_type IN ('INITIAL','UPDATE','PAUSE','RESUME','ACHIEVE','CLOSE','REOPEN')) IS TRUE)
);
CREATE INDEX IF NOT EXISTS idx_fund_goal_revisions_goal ON fund_goal_revisions(account_id, goal_id, id);

CREATE OR REPLACE FUNCTION fund_goal_revisions_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'fund_goal_revisions rows are immutable (trg_fund_goal_revisions_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_fund_goal_revisions_immutable';
END
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_fund_goal_revisions_immutable ON fund_goal_revisions;
CREATE TRIGGER trg_fund_goal_revisions_immutable BEFORE UPDATE OR DELETE ON fund_goal_revisions FOR EACH ROW EXECUTE FUNCTION fund_goal_revisions_immutable();

CREATE OR REPLACE VIEW v_savings_goal_status AS
SELECT g.account_id, g.id AS goal_id, g.fund_id, g.priority, g.goal_state,
       f.target_amount, f.target_date, f.target_date_precision,
       COALESCE(b.balance, 0) AS balance,
       CASE WHEN f.target_amount IS NULL THEN NULL ELSE GREATEST(f.target_amount - COALESCE(b.balance, 0), 0) END AS shortfall,
       CASE WHEN f.target_amount IS NULL OR f.target_amount <= 0 THEN NULL ELSE COALESCE(b.balance, 0) / f.target_amount END AS coverage
FROM fund_goal_profiles g
JOIN funds f ON f.account_id = g.account_id AND f.id = g.fund_id
LEFT JOIN v_fund_balances b ON b.account_id = g.account_id AND b.fund_id = g.fund_id;
