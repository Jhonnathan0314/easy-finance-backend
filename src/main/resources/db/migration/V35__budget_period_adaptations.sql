-- COR-04B: explicit, confirmed adaptation of the period snapshot (type/start/end) of the existing budgets of an account.
-- Additive: one new table, no change to existing tables or rows. One row per APPLIED plan; UNIQUE (account_id, plan_hash) makes the apply idempotent
-- (a replay of an already applied plan hash finds its row and writes nothing). Re-runnable: every statement guards on existence.
CREATE TABLE IF NOT EXISTS budget_period_adaptations (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    plan_hash VARCHAR(64) NOT NULL,
    applied_by BIGINT NULL,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    items_count INTEGER NOT NULL,
    summary_json JSONB NOT NULL,
    CONSTRAINT fk_budget_period_adaptations_account FOREIGN KEY (account_id) REFERENCES accounts (id) ON DELETE RESTRICT,
    CONSTRAINT chk_budget_period_adaptations_hash CHECK ((plan_hash ~ '^[0-9a-f]{64}$') IS TRUE),
    CONSTRAINT chk_budget_period_adaptations_items CHECK ((items_count >= 0) IS TRUE),
    CONSTRAINT uq_budget_period_adaptations_account_hash UNIQUE (account_id, plan_hash)
);

CREATE INDEX IF NOT EXISTS idx_budget_period_adaptations_account ON budget_period_adaptations (account_id, applied_at);
