-- EF-06 (3/3): single ledger of receivable movements (OPENING_BALANCE, DISBURSEMENT, COLLECTION) and the idempotency registry of the
-- receivables module. cash_effect is the REAL cash effect recorded for a future EF-09 integration; nothing here touches expenses,
-- incomes, debts, budgets or any analytics. cash_effect has NO default: it is always explicit.
CREATE TABLE receivable_movements (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    receivable_id BIGINT NOT NULL,
    movement_type VARCHAR(20) NOT NULL,
    capital_amount NUMERIC(19, 2) NOT NULL DEFAULT 0,
    interest_amount NUMERIC(19, 2) NOT NULL DEFAULT 0,
    currency VARCHAR(3) NOT NULL DEFAULT 'COP',
    movement_date DATE NULL,
    date_precision VARCHAR(10) NOT NULL DEFAULT 'UNKNOWN',
    cash_effect VARCHAR(20) NOT NULL,
    cash_none_reason VARCHAR(30) NULL,
    cash_reference_kind VARCHAR(20) NULL,
    cash_reference_id BIGINT NULL,
    cash_reference_text VARCHAR(200) NULL,
    payment_method_id BIGINT NULL,
    participant_id BIGINT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    cancel_kind VARCHAR(10) NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    cancel_reason VARCHAR(500) NULL,
    replaces_movement_id BIGINT NULL,
    notes VARCHAR(1000) NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    CONSTRAINT uq_receivable_movements_account_id_id UNIQUE (account_id, id),
    CONSTRAINT uq_receivable_movements_receivable_id UNIQUE (account_id, receivable_id, id),
    CONSTRAINT fk_receivable_movements_receivable FOREIGN KEY (account_id, receivable_id) REFERENCES receivables (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_receivable_movements_payment_method FOREIGN KEY (account_id, payment_method_id) REFERENCES payment_methods (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_receivable_movements_participant FOREIGN KEY (account_id, participant_id) REFERENCES account_participants (account_id, participant_id) ON DELETE RESTRICT,
    CONSTRAINT fk_receivable_movements_replaces FOREIGN KEY (account_id, receivable_id, replaces_movement_id)
        REFERENCES receivable_movements (account_id, receivable_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_receivable_movements_no_self_replace CHECK ((replaces_movement_id IS NULL OR replaces_movement_id <> id) IS TRUE),
    CONSTRAINT chk_receivable_movements_currency CHECK ((currency = 'COP') IS TRUE),
    CONSTRAINT chk_receivable_movements_type CHECK ((movement_type IN ('OPENING_BALANCE', 'DISBURSEMENT', 'COLLECTION')) IS TRUE),
    CONSTRAINT chk_receivable_movements_amounts CHECK ((capital_amount >= 0 AND interest_amount >= 0
        AND capital_amount <= 999999999999.99 AND interest_amount <= 999999999999.99 AND capital_amount + interest_amount > 0) IS TRUE),
    CONSTRAINT chk_receivable_movements_type_amounts CHECK ((
        (movement_type IN ('OPENING_BALANCE', 'DISBURSEMENT') AND capital_amount > 0 AND interest_amount = 0)
        OR movement_type = 'COLLECTION') IS TRUE),
    CONSTRAINT chk_receivable_movements_precision CHECK ((date_precision IN ('EXACT', 'MONTH', 'YEAR', 'UNKNOWN') AND (
        (date_precision = 'UNKNOWN' AND movement_date IS NULL)
        OR (date_precision = 'EXACT' AND movement_date IS NOT NULL)
        OR (date_precision = 'MONTH' AND movement_date IS NOT NULL AND EXTRACT(DAY FROM movement_date) = 1)
        OR (date_precision = 'YEAR' AND movement_date IS NOT NULL AND EXTRACT(DAY FROM movement_date) = 1 AND EXTRACT(MONTH FROM movement_date) = 1))) IS TRUE),
    CONSTRAINT chk_receivable_movements_cash_effect CHECK ((
        (movement_type = 'OPENING_BALANCE' AND cash_effect = 'NONE')
        OR (movement_type = 'DISBURSEMENT' AND cash_effect IN ('NONE', 'CASH_OUTFLOW'))
        OR (movement_type = 'COLLECTION' AND cash_effect IN ('NONE', 'CASH_INFLOW'))) IS TRUE),
    CONSTRAINT chk_receivable_movements_none_reason CHECK ((
        (movement_type = 'OPENING_BALANCE' AND cash_none_reason IS NULL)
        OR (movement_type <> 'OPENING_BALANCE' AND cash_effect = 'NONE' AND cash_none_reason IS NOT NULL
            AND cash_none_reason IN ('ALREADY_RECORDED_ELSEWHERE', 'NON_CASH', 'HISTORICAL_PRE_REGISTRATION'))
        OR (movement_type <> 'OPENING_BALANCE' AND cash_effect <> 'NONE' AND cash_none_reason IS NULL)) IS TRUE),
    -- NON_CASH needs its justification in the notes (>= 5 characters)
    CONSTRAINT chk_receivable_movements_none_notes CHECK ((cash_none_reason IS DISTINCT FROM 'NON_CASH'
        OR (notes IS NOT NULL AND char_length(btrim(notes)) >= 5)) IS TRUE),
    -- ALREADY_RECORDED_ELSEWHERE carries an explicit reference; every other movement carries none. EF_* points to a record id (existence is
    -- checked by the application, there is no FK to the cash tables); EXTERNAL_DOCUMENT is free text that nobody verifies.
    CONSTRAINT chk_receivable_movements_reference CHECK ((
        (cash_none_reason IS DISTINCT FROM 'ALREADY_RECORDED_ELSEWHERE'
            AND cash_reference_kind IS NULL AND cash_reference_id IS NULL AND cash_reference_text IS NULL)
        OR (cash_none_reason = 'ALREADY_RECORDED_ELSEWHERE' AND cash_reference_kind IN ('EF_EXPENSE', 'EF_INCOME')
            AND cash_reference_id IS NOT NULL AND cash_reference_id > 0 AND cash_reference_text IS NULL)
        OR (cash_none_reason = 'ALREADY_RECORDED_ELSEWHERE' AND cash_reference_kind = 'EXTERNAL_DOCUMENT'
            AND cash_reference_id IS NULL AND cash_reference_text IS NOT NULL AND char_length(btrim(cash_reference_text)) >= 5)) IS TRUE),
    -- a real cash effect needs everything EF-09 will need to place it: exact date, payment method and participant
    CONSTRAINT chk_receivable_movements_cash_ready CHECK ((cash_effect = 'NONE'
        OR (date_precision = 'EXACT' AND payment_method_id IS NOT NULL AND participant_id IS NOT NULL)) IS TRUE),
    CONSTRAINT chk_receivable_movements_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_receivable_movements_cancel CHECK ((
        (status = 'ACTIVE' AND cancel_kind IS NULL AND cancelled_at IS NULL AND cancelled_by IS NULL AND cancel_reason IS NULL)
        OR (status = 'CANCELLED' AND cancel_kind IS NOT NULL AND cancel_kind IN ('CANCEL', 'REPLACE', 'RECEIVABLE')
            AND cancelled_at IS NOT NULL AND cancelled_by IS NOT NULL AND cancel_reason IS NOT NULL
            AND char_length(btrim(cancel_reason)) BETWEEN 5 AND 500)) IS TRUE)
);
CREATE UNIQUE INDEX uq_receivable_movements_active_opening ON receivable_movements (account_id, receivable_id)
    WHERE movement_type = 'OPENING_BALANCE' AND status = 'ACTIVE';
CREATE UNIQUE INDEX uq_receivable_movements_replaces ON receivable_movements (account_id, receivable_id, replaces_movement_id)
    WHERE replaces_movement_id IS NOT NULL;
CREATE INDEX idx_receivable_movements_receivable_status ON receivable_movements (account_id, receivable_id, status);
-- read path of the future EF-09 integration (real cash effects only)
CREATE INDEX idx_receivable_movements_cash ON receivable_movements (account_id, movement_date) WHERE cash_effect <> 'NONE' AND status = 'ACTIVE';

CREATE FUNCTION receivable_movements_guard_insert() RETURNS trigger AS $$
DECLARE replaced receivable_movements%ROWTYPE;
BEGIN
    IF NEW.status <> 'ACTIVE' THEN
        RAISE EXCEPTION 'movements are inserted ACTIVE' USING ERRCODE = '23514';
    END IF;
    IF NEW.replaces_movement_id IS NOT NULL THEN
        SELECT * INTO replaced FROM receivable_movements WHERE id = NEW.replaces_movement_id;
        IF NOT FOUND OR replaced.receivable_id <> NEW.receivable_id OR replaced.account_id <> NEW.account_id THEN
            RAISE EXCEPTION 'a replacement must replace a movement of the same receivable and account' USING ERRCODE = '23514';
        END IF;
        IF replaced.id >= NEW.id OR replaced.movement_type <> NEW.movement_type THEN
            RAISE EXCEPTION 'a replacement keeps the type of the movement it replaces' USING ERRCODE = '23514';
        END IF;
        -- the replaced movement must have been cancelled as REPLACE by THIS transaction (one atomic operation)
        IF replaced.status <> 'CANCELLED' OR replaced.cancel_kind <> 'REPLACE' OR replaced.cancelled_at <> NOW() THEN
            RAISE EXCEPTION 'a replacement can only be registered in the same transaction that cancels the replaced movement' USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_receivable_movements_guard_insert BEFORE INSERT ON receivable_movements FOR EACH ROW EXECUTE FUNCTION receivable_movements_guard_insert();

-- Every business column is immutable. The only legal change is ACTIVE -> CANCELLED (with cancellation metadata); CANCELLED is terminal.
CREATE FUNCTION receivable_movements_guard_update() RETURNS trigger AS $$
BEGIN
    IF NEW.id IS DISTINCT FROM OLD.id OR NEW.account_id IS DISTINCT FROM OLD.account_id OR NEW.receivable_id IS DISTINCT FROM OLD.receivable_id
       OR NEW.movement_type IS DISTINCT FROM OLD.movement_type OR NEW.capital_amount IS DISTINCT FROM OLD.capital_amount
       OR NEW.interest_amount IS DISTINCT FROM OLD.interest_amount OR NEW.currency IS DISTINCT FROM OLD.currency
       OR NEW.movement_date IS DISTINCT FROM OLD.movement_date OR NEW.date_precision IS DISTINCT FROM OLD.date_precision
       OR NEW.cash_effect IS DISTINCT FROM OLD.cash_effect OR NEW.cash_none_reason IS DISTINCT FROM OLD.cash_none_reason
       OR NEW.cash_reference_kind IS DISTINCT FROM OLD.cash_reference_kind OR NEW.cash_reference_id IS DISTINCT FROM OLD.cash_reference_id
       OR NEW.cash_reference_text IS DISTINCT FROM OLD.cash_reference_text
       OR NEW.payment_method_id IS DISTINCT FROM OLD.payment_method_id OR NEW.participant_id IS DISTINCT FROM OLD.participant_id
       OR NEW.replaces_movement_id IS DISTINCT FROM OLD.replaces_movement_id OR NEW.notes IS DISTINCT FROM OLD.notes
       OR NEW.created_at IS DISTINCT FROM OLD.created_at OR NEW.created_by IS DISTINCT FROM OLD.created_by THEN
        RAISE EXCEPTION 'receivable_movements content, identity and creation metadata are immutable' USING ERRCODE = '23514';
    END IF;
    IF OLD.status = 'CANCELLED' THEN
        RAISE EXCEPTION 'a CANCELLED movement is terminal' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_receivable_movements_guard_update BEFORE UPDATE ON receivable_movements FOR EACH ROW EXECUTE FUNCTION receivable_movements_guard_update();

-- Idempotency registry of the receivables module. The claim is an INSERT ... ON CONFLICT DO NOTHING inside the operation's own
-- transaction: a failed operation rolls the key back with it. resource_type/resource_id are filled at the end of the same transaction
-- (both NULL while in flight, both set once committed).
CREATE TABLE receivable_idempotency_keys (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    operation VARCHAR(40) NOT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    resource_type VARCHAR(30) NULL,
    resource_id BIGINT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    CONSTRAINT fk_receivable_idempotency_account FOREIGN KEY (account_id) REFERENCES accounts (id) ON DELETE RESTRICT,
    CONSTRAINT uq_receivable_idempotency UNIQUE (account_id, operation, idempotency_key),
    CONSTRAINT chk_receivable_idempotency_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_receivable_idempotency_hash CHECK ((request_hash ~ '^[0-9a-f]{64}$') IS TRUE),
    CONSTRAINT chk_receivable_idempotency_operation CHECK ((operation IN (
        'CREATE_COUNTERPARTY', 'DEACTIVATE_COUNTERPARTY', 'REACTIVATE_COUNTERPARTY', 'CREATE_RECEIVABLE', 'CANCEL_RECEIVABLE',
        'REGISTER_MOVEMENT', 'CANCEL_MOVEMENT', 'REPLACE_MOVEMENT', 'REGISTER_TERMS', 'VOID_TERMS')) IS TRUE),
    CONSTRAINT chk_receivable_idempotency_resource CHECK ((
        (resource_type IS NULL AND resource_id IS NULL)
        OR (resource_type IS NOT NULL AND resource_id IS NOT NULL AND resource_id > 0
            AND resource_type IN ('COUNTERPARTY', 'RECEIVABLE', 'RECEIVABLE_MOVEMENT', 'RECEIVABLE_TERMS'))) IS TRUE)
);
