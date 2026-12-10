-- EF-06 (1/3): third-party counterparties and receivables (accounts receivable). Additive: new tables only, no change to existing tables.
-- Every compound CHECK is written as "(expr) IS TRUE" so that a NULL operand can never turn the predicate into UNKNOWN (PostgreSQL
-- accepts a CHECK whose result is NULL). Counterparties are NOT participants: participants require a login user.
CREATE TABLE counterparties (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    name VARCHAR(150) NOT NULL,
    normalized_name VARCHAR(150) NOT NULL,
    relationship VARCHAR(20) NULL,
    notes VARCHAR(1000) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    CONSTRAINT uq_counterparties_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_counterparties_account FOREIGN KEY (account_id) REFERENCES accounts (id) ON DELETE RESTRICT,
    CONSTRAINT chk_counterparties_name CHECK ((char_length(btrim(name)) > 0 AND char_length(btrim(normalized_name)) > 0) IS TRUE),
    CONSTRAINT chk_counterparties_relationship CHECK ((relationship IS NULL OR relationship IN ('FAMILY', 'FRIEND', 'OTHER')) IS TRUE),
    CONSTRAINT chk_counterparties_status CHECK ((status IN ('ACTIVE', 'INACTIVE')) IS TRUE)
);
CREATE UNIQUE INDEX uq_counterparties_active_name ON counterparties (account_id, normalized_name) WHERE status = 'ACTIVE';

CREATE TABLE receivables (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    counterparty_id BIGINT NOT NULL,
    owner_participant_id BIGINT NOT NULL,
    name VARCHAR(150) NOT NULL,
    description VARCHAR(500) NULL,
    notes VARCHAR(1000) NULL,
    state VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    reported_original_principal NUMERIC(19, 2) NULL,
    prior_recovery_evidence VARCHAR(20) NOT NULL DEFAULT 'NONE',
    originated_on DATE NULL,
    originated_precision VARCHAR(10) NOT NULL DEFAULT 'UNKNOWN',
    opening_principal NUMERIC(19, 2) NOT NULL DEFAULT 0,
    disbursed_principal_registered NUMERIC(19, 2) NOT NULL DEFAULT 0,
    recovered_principal_registered NUMERIC(19, 2) NOT NULL DEFAULT 0,
    interest_collected_registered NUMERIC(19, 2) NOT NULL DEFAULT 0,
    principal_outstanding NUMERIC(19, 2) NOT NULL DEFAULT 0,
    ledger_revision BIGINT NOT NULL DEFAULT 0,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    cancel_reason VARCHAR(500) NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    CONSTRAINT uq_receivables_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_receivables_counterparty FOREIGN KEY (account_id, counterparty_id) REFERENCES counterparties (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_receivables_owner FOREIGN KEY (account_id, owner_participant_id) REFERENCES account_participants (account_id, participant_id) ON DELETE RESTRICT,
    CONSTRAINT chk_receivables_name CHECK ((char_length(btrim(name)) > 0) IS TRUE),
    CONSTRAINT chk_receivables_state CHECK ((state IN ('ACTIVE', 'PAID', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_receivables_amount_range CHECK ((
        opening_principal BETWEEN 0 AND 999999999999.99
        AND disbursed_principal_registered BETWEEN 0 AND 999999999999.99
        AND recovered_principal_registered BETWEEN 0 AND 999999999999.99
        AND interest_collected_registered BETWEEN 0 AND 999999999999.99
        AND principal_outstanding BETWEEN 0 AND 999999999999.99) IS TRUE),
    CONSTRAINT chk_receivables_balance_equation CHECK ((principal_outstanding = opening_principal + disbursed_principal_registered - recovered_principal_registered) IS TRUE),
    CONSTRAINT chk_receivables_state_balance CHECK ((
        (state = 'ACTIVE' AND principal_outstanding > 0)
        OR (state = 'PAID' AND principal_outstanding = 0 AND opening_principal + disbursed_principal_registered > 0)
        OR (state = 'CANCELLED' AND principal_outstanding = 0 AND opening_principal = 0 AND disbursed_principal_registered = 0
            AND recovered_principal_registered = 0 AND interest_collected_registered = 0)) IS TRUE),
    CONSTRAINT chk_receivables_ledger_revision CHECK ((ledger_revision >= 0) IS TRUE),
    CONSTRAINT chk_receivables_cancel_metadata CHECK ((
        (state = 'CANCELLED' AND cancelled_at IS NOT NULL AND cancelled_by IS NOT NULL AND cancel_reason IS NOT NULL
            AND char_length(btrim(cancel_reason)) BETWEEN 5 AND 500)
        OR (state <> 'CANCELLED' AND cancelled_at IS NULL AND cancelled_by IS NULL AND cancel_reason IS NULL)) IS TRUE),
    CONSTRAINT chk_receivables_reported_original CHECK ((reported_original_principal IS NULL
        OR (reported_original_principal > 0 AND reported_original_principal <= 999999999999.99)) IS TRUE),
    CONSTRAINT chk_receivables_prior_recovery CHECK ((prior_recovery_evidence IN ('NONE', 'INFERRED', 'DOCUMENTED')
        AND (prior_recovery_evidence = 'NONE' OR reported_original_principal IS NOT NULL)) IS TRUE),
    CONSTRAINT chk_receivables_originated CHECK ((originated_precision IN ('EXACT', 'MONTH', 'YEAR', 'UNKNOWN') AND (
        (originated_precision = 'UNKNOWN' AND originated_on IS NULL)
        OR (originated_precision = 'EXACT' AND originated_on IS NOT NULL)
        OR (originated_precision = 'MONTH' AND originated_on IS NOT NULL AND EXTRACT(DAY FROM originated_on) = 1)
        OR (originated_precision = 'YEAR' AND originated_on IS NOT NULL AND EXTRACT(DAY FROM originated_on) = 1 AND EXTRACT(MONTH FROM originated_on) = 1))) IS TRUE)
);
CREATE INDEX idx_receivables_account_state ON receivables (account_id, state);
CREATE INDEX idx_receivables_account_counterparty ON receivables (account_id, counterparty_id);

-- Identity and history guards. A CANCELLED receivable is terminal; identity columns never change.
CREATE FUNCTION receivables_guard_update() RETURNS trigger AS $$
BEGIN
    IF NEW.id IS DISTINCT FROM OLD.id OR NEW.account_id IS DISTINCT FROM OLD.account_id
       OR NEW.counterparty_id IS DISTINCT FROM OLD.counterparty_id OR NEW.owner_participant_id IS DISTINCT FROM OLD.owner_participant_id
       OR NEW.created_at IS DISTINCT FROM OLD.created_at OR NEW.created_by IS DISTINCT FROM OLD.created_by THEN
        RAISE EXCEPTION 'receivables identity and creation columns are immutable' USING ERRCODE = '23514';
    END IF;
    IF OLD.state = 'CANCELLED' THEN
        RAISE EXCEPTION 'a CANCELLED receivable is terminal and cannot be modified' USING ERRCODE = '23514';
    END IF;
    IF NEW.ledger_revision < OLD.ledger_revision THEN
        RAISE EXCEPTION 'ledger_revision can never decrease' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_receivables_guard_update BEFORE UPDATE ON receivables FOR EACH ROW EXECUTE FUNCTION receivables_guard_update();

CREATE FUNCTION counterparties_guard_update() RETURNS trigger AS $$
BEGIN
    IF NEW.id IS DISTINCT FROM OLD.id OR NEW.account_id IS DISTINCT FROM OLD.account_id
       OR NEW.created_at IS DISTINCT FROM OLD.created_at OR NEW.created_by IS DISTINCT FROM OLD.created_by THEN
        RAISE EXCEPTION 'counterparties identity and creation columns are immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_counterparties_guard_update BEFORE UPDATE ON counterparties FOR EACH ROW EXECUTE FUNCTION counterparties_guard_update();
