-- EF-12 (2/3): capitalizations (a user decision per expense: ACQUISITION / IMPROVEMENT reclassify consumption; MAINTENANCE only associates) and disposals (sales that REFERENCE existing incomes).
-- Additive: new tables only. Nothing here creates an expense, an income or a cash movement: it only REFERENCES existing records (reclassification by verified reference).
-- Records are immutable (asset_records_immutable, V50): ACTIVE -> CANCELLED only. Re-runnable.
CREATE TABLE IF NOT EXISTS asset_capitalizations (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    asset_id BIGINT NOT NULL,
    treatment VARCHAR(20) NOT NULL,
    expense_id BIGINT NOT NULL,
    amount NUMERIC(19, 2) NOT NULL,
    capitalization_date DATE NOT NULL,
    reason VARCHAR(500) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    cancel_reason VARCHAR(500) NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    replaces_capitalization_id BIGINT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    CONSTRAINT uq_asset_capitalizations_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_asset_capitalizations_asset FOREIGN KEY (account_id, asset_id) REFERENCES assets (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_asset_capitalizations_expense FOREIGN KEY (account_id, expense_id) REFERENCES expenses (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_asset_capitalizations_replaces FOREIGN KEY (account_id, replaces_capitalization_id) REFERENCES asset_capitalizations (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_asset_capitalizations_treatment CHECK ((treatment IN ('ACQUISITION', 'IMPROVEMENT', 'MAINTENANCE')) IS TRUE),
    CONSTRAINT chk_asset_capitalizations_amount CHECK ((amount > 0 AND amount < 1000000000000000) IS TRUE),
    CONSTRAINT chk_asset_capitalizations_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_asset_capitalizations_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_asset_capitalizations_cancel CHECK (((status = 'ACTIVE' AND cancelled_at IS NULL AND cancel_reason IS NULL) OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND cancel_reason IS NOT NULL)) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_asset_capitalizations_key ON asset_capitalizations (account_id, asset_id, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_asset_capitalizations_asset ON asset_capitalizations (account_id, asset_id, status, capitalization_date);
CREATE INDEX IF NOT EXISTS idx_asset_capitalizations_expense ON asset_capitalizations (account_id, expense_id) WHERE status = 'ACTIVE';

-- Sale of (part of) an asset. carrying_value is FROZEN at registration (last ACTIVE valuation <= disposal_date x disposed share of the percent in force); proceeds = sum of the referenced incomes.
-- recovery_of_value = LEAST(proceeds, carrying_value); gain_loss = proceeds - carrying_value (non operating, not consumption).
CREATE TABLE IF NOT EXISTS asset_disposals (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    asset_id BIGINT NOT NULL,
    disposal_date DATE NOT NULL,
    percent_before NUMERIC(6, 3) NOT NULL,
    disposed_percent NUMERIC(6, 3) NOT NULL,
    valuation_id BIGINT NOT NULL,
    valuation_amount NUMERIC(19, 2) NOT NULL,
    carrying_value NUMERIC(19, 2) NOT NULL,
    proceeds_amount NUMERIC(19, 2) NOT NULL,
    recovery_of_value NUMERIC(19, 2) NOT NULL,
    gain_loss NUMERIC(19, 2) NOT NULL,
    notes VARCHAR(500) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    cancel_reason VARCHAR(500) NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    CONSTRAINT uq_asset_disposals_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_asset_disposals_asset FOREIGN KEY (account_id, asset_id) REFERENCES assets (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_asset_disposals_valuation FOREIGN KEY (account_id, valuation_id) REFERENCES asset_valuations (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_asset_disposals_percent CHECK ((disposed_percent > 0 AND disposed_percent <= percent_before AND percent_before <= 100) IS TRUE),
    CONSTRAINT chk_asset_disposals_amounts CHECK ((valuation_amount >= 0 AND carrying_value >= 0 AND proceeds_amount > 0 AND recovery_of_value >= 0 AND recovery_of_value <= proceeds_amount) IS TRUE),
    CONSTRAINT chk_asset_disposals_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_asset_disposals_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_asset_disposals_cancel CHECK (((status = 'ACTIVE' AND cancelled_at IS NULL AND cancel_reason IS NULL) OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND cancel_reason IS NOT NULL)) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_asset_disposals_key ON asset_disposals (account_id, asset_id, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_asset_disposals_asset ON asset_disposals (account_id, asset_id, status, disposal_date);

-- Incomes a disposal reclassifies (from operating income to disinvestment). A row only counts while its disposal is ACTIVE (join). Immutable: the amounts never change.
CREATE TABLE IF NOT EXISTS asset_disposal_incomes (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    disposal_id BIGINT NOT NULL,
    income_id BIGINT NOT NULL,
    amount NUMERIC(19, 2) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_asset_disposal_incomes_disposal FOREIGN KEY (account_id, disposal_id) REFERENCES asset_disposals (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_asset_disposal_incomes_income FOREIGN KEY (account_id, income_id) REFERENCES incomes (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_asset_disposal_incomes UNIQUE (account_id, disposal_id, income_id),
    CONSTRAINT chk_asset_disposal_incomes_amount CHECK ((amount > 0 AND amount < 1000000000000000) IS TRUE)
);
CREATE INDEX IF NOT EXISTS idx_asset_disposal_incomes_income ON asset_disposal_incomes (account_id, income_id);

CREATE OR REPLACE FUNCTION asset_disposal_incomes_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'asset_disposal_incomes rows are immutable (trg_asset_disposal_incomes_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_asset_disposal_incomes_immutable';
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_asset_disposal_incomes_immutable ON asset_disposal_incomes;
CREATE TRIGGER trg_asset_disposal_incomes_immutable BEFORE UPDATE OR DELETE ON asset_disposal_incomes FOR EACH ROW EXECUTE FUNCTION asset_disposal_incomes_immutable();
DROP TRIGGER IF EXISTS trg_asset_capitalizations_immutable ON asset_capitalizations;
CREATE TRIGGER trg_asset_capitalizations_immutable BEFORE UPDATE OR DELETE ON asset_capitalizations FOR EACH ROW EXECUTE FUNCTION asset_records_immutable();
DROP TRIGGER IF EXISTS trg_asset_disposals_immutable ON asset_disposals;
CREATE TRIGGER trg_asset_disposals_immutable BEFORE UPDATE OR DELETE ON asset_disposals FOR EACH ROW EXECUTE FUNCTION asset_records_immutable();

ALTER TABLE asset_ownership_versions DROP CONSTRAINT IF EXISTS fk_asset_ownership_disposal;
ALTER TABLE asset_ownership_versions ADD CONSTRAINT fk_asset_ownership_disposal FOREIGN KEY (account_id, disposal_id) REFERENCES asset_disposals (account_id, id) ON DELETE RESTRICT;
