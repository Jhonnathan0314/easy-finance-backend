-- EF-06 (2/3): versioned, informational terms of a receivable. They never generate schedules, accruals or calculations.
-- version_number = registration order; logical_position = logical order (0 = ORIGINAL, 1..n = amendments). The CURRENT terms are the
-- ACTIVE row with the highest logical_position. A correction (replaces_version_id) voids the replaced version and inherits ITS logical
-- position, so correcting an old version never turns into a new current amendment.
CREATE TABLE receivable_terms (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    receivable_id BIGINT NOT NULL,
    version_number INTEGER NOT NULL,
    logical_position INTEGER NOT NULL,
    scope VARCHAR(10) NOT NULL,
    schedule_kind VARCHAR(20) NOT NULL,
    agreed_installment_count INTEGER NULL,
    installment_amount NUMERIC(19, 2) NULL,
    periodicity VARCHAR(10) NULL,
    interest_policy VARCHAR(20) NOT NULL,
    stated_periodic_rate NUMERIC(9, 6) NULL,
    rate_period VARCHAR(10) NULL,
    effective_on DATE NULL,
    effective_precision VARCHAR(10) NOT NULL DEFAULT 'UNKNOWN',
    reason VARCHAR(500) NOT NULL,
    notes VARCHAR(1000) NULL,
    status VARCHAR(10) NOT NULL DEFAULT 'ACTIVE',
    voided_at TIMESTAMPTZ NULL,
    voided_by BIGINT NULL,
    void_reason VARCHAR(500) NULL,
    replaces_version_id BIGINT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    CONSTRAINT uq_receivable_terms_account_id_id UNIQUE (account_id, id),
    CONSTRAINT uq_receivable_terms_receivable_id UNIQUE (account_id, receivable_id, id),
    CONSTRAINT uq_receivable_terms_version UNIQUE (receivable_id, version_number),
    CONSTRAINT fk_receivable_terms_receivable FOREIGN KEY (account_id, receivable_id) REFERENCES receivables (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_receivable_terms_replaces FOREIGN KEY (account_id, receivable_id, replaces_version_id)
        REFERENCES receivable_terms (account_id, receivable_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_receivable_terms_no_self_replace CHECK ((replaces_version_id IS NULL OR replaces_version_id <> id) IS TRUE),
    CONSTRAINT chk_receivable_terms_scope CHECK ((scope IN ('ORIGINAL', 'AMENDMENT')) IS TRUE),
    CONSTRAINT chk_receivable_terms_version CHECK ((version_number >= 1 AND logical_position >= 0) IS TRUE),
    CONSTRAINT chk_receivable_terms_position_scope CHECK (((scope = 'ORIGINAL' AND logical_position = 0) OR (scope = 'AMENDMENT' AND logical_position >= 1)) IS TRUE),
    CONSTRAINT chk_receivable_terms_schedule CHECK ((
        (schedule_kind = 'UNSPECIFIED' AND agreed_installment_count IS NULL AND installment_amount IS NULL AND periodicity IS NULL)
        OR (schedule_kind = 'FIXED_INSTALLMENTS' AND agreed_installment_count IS NOT NULL AND agreed_installment_count > 0
            AND installment_amount IS NOT NULL AND installment_amount > 0 AND installment_amount <= 999999999999.99
            AND periodicity IS NOT NULL AND periodicity IN ('MONTHLY', 'UNKNOWN'))
        OR (schedule_kind = 'FIXED_AMOUNT' AND agreed_installment_count IS NULL
            AND installment_amount IS NOT NULL AND installment_amount > 0 AND installment_amount <= 999999999999.99
            AND periodicity IS NOT NULL AND periodicity IN ('MONTHLY', 'UNKNOWN'))) IS TRUE),
    CONSTRAINT chk_receivable_terms_interest CHECK ((
        (interest_policy IN ('UNKNOWN', 'NONE', 'FORGIVEN_FUTURE') AND stated_periodic_rate IS NULL AND rate_period IS NULL)
        OR (interest_policy = 'STATED_RATE' AND stated_periodic_rate IS NOT NULL AND stated_periodic_rate > 0 AND stated_periodic_rate <= 1
            AND rate_period IS NOT NULL AND rate_period = 'MONTHLY')) IS TRUE),
    CONSTRAINT chk_receivable_terms_effective CHECK ((effective_precision IN ('EXACT', 'MONTH', 'YEAR', 'UNKNOWN') AND (
        (effective_precision = 'UNKNOWN' AND effective_on IS NULL)
        OR (effective_precision = 'EXACT' AND effective_on IS NOT NULL)
        OR (effective_precision = 'MONTH' AND effective_on IS NOT NULL AND EXTRACT(DAY FROM effective_on) = 1)
        OR (effective_precision = 'YEAR' AND effective_on IS NOT NULL AND EXTRACT(DAY FROM effective_on) = 1 AND EXTRACT(MONTH FROM effective_on) = 1))) IS TRUE),
    CONSTRAINT chk_receivable_terms_reason CHECK ((char_length(btrim(reason)) BETWEEN 5 AND 500) IS TRUE),
    CONSTRAINT chk_receivable_terms_status CHECK ((status IN ('ACTIVE', 'VOIDED')) IS TRUE),
    CONSTRAINT chk_receivable_terms_void CHECK ((
        (status = 'ACTIVE' AND voided_at IS NULL AND voided_by IS NULL AND void_reason IS NULL)
        OR (status = 'VOIDED' AND voided_at IS NOT NULL AND voided_by IS NOT NULL AND void_reason IS NOT NULL
            AND char_length(btrim(void_reason)) BETWEEN 5 AND 500)) IS TRUE)
);
-- one ACTIVE version per logical position (so at most one ACTIVE ORIGINAL, position 0)
CREATE UNIQUE INDEX uq_receivable_terms_active_position ON receivable_terms (receivable_id, logical_position) WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX uq_receivable_terms_replaces ON receivable_terms (account_id, receivable_id, replaces_version_id) WHERE replaces_version_id IS NOT NULL;
CREATE INDEX idx_receivable_terms_receivable ON receivable_terms (account_id, receivable_id, status);

CREATE FUNCTION receivable_terms_guard_insert() RETURNS trigger AS $$
DECLARE replaced receivable_terms%ROWTYPE;
BEGIN
    IF NEW.status <> 'ACTIVE' THEN
        RAISE EXCEPTION 'terms versions are inserted ACTIVE' USING ERRCODE = '23514';
    END IF;
    IF NEW.replaces_version_id IS NOT NULL THEN
        SELECT * INTO replaced FROM receivable_terms WHERE id = NEW.replaces_version_id;
        IF NOT FOUND OR replaced.receivable_id <> NEW.receivable_id OR replaced.account_id <> NEW.account_id THEN
            RAISE EXCEPTION 'a correction must replace a version of the same receivable and account' USING ERRCODE = '23514';
        END IF;
        IF replaced.id >= NEW.id OR replaced.scope <> NEW.scope OR replaced.logical_position <> NEW.logical_position THEN
            RAISE EXCEPTION 'a correction inherits the scope and logical position of the version it replaces' USING ERRCODE = '23514';
        END IF;
        -- the replaced version must have been voided by THIS transaction (replacement is one atomic operation)
        IF replaced.status <> 'VOIDED' OR replaced.voided_at <> NOW() THEN
            RAISE EXCEPTION 'a correction can only be registered in the same transaction that voids the replaced version' USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_receivable_terms_guard_insert BEFORE INSERT ON receivable_terms FOR EACH ROW EXECUTE FUNCTION receivable_terms_guard_insert();

-- Economic content, identity, replacement relation and creation metadata are immutable. The only legal change is ACTIVE -> VOIDED
-- (with void metadata); VOIDED is terminal and can never return to ACTIVE.
CREATE FUNCTION receivable_terms_guard_update() RETURNS trigger AS $$
BEGIN
    IF NEW.id IS DISTINCT FROM OLD.id OR NEW.account_id IS DISTINCT FROM OLD.account_id OR NEW.receivable_id IS DISTINCT FROM OLD.receivable_id
       OR NEW.version_number IS DISTINCT FROM OLD.version_number OR NEW.logical_position IS DISTINCT FROM OLD.logical_position
       OR NEW.scope IS DISTINCT FROM OLD.scope OR NEW.schedule_kind IS DISTINCT FROM OLD.schedule_kind
       OR NEW.agreed_installment_count IS DISTINCT FROM OLD.agreed_installment_count OR NEW.installment_amount IS DISTINCT FROM OLD.installment_amount
       OR NEW.periodicity IS DISTINCT FROM OLD.periodicity OR NEW.interest_policy IS DISTINCT FROM OLD.interest_policy
       OR NEW.stated_periodic_rate IS DISTINCT FROM OLD.stated_periodic_rate OR NEW.rate_period IS DISTINCT FROM OLD.rate_period
       OR NEW.effective_on IS DISTINCT FROM OLD.effective_on OR NEW.effective_precision IS DISTINCT FROM OLD.effective_precision
       OR NEW.reason IS DISTINCT FROM OLD.reason OR NEW.notes IS DISTINCT FROM OLD.notes
       OR NEW.replaces_version_id IS DISTINCT FROM OLD.replaces_version_id
       OR NEW.created_at IS DISTINCT FROM OLD.created_at OR NEW.created_by IS DISTINCT FROM OLD.created_by THEN
        RAISE EXCEPTION 'receivable_terms content, identity and creation metadata are immutable' USING ERRCODE = '23514';
    END IF;
    IF OLD.status = 'VOIDED' THEN
        RAISE EXCEPTION 'a VOIDED terms version is terminal' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_receivable_terms_guard_update BEFORE UPDATE ON receivable_terms FOR EACH ROW EXECUTE FUNCTION receivable_terms_guard_update();
