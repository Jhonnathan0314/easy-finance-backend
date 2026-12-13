-- EF-11 (2/4): statements DECLARED by the bank. Additive: a new table only. A statement is immutable (the bank commands): the only allowed change is ACTIVE -> CANCELLED with a reason;
-- a correction is a replacement (cancel + new row that points to it). Coherence of the components is VALIDATED by the application (warning STATEMENT_COMPONENTS_INCONSISTENT), never rejected here.
-- The ACTIVE statements of one card never cover overlapping dates. Re-runnable.
CREATE TABLE IF NOT EXISTS card_statements (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    financial_account_id BIGINT NOT NULL,
    period_start DATE NOT NULL,
    cut_date DATE NOT NULL,
    due_date DATE NULL,
    previous_balance NUMERIC(19, 2) NULL,
    purchases NUMERIC(19, 2) NULL,
    installments NUMERIC(19, 2) NULL,
    interest NUMERIC(19, 2) NULL,
    fees NUMERIC(19, 2) NULL,
    other_charges NUMERIC(19, 2) NULL,
    credits NUMERIC(19, 2) NULL,
    payments NUMERIC(19, 2) NULL,
    statement_total NUMERIC(19, 2) NOT NULL,
    payment_total NUMERIC(19, 2) NULL,
    minimum_payment NUMERIC(19, 2) NULL,
    declared_credit_limit NUMERIC(19, 2) NULL,
    declared_used NUMERIC(19, 2) NULL,
    declared_available NUMERIC(19, 2) NULL,
    source_ref VARCHAR(300) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    replaces_statement_id BIGINT NULL,
    cancel_reason VARCHAR(500) NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    CONSTRAINT uq_card_statements_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_card_statements_fa FOREIGN KEY (account_id, financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_card_statements_replaces FOREIGN KEY (account_id, replaces_statement_id) REFERENCES card_statements (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_card_statements_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_card_statements_dates CHECK ((period_start <= cut_date AND (due_date IS NULL OR due_date >= cut_date)) IS TRUE),
    CONSTRAINT chk_card_statements_amounts CHECK (((previous_balance IS NULL OR previous_balance >= 0) AND (purchases IS NULL OR purchases >= 0) AND (installments IS NULL OR installments >= 0)
                                                   AND (interest IS NULL OR interest >= 0) AND (fees IS NULL OR fees >= 0) AND (other_charges IS NULL OR other_charges >= 0)
                                                   AND (credits IS NULL OR credits >= 0) AND (payments IS NULL OR payments >= 0) AND statement_total BETWEEN -999999999999999 AND 999999999999999
                                                   AND (payment_total IS NULL OR payment_total >= 0) AND (minimum_payment IS NULL OR minimum_payment >= 0)
                                                   AND (declared_credit_limit IS NULL OR declared_credit_limit > 0)) IS TRUE),
    CONSTRAINT chk_card_statements_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_card_statements_cancel CHECK (((status = 'ACTIVE' AND cancelled_at IS NULL AND cancel_reason IS NULL) OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND cancel_reason IS NOT NULL)) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_card_statements_key ON card_statements (account_id, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_card_statements_card ON card_statements (account_id, financial_account_id, status, cut_date);

CREATE OR REPLACE FUNCTION card_statements_no_overlap() RETURNS trigger AS $$
BEGIN
    IF NEW.status = 'ACTIVE' THEN
        PERFORM pg_advisory_xact_lock(hashtextextended('card_statements:' || NEW.account_id::text || ':' || NEW.financial_account_id::text, 0));
        IF EXISTS (
            SELECT 1 FROM card_statements s
            WHERE s.account_id = NEW.account_id AND s.financial_account_id = NEW.financial_account_id AND s.status = 'ACTIVE' AND s.id IS DISTINCT FROM NEW.id
              AND s.period_start <= NEW.cut_date AND s.cut_date >= NEW.period_start
        ) THEN
            RAISE EXCEPTION 'statement period overlaps another active statement of the card (ex_card_statements_no_overlap)' USING ERRCODE = 'exclusion_violation', CONSTRAINT = 'ex_card_statements_no_overlap';
        END IF;
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_card_statements_no_overlap ON card_statements;
CREATE TRIGGER trg_card_statements_no_overlap BEFORE INSERT OR UPDATE OF account_id, financial_account_id, period_start, cut_date, status ON card_statements
    FOR EACH ROW EXECUTE FUNCTION card_statements_no_overlap();

CREATE OR REPLACE FUNCTION card_statements_immutable() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'statements cannot be deleted, cancel them (trg_card_statements_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_card_statements_immutable';
    END IF;
    IF (NEW.account_id, NEW.financial_account_id, NEW.period_start, NEW.cut_date, NEW.due_date, NEW.previous_balance, NEW.purchases, NEW.installments, NEW.interest, NEW.fees, NEW.other_charges, NEW.credits, NEW.payments,
        NEW.statement_total, NEW.payment_total, NEW.minimum_payment, NEW.declared_credit_limit, NEW.declared_used, NEW.declared_available, NEW.source_ref, NEW.replaces_statement_id, NEW.idempotency_key, NEW.request_hash)
       IS DISTINCT FROM (OLD.account_id, OLD.financial_account_id, OLD.period_start, OLD.cut_date, OLD.due_date, OLD.previous_balance, OLD.purchases, OLD.installments, OLD.interest, OLD.fees, OLD.other_charges, OLD.credits, OLD.payments,
        OLD.statement_total, OLD.payment_total, OLD.minimum_payment, OLD.declared_credit_limit, OLD.declared_used, OLD.declared_available, OLD.source_ref, OLD.replaces_statement_id, OLD.idempotency_key, OLD.request_hash)
       OR (OLD.status = 'CANCELLED' AND NEW.status <> 'CANCELLED') THEN
        RAISE EXCEPTION 'statements are immutable: only ACTIVE -> CANCELLED is allowed (trg_card_statements_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_card_statements_immutable';
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_card_statements_immutable ON card_statements;
CREATE TRIGGER trg_card_statements_immutable BEFORE UPDATE OR DELETE ON card_statements FOR EACH ROW EXECUTE FUNCTION card_statements_immutable();
