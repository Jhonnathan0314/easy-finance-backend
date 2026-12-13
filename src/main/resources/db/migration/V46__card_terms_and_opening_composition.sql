-- EF-11 (1/4): declared card terms (versioned, never inferred) and the composition of the opening balance of a card. Additive: new tables only, no change to existing
-- tables or rows, no backfill. Re-runnable: every statement guards on existence. Every compound CHECK is "(expr) IS TRUE" so a NULL operand can never make it UNKNOWN.
-- card_terms hold DECLARED figures (credit limit, cut day, due rule, informative rates). The rates are NEVER used to compute interest.
CREATE TABLE IF NOT EXISTS card_terms (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    financial_account_id BIGINT NOT NULL,
    effective_from DATE NOT NULL,
    effective_to DATE NULL,
    credit_limit NUMERIC(19, 2) NULL,
    cut_rule VARCHAR(20) NOT NULL,
    cut_day SMALLINT NULL,
    due_rule VARCHAR(20) NOT NULL,
    due_days SMALLINT NULL,
    due_day SMALLINT NULL,
    ea_rate NUMERIC(9, 4) NULL,
    monthly_rate NUMERIC(9, 4) NULL,
    default_rate NUMERIC(9, 4) NULL,
    source VARCHAR(20) NOT NULL DEFAULT 'DECLARED',
    note VARCHAR(500) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    closed_at TIMESTAMPTZ NULL,
    closed_by BIGINT NULL,
    CONSTRAINT uq_card_terms_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_card_terms_financial_account FOREIGN KEY (account_id, financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_card_terms_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_card_terms_source CHECK ((source = 'DECLARED') IS TRUE),
    CONSTRAINT chk_card_terms_range CHECK ((effective_to IS NULL OR effective_to >= effective_from) IS TRUE),
    CONSTRAINT chk_card_terms_limit CHECK ((credit_limit IS NULL OR (credit_limit > 0 AND credit_limit < 1000000000000000)) IS TRUE),
    CONSTRAINT chk_card_terms_cut CHECK (((cut_rule = 'FIXED_DAY' AND cut_day BETWEEN 1 AND 31) OR (cut_rule = 'PER_STATEMENT' AND cut_day IS NULL)) IS TRUE),
    CONSTRAINT chk_card_terms_due CHECK (((due_rule = 'DAYS_AFTER_CUT' AND due_days BETWEEN 0 AND 90 AND due_day IS NULL)
                                          OR (due_rule = 'FIXED_DAY' AND due_day BETWEEN 1 AND 31 AND due_days IS NULL)
                                          OR (due_rule = 'PER_STATEMENT' AND due_days IS NULL AND due_day IS NULL)) IS TRUE),
    CONSTRAINT chk_card_terms_rates CHECK (((ea_rate IS NULL OR ea_rate BETWEEN 0 AND 1000) AND (monthly_rate IS NULL OR monthly_rate BETWEEN 0 AND 1000)
                                            AND (default_rate IS NULL OR default_rate BETWEEN 0 AND 1000)) IS TRUE),
    CONSTRAINT chk_card_terms_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_card_terms_key ON card_terms (account_id, idempotency_key);
CREATE UNIQUE INDEX IF NOT EXISTS uq_card_terms_open ON card_terms (account_id, financial_account_id) WHERE status = 'ACTIVE' AND effective_to IS NULL;
CREATE INDEX IF NOT EXISTS idx_card_terms_card ON card_terms (account_id, financial_account_id, effective_from);

-- Ranges of the ACTIVE versions of one card never overlap (same technique as payment_method_account_links).
CREATE OR REPLACE FUNCTION card_terms_no_overlap() RETURNS trigger AS $$
BEGIN
    IF NEW.status = 'ACTIVE' THEN
        PERFORM pg_advisory_xact_lock(hashtextextended('card_terms:' || NEW.account_id::text || ':' || NEW.financial_account_id::text, 0));
        IF EXISTS (
            SELECT 1 FROM card_terms t
            WHERE t.account_id = NEW.account_id AND t.financial_account_id = NEW.financial_account_id AND t.status = 'ACTIVE' AND t.id IS DISTINCT FROM NEW.id
              AND t.effective_from <= COALESCE(NEW.effective_to, DATE '9999-12-31') AND COALESCE(t.effective_to, DATE '9999-12-31') >= NEW.effective_from
        ) THEN
            RAISE EXCEPTION 'card terms range overlaps another version of the card (ex_card_terms_no_overlap)' USING ERRCODE = 'exclusion_violation', CONSTRAINT = 'ex_card_terms_no_overlap';
        END IF;
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_card_terms_no_overlap ON card_terms;
CREATE TRIGGER trg_card_terms_no_overlap BEFORE INSERT OR UPDATE OF account_id, financial_account_id, effective_from, effective_to, status ON card_terms
    FOR EACH ROW EXECUTE FUNCTION card_terms_no_overlap();

-- A version is only ever closed (effective_to) or cancelled: its declared figures are immutable.
CREATE OR REPLACE FUNCTION card_terms_immutable() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'card terms cannot be deleted (trg_card_terms_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_card_terms_immutable';
    END IF;
    IF (NEW.account_id, NEW.financial_account_id, NEW.effective_from, NEW.credit_limit, NEW.cut_rule, NEW.cut_day, NEW.due_rule, NEW.due_days, NEW.due_day, NEW.ea_rate, NEW.monthly_rate, NEW.default_rate, NEW.source, NEW.note, NEW.idempotency_key, NEW.request_hash)
       IS DISTINCT FROM (OLD.account_id, OLD.financial_account_id, OLD.effective_from, OLD.credit_limit, OLD.cut_rule, OLD.cut_day, OLD.due_rule, OLD.due_days, OLD.due_day, OLD.ea_rate, OLD.monthly_rate, OLD.default_rate, OLD.source, OLD.note, OLD.idempotency_key, OLD.request_hash)
       OR (OLD.status = 'CANCELLED' AND NEW.status <> 'CANCELLED') THEN
        RAISE EXCEPTION 'card terms are immutable: only closing (effective_to) or cancelling is allowed (trg_card_terms_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_card_terms_immutable';
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_card_terms_immutable ON card_terms;
CREATE TRIGGER trg_card_terms_immutable BEFORE UPDATE OR DELETE ON card_terms FOR EACH ROW EXECUTE FUNCTION card_terms_immutable();

-- Composition of the opening balance of a card (COR-05 support): declared_total is what the bank shows; installment_capital is CALCULATED (sum of the remaining principal of the
-- installment debts linked to the card at the opening date, ids and hash frozen); revolving_balance = declared_total - installment_capital is the figure the EF-08 opening
-- of the card must carry (the capital of installment purchases is already the debt, never a card liability). A replacement cancels the previous row.
CREATE TABLE IF NOT EXISTS card_opening_composition (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    financial_account_id BIGINT NOT NULL,
    as_of_date DATE NOT NULL,
    declared_total NUMERIC(19, 2) NOT NULL,
    installment_capital NUMERIC(19, 2) NOT NULL,
    installment_debt_ids JSONB NOT NULL DEFAULT '[]'::jsonb,
    installment_hash VARCHAR(64) NOT NULL,
    revolving_balance NUMERIC(19, 2) NOT NULL,
    note VARCHAR(500) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    CONSTRAINT uq_card_opening_composition_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_card_opening_composition_fa FOREIGN KEY (account_id, financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_card_opening_composition_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_card_opening_composition_amounts CHECK ((declared_total BETWEEN 0 AND 999999999999999 AND installment_capital >= 0 AND revolving_balance = declared_total - installment_capital) IS TRUE),
    CONSTRAINT chk_card_opening_composition_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_card_opening_composition_cancel CHECK (((status = 'ACTIVE' AND cancelled_at IS NULL) OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL)) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_card_opening_composition_active ON card_opening_composition (account_id, financial_account_id) WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX IF NOT EXISTS uq_card_opening_composition_key ON card_opening_composition (account_id, idempotency_key);
