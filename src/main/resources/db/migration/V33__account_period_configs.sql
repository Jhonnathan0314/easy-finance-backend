-- EF-07 (1/2): configurable financial cycles. Additive: one new table, no change to existing tables or rows.
-- A row is a VALIDITY: from the cycle labelled (effective_year, effective_month) (its first cycle) on, the cycle starts on cycle_start_day
-- (1 = calendar month, 28 max so no month is ever too short). Label = month of closing. An account without rows keeps calendar months.
-- Re-runnable: every statement guards on existence.
CREATE TABLE IF NOT EXISTS account_period_configs (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    cycle_start_day SMALLINT NOT NULL,
    effective_year INTEGER NOT NULL,
    effective_month SMALLINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    CONSTRAINT fk_account_period_configs_account FOREIGN KEY (account_id) REFERENCES accounts (id) ON DELETE RESTRICT,
    CONSTRAINT chk_account_period_configs_day CHECK ((cycle_start_day BETWEEN 1 AND 28) IS TRUE),
    CONSTRAINT chk_account_period_configs_effective CHECK ((effective_year BETWEEN 2000 AND 2100 AND effective_month BETWEEN 1 AND 12) IS TRUE),
    CONSTRAINT uq_account_period_configs_effective UNIQUE (account_id, effective_year, effective_month)
);

CREATE INDEX IF NOT EXISTS idx_account_period_configs_account ON account_period_configs (account_id, effective_year, effective_month);
