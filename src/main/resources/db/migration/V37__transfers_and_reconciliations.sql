-- EF-08 (2/3): transfers between financial accounts and balance reconciliations. Additive: new tables only, no change to existing tables or rows.
-- A transfer creates NO row in expenses/incomes (net effect zero on the financial net worth). A reconciliation compares a declared balance with the
-- computed one and NEVER creates an adjustment. Re-runnable: every statement guards on existence.
CREATE TABLE IF NOT EXISTS account_transfers (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    from_financial_account_id BIGINT NOT NULL,
    to_financial_account_id BIGINT NOT NULL,
    amount NUMERIC(19, 2) NOT NULL,
    transfer_date DATE NOT NULL,
    transfer_kind VARCHAR(20) NOT NULL,
    transfer_subtype VARCHAR(20) NULL,
    description VARCHAR(500) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    cancel_reason VARCHAR(500) NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    CONSTRAINT uq_account_transfers_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_account_transfers_from FOREIGN KEY (account_id, from_financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_account_transfers_to FOREIGN KEY (account_id, to_financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_account_transfers_amount CHECK ((amount > 0 AND amount < 1000000000000000) IS TRUE),
    CONSTRAINT chk_account_transfers_distinct CHECK ((from_financial_account_id <> to_financial_account_id) IS TRUE),
    CONSTRAINT chk_account_transfers_kind CHECK ((transfer_kind IN ('ASSET_TRANSFER', 'LIABILITY_PAYMENT')) IS TRUE),
    CONSTRAINT chk_account_transfers_subtype CHECK ((transfer_subtype IS NULL OR (transfer_subtype = 'CASH_WITHDRAWAL' AND transfer_kind = 'ASSET_TRANSFER')) IS TRUE),
    CONSTRAINT chk_account_transfers_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_account_transfers_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_account_transfers_cancel CHECK ((
        (status = 'ACTIVE' AND cancelled_at IS NULL AND cancel_reason IS NULL)
        OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND cancel_reason IS NOT NULL)) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_account_transfers_key ON account_transfers (account_id, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_account_transfers_from ON account_transfers (account_id, from_financial_account_id, transfer_date);
CREATE INDEX IF NOT EXISTS idx_account_transfers_to ON account_transfers (account_id, to_financial_account_id, transfer_date);

CREATE TABLE IF NOT EXISTS balance_reconciliations (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    financial_account_id BIGINT NOT NULL,
    as_of_date DATE NOT NULL,
    declared_balance NUMERIC(19, 2) NOT NULL,
    computed_balance NUMERIC(19, 2) NOT NULL,
    difference NUMERIC(19, 2) NOT NULL,
    unassigned_count INTEGER NOT NULL DEFAULT 0,
    unassigned_amount NUMERIC(19, 2) NOT NULL DEFAULT 0,
    movements_hash VARCHAR(64) NOT NULL,
    plan_hash VARCHAR(64) NOT NULL,
    completeness VARCHAR(30) NOT NULL,
    structural_warnings_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    data_warnings_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    status VARCHAR(30) NOT NULL,
    cause_code VARCHAR(30) NULL,
    note VARCHAR(1000) NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    explained_at TIMESTAMPTZ NULL,
    explained_by BIGINT NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    cancel_reason VARCHAR(500) NULL,
    CONSTRAINT uq_balance_reconciliations_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_balance_reconciliations_financial_account FOREIGN KEY (account_id, financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_balance_reconciliations_status CHECK ((status IN ('MATCHED', 'DIFFERENCE_OPEN', 'DIFFERENCE_EXPLAINED', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_balance_reconciliations_cause CHECK ((cause_code IS NULL OR cause_code IN ('UNREGISTERED_MOVEMENT', 'TIMING', 'BANK_FEE', 'PENDING_EF09', 'DATA_ERROR', 'OTHER')) IS TRUE),
    CONSTRAINT chk_balance_reconciliations_completeness CHECK ((completeness IN ('PARTIAL_EF09_PENDING', 'COMPLETE')) IS TRUE),
    CONSTRAINT chk_balance_reconciliations_difference CHECK ((difference = declared_balance - computed_balance) IS TRUE),
    CONSTRAINT chk_balance_reconciliations_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_balance_reconciliations_hash CHECK (((movements_hash ~ '^[0-9a-f]{64}$') AND (plan_hash ~ '^[0-9a-f]{64}$')) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_balance_reconciliations_key ON balance_reconciliations (account_id, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_balance_reconciliations_account ON balance_reconciliations (account_id, financial_account_id, as_of_date);
