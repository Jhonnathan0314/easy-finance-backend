-- EF-11 (3/4): movements of a card that are NOT recorded as an expense (interest, fees, insurance, taxes, refunds, reversals), statement reconciliations and the two optional
-- references of EF-10 (fund -> card, withdrawal -> card payment). Additive: two new tables + NULLABLE columns on funds / fund_movements (NULL on every existing row, no backfill; the previous
-- application image ignores them). Re-runnable: every statement guards on existence.
-- recording_mode: NEW_CHARGE = a new card movement (charge: + liability and cost / consumption; credit: - liability); CLASSIFY_EXISTING_EXPENSE = the charge is ALREADY an expense of the card
-- (card liability v2): it adds no liability and no cash, it only reclassifies up to its amount the consumption of that expense into the class of the kind (accumulated, guarded).
CREATE TABLE IF NOT EXISTS card_movements (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    financial_account_id BIGINT NOT NULL,
    kind VARCHAR(20) NOT NULL,
    direction VARCHAR(10) NOT NULL,
    recording_mode VARCHAR(30) NOT NULL DEFAULT 'NEW_CHARGE',
    amount NUMERIC(19, 2) NOT NULL,
    movement_date DATE NOT NULL,
    expense_id BIGINT NULL,
    reversed_kind VARCHAR(20) NULL,
    statement_id BIGINT NULL,
    description VARCHAR(300) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    cancel_reason VARCHAR(500) NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    CONSTRAINT uq_card_movements_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_card_movements_fa FOREIGN KEY (account_id, financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_card_movements_expense FOREIGN KEY (account_id, expense_id) REFERENCES expenses (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_card_movements_statement FOREIGN KEY (account_id, statement_id) REFERENCES card_statements (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_card_movements_kind CHECK ((kind IN ('INTEREST', 'LATE_INTEREST', 'FEE', 'INSURANCE', 'TAX', 'REFUND', 'CHARGE_REVERSAL', 'OTHER_CHARGE', 'OTHER_CREDIT')) IS TRUE),
    CONSTRAINT chk_card_movements_direction CHECK (((kind IN ('INTEREST', 'LATE_INTEREST', 'FEE', 'INSURANCE', 'TAX', 'OTHER_CHARGE') AND direction = 'CHARGE')
                                                   OR (kind IN ('REFUND', 'CHARGE_REVERSAL', 'OTHER_CREDIT') AND direction = 'CREDIT')) IS TRUE),
    CONSTRAINT chk_card_movements_mode CHECK ((recording_mode IN ('NEW_CHARGE', 'CLASSIFY_EXISTING_EXPENSE')) IS TRUE),
    CONSTRAINT chk_card_movements_classify CHECK ((recording_mode = 'NEW_CHARGE' OR (direction = 'CHARGE' AND expense_id IS NOT NULL)) IS TRUE),
    CONSTRAINT chk_card_movements_expense CHECK (((kind = 'REFUND' AND expense_id IS NOT NULL) OR (kind <> 'REFUND' AND (recording_mode = 'CLASSIFY_EXISTING_EXPENSE' OR expense_id IS NULL))) IS TRUE),
    CONSTRAINT chk_card_movements_reversal CHECK (((kind = 'CHARGE_REVERSAL' AND reversed_kind IN ('INTEREST', 'LATE_INTEREST', 'FEE', 'INSURANCE', 'TAX', 'OTHER_CHARGE')) OR (kind <> 'CHARGE_REVERSAL' AND reversed_kind IS NULL)) IS TRUE),
    CONSTRAINT chk_card_movements_amount CHECK ((amount > 0 AND amount < 1000000000000000) IS TRUE),
    CONSTRAINT chk_card_movements_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_card_movements_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_card_movements_cancel CHECK (((status = 'ACTIVE' AND cancelled_at IS NULL AND cancel_reason IS NULL) OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND cancel_reason IS NOT NULL)) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_card_movements_key ON card_movements (account_id, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_card_movements_card ON card_movements (account_id, financial_account_id, status, movement_date);
CREATE INDEX IF NOT EXISTS idx_card_movements_expense ON card_movements (account_id, expense_id) WHERE expense_id IS NOT NULL;

CREATE OR REPLACE FUNCTION card_movements_immutable() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'card movements cannot be deleted, cancel them (trg_card_movements_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_card_movements_immutable';
    END IF;
    IF (NEW.account_id, NEW.financial_account_id, NEW.kind, NEW.direction, NEW.recording_mode, NEW.amount, NEW.movement_date, NEW.expense_id, NEW.reversed_kind, NEW.statement_id, NEW.description, NEW.idempotency_key, NEW.request_hash)
       IS DISTINCT FROM (OLD.account_id, OLD.financial_account_id, OLD.kind, OLD.direction, OLD.recording_mode, OLD.amount, OLD.movement_date, OLD.expense_id, OLD.reversed_kind, OLD.statement_id, OLD.description, OLD.idempotency_key, OLD.request_hash)
       OR (OLD.status = 'CANCELLED' AND NEW.status <> 'CANCELLED') THEN
        RAISE EXCEPTION 'card movements are immutable: only ACTIVE -> CANCELLED is allowed (trg_card_movements_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_card_movements_immutable';
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_card_movements_immutable ON card_movements;
CREATE TRIGGER trg_card_movements_immutable BEFORE UPDATE OR DELETE ON card_movements FOR EACH ROW EXECUTE FUNCTION card_movements_immutable();

-- Reconciliation of a declared statement against the calculated figures, component by component. It NEVER creates or modifies an expense, a payment or an adjustment.
-- movements_hash covers everything the calculated side depends on (opening, card charges / credits / payments of the period, installment payments, terms, the statement itself): it is STALE when it changes.
CREATE TABLE IF NOT EXISTS card_statement_reconciliations (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    financial_account_id BIGINT NOT NULL,
    statement_id BIGINT NOT NULL,
    comparison_json JSONB NOT NULL,
    causes_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    total_difference NUMERIC(19, 2) NOT NULL,
    explained_amount NUMERIC(19, 2) NOT NULL DEFAULT 0,
    unexplained NUMERIC(19, 2) NOT NULL,
    movements_hash VARCHAR(64) NOT NULL,
    completeness VARCHAR(20) NOT NULL,
    limitations_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    status VARCHAR(30) NOT NULL,
    note VARCHAR(1000) NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    CONSTRAINT uq_card_statement_reconciliations_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_card_statement_reconciliations_fa FOREIGN KEY (account_id, financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_card_statement_reconciliations_statement FOREIGN KEY (account_id, statement_id) REFERENCES card_statements (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_card_statement_reconciliations_status CHECK ((status IN ('MATCHED', 'DIFFERENCE_EXPLAINED', 'DIFFERENCE_OPEN')) IS TRUE),
    CONSTRAINT chk_card_statement_reconciliations_completeness CHECK ((completeness IN ('COMPLETE', 'PARTIAL')) IS TRUE),
    CONSTRAINT chk_card_statement_reconciliations_hash CHECK ((movements_hash ~ '^[0-9a-f]{64}$') IS TRUE),
    CONSTRAINT chk_card_statement_reconciliations_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_card_statement_reconciliations_key ON card_statement_reconciliations (account_id, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_card_statement_reconciliations_statement ON card_statement_reconciliations (account_id, statement_id, id);

CREATE OR REPLACE FUNCTION card_statement_reconciliations_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'card statement reconciliations are immutable (trg_card_statement_reconciliations_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_card_statement_reconciliations_immutable';
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_card_statement_reconciliations_immutable ON card_statement_reconciliations;
CREATE TRIGGER trg_card_statement_reconciliations_immutable BEFORE UPDATE OR DELETE ON card_statement_reconciliations FOR EACH ROW EXECUTE FUNCTION card_statement_reconciliations_immutable();

-- EF-10 extension (additive, nullable): a FUTURE_EXPENSE fund may be flagged as the reserve for paying a card; its WITHDRAWAL may reference the LIABILITY_PAYMENT it releases the reserve for
-- (accumulated amount <= amount of the payment, guarded by the application under FOR UPDATE). A withdrawal never moves money: it only releases the reserve.
ALTER TABLE funds ADD COLUMN IF NOT EXISTS card_financial_account_id BIGINT NULL;
ALTER TABLE fund_movements ADD COLUMN IF NOT EXISTS card_payment_transfer_id BIGINT NULL;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_funds_card_account') THEN
        ALTER TABLE funds ADD CONSTRAINT fk_funds_card_account FOREIGN KEY (account_id, card_financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_fund_movements_card_payment') THEN
        ALTER TABLE fund_movements ADD CONSTRAINT fk_fund_movements_card_payment FOREIGN KEY (account_id, card_payment_transfer_id) REFERENCES account_transfers (account_id, id) ON DELETE RESTRICT;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_fund_movements_card_payment') THEN
        ALTER TABLE fund_movements ADD CONSTRAINT chk_fund_movements_card_payment CHECK ((card_payment_transfer_id IS NULL OR (movement_type = 'WITHDRAWAL' AND transfer_id IS NULL AND expense_id IS NULL)) IS TRUE);
    END IF;
END
$$;
CREATE INDEX IF NOT EXISTS idx_funds_card_account ON funds (account_id, card_financial_account_id) WHERE card_financial_account_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_fund_movements_card_payment ON fund_movements (account_id, card_payment_transfer_id) WHERE card_payment_transfer_id IS NOT NULL;

-- the immutability backstop of fund movements now also covers the new column (the previous image never writes it: NULL stays NULL)
CREATE OR REPLACE FUNCTION fund_movements_immutable() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'fund movements cannot be deleted, cancel them (trg_fund_movements_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_fund_movements_immutable';
    END IF;
    IF (NEW.account_id, NEW.fund_id, NEW.movement_type, NEW.amount, NEW.movement_date, NEW.funding_mode, NEW.transfer_id, NEW.expense_id, NEW.participant_id, NEW.replaces_movement_id, NEW.idempotency_key, NEW.request_hash, NEW.card_payment_transfer_id)
       IS DISTINCT FROM (OLD.account_id, OLD.fund_id, OLD.movement_type, OLD.amount, OLD.movement_date, OLD.funding_mode, OLD.transfer_id, OLD.expense_id, OLD.participant_id, OLD.replaces_movement_id, OLD.idempotency_key, OLD.request_hash, OLD.card_payment_transfer_id)
       OR (OLD.status = 'CANCELLED' AND NEW.status <> 'CANCELLED') THEN
        RAISE EXCEPTION 'fund movements are immutable: only ACTIVE -> CANCELLED is allowed (trg_fund_movements_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_fund_movements_immutable';
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;
