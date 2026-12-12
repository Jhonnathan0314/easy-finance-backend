-- EF-08 (1/3): financial accounts (containers of money), their opening balances and the history of payment method -> financial account links.
-- Additive: new tables only, no change to existing tables or rows, no backfill. Re-runnable: every statement guards on existence.
-- Every compound CHECK is written as "(expr) IS TRUE" so a NULL operand can never make the predicate UNKNOWN (accepted by PostgreSQL).
CREATE TABLE IF NOT EXISTS financial_accounts (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    name VARCHAR(120) NOT NULL,
    normalized_name VARCHAR(120) NOT NULL,
    kind VARCHAR(20) NOT NULL,
    owner_participant_id BIGINT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    CONSTRAINT uq_financial_accounts_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_financial_accounts_account FOREIGN KEY (account_id) REFERENCES accounts (id) ON DELETE RESTRICT,
    CONSTRAINT fk_financial_accounts_owner FOREIGN KEY (account_id, owner_participant_id) REFERENCES account_participants (account_id, participant_id) ON DELETE RESTRICT,
    CONSTRAINT chk_financial_accounts_kind CHECK ((kind IN ('CASH', 'BANK_ACCOUNT', 'DIGITAL_WALLET', 'CREDIT_CARD')) IS TRUE),
    CONSTRAINT chk_financial_accounts_status CHECK ((status IN ('ACTIVE', 'INACTIVE')) IS TRUE),
    CONSTRAINT chk_financial_accounts_name CHECK ((char_length(btrim(name)) > 0 AND char_length(btrim(normalized_name)) > 0) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_financial_accounts_active_name ON financial_accounts (account_id, normalized_name) WHERE status = 'ACTIVE';
CREATE INDEX IF NOT EXISTS idx_financial_accounts_account_status ON financial_accounts (account_id, status);

-- Balance of a financial account at the CLOSE of balance_date; only movements dated AFTER balance_date are computable. One ACTIVE row per financial account;
-- a replacement cancels the previous one (never updated in place). For a CREDIT_CARD the amount is the debt (positive).
CREATE TABLE IF NOT EXISTS financial_account_opening_balances (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    financial_account_id BIGINT NOT NULL,
    balance_date DATE NOT NULL,
    amount NUMERIC(19, 2) NOT NULL,
    note VARCHAR(500) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    CONSTRAINT fk_opening_balances_financial_account FOREIGN KEY (account_id, financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_opening_balances_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_opening_balances_amount CHECK ((amount BETWEEN -999999999999999 AND 999999999999999) IS TRUE),
    CONSTRAINT chk_opening_balances_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_opening_balances_cancel CHECK (((status = 'ACTIVE' AND cancelled_at IS NULL) OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL)) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_opening_balances_active ON financial_account_opening_balances (account_id, financial_account_id) WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX IF NOT EXISTS uq_opening_balances_key ON financial_account_opening_balances (account_id, idempotency_key);

-- History of links payment method -> financial account. A movement is attributed by ITS DATE to the link whose [effective_from, effective_to] contains it
-- (effective_to NULL = open); a movement dated before the first link stays UNASSIGNED. Re-linking closes the previous link (effective_to = new.effective_from - 1)
-- and never rewrites how past movements were attributed. Ranges of ACTIVE links of one payment method never overlap (trigger below).
CREATE TABLE IF NOT EXISTS payment_method_account_links (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    payment_method_id BIGINT NOT NULL,
    financial_account_id BIGINT NOT NULL,
    effective_from DATE NOT NULL,
    effective_to DATE NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    backdated BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    closed_at TIMESTAMPTZ NULL,
    closed_by BIGINT NULL,
    CONSTRAINT fk_pm_links_payment_method FOREIGN KEY (account_id, payment_method_id) REFERENCES payment_methods (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_pm_links_financial_account FOREIGN KEY (account_id, financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_pm_links_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_pm_links_range CHECK ((effective_to IS NULL OR effective_to >= effective_from) IS TRUE)
);
CREATE INDEX IF NOT EXISTS idx_pm_links_method ON payment_method_account_links (account_id, payment_method_id, effective_from);
CREATE INDEX IF NOT EXISTS idx_pm_links_financial_account ON payment_method_account_links (account_id, financial_account_id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_pm_links_open ON payment_method_account_links (account_id, payment_method_id) WHERE status = 'ACTIVE' AND effective_to IS NULL;

CREATE OR REPLACE FUNCTION pm_links_no_overlap() RETURNS trigger AS $$
BEGIN
    IF NEW.status = 'ACTIVE' THEN
        PERFORM pg_advisory_xact_lock(hashtextextended('pm_links:' || NEW.account_id::text || ':' || NEW.payment_method_id::text, 0));
        IF EXISTS (
            SELECT 1 FROM payment_method_account_links l
            WHERE l.account_id = NEW.account_id AND l.payment_method_id = NEW.payment_method_id AND l.status = 'ACTIVE'
              AND l.id IS DISTINCT FROM NEW.id
              AND l.effective_from <= COALESCE(NEW.effective_to, DATE '9999-12-31')
              AND COALESCE(l.effective_to, DATE '9999-12-31') >= NEW.effective_from
        ) THEN
            RAISE EXCEPTION 'link range overlaps another link of the payment method (ex_pm_links_no_overlap)'
                USING ERRCODE = 'exclusion_violation', CONSTRAINT = 'ex_pm_links_no_overlap';
        END IF;
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_pm_links_no_overlap ON payment_method_account_links;
CREATE TRIGGER trg_pm_links_no_overlap BEFORE INSERT OR UPDATE OF account_id, payment_method_id, effective_from, effective_to, status ON payment_method_account_links
    FOR EACH ROW EXECUTE FUNCTION pm_links_no_overlap();
