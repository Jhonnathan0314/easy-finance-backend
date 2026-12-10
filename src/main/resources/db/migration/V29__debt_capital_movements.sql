-- EF-05: capital movements (initial principal and additional disbursements) of INTEREST_ONLY debts. Additive, no backfill.
-- idempotency_key protects POST /capital-movements from duplicates. The API REQUIRES it (8-100 chars) for every additional
-- disbursement; the column stays nullable ONLY because the INITIAL_PRINCIPAL movement is generated internally in the same
-- transaction as the debt (there is no client retry to protect) and carries NULL. The partial unique index ignores NULLs.
-- cash_effect is restricted to 'NONE' in this phase: capital movements never touch cash. EF-09 will extend this CHECK
-- (and add the date/precision requirements) together with full support for cash inflows.
CREATE TABLE debt_capital_movements (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    debt_id BIGINT NOT NULL,
    movement_type VARCHAR(30) NOT NULL,
    amount NUMERIC(19, 2) NOT NULL,
    currency VARCHAR(3) NOT NULL DEFAULT 'COP',
    movement_date DATE NULL,
    date_precision VARCHAR(20) NOT NULL DEFAULT 'UNKNOWN',
    cash_effect VARCHAR(20) NOT NULL DEFAULT 'NONE',
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    notes VARCHAR(1000) NULL,
    idempotency_key VARCHAR(100) NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    CONSTRAINT uq_debt_capital_movements_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_debt_capital_movements_account_debt FOREIGN KEY (account_id, debt_id) REFERENCES debts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_debt_capital_movements_type CHECK (movement_type IN ('INITIAL_PRINCIPAL', 'ADDITIONAL_DISBURSEMENT')),
    CONSTRAINT chk_debt_capital_movements_amount CHECK (amount > 0),
    CONSTRAINT chk_debt_capital_movements_currency CHECK (currency = 'COP'),
    CONSTRAINT chk_debt_capital_movements_precision CHECK (date_precision IN ('EXACT', 'APPROXIMATE', 'UNKNOWN')),
    CONSTRAINT chk_debt_capital_movements_cash_effect CHECK (cash_effect = 'NONE'),
    CONSTRAINT chk_debt_capital_movements_status CHECK (status IN ('ACTIVE', 'CANCELLED')),
    CONSTRAINT chk_debt_capital_movements_exact_date CHECK (date_precision <> 'EXACT' OR movement_date IS NOT NULL),
    CONSTRAINT chk_debt_capital_movements_idempotency_key CHECK (idempotency_key IS NULL OR char_length(idempotency_key) BETWEEN 8 AND 100)
);

CREATE UNIQUE INDEX uq_debt_capital_movements_active_initial
    ON debt_capital_movements (account_id, debt_id)
    WHERE movement_type = 'INITIAL_PRINCIPAL' AND status = 'ACTIVE';
CREATE INDEX idx_debt_capital_movements_account_debt_status ON debt_capital_movements (account_id, debt_id, status);

CREATE UNIQUE INDEX uq_debt_capital_movements_idempotency_key
    ON debt_capital_movements (account_id, debt_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;
