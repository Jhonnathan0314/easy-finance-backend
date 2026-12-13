-- EF-15 is additive. Existing rows deliberately remain without a request key and without
-- synthetic audit events; only new writes opt into the idempotency ledger.
ALTER TABLE expenses ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(100);
ALTER TABLE expenses ADD COLUMN IF NOT EXISTS request_hash VARCHAR(64);
ALTER TABLE incomes ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(100);
ALTER TABLE incomes ADD COLUMN IF NOT EXISTS request_hash VARCHAR(64);
ALTER TABLE debt_payments ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(100);
ALTER TABLE debt_payments ADD COLUMN IF NOT EXISTS request_hash VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uq_expenses_account_idempotency_key
    ON expenses(account_id, idempotency_key) WHERE idempotency_key IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uq_incomes_account_idempotency_key
    ON incomes(account_id, idempotency_key) WHERE idempotency_key IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uq_debt_payments_account_idempotency_key
    ON debt_payments(account_id, idempotency_key) WHERE idempotency_key IS NOT NULL;

-- Reuse the EF-06 claim ledger for historical financial writers. Its original checks are
-- intentionally widened here instead of introducing a second idempotency table.
ALTER TABLE receivable_idempotency_keys DROP CONSTRAINT IF EXISTS chk_receivable_idempotency_operation;
ALTER TABLE receivable_idempotency_keys ADD CONSTRAINT chk_receivable_idempotency_operation CHECK ((operation IN (
    'CREATE_COUNTERPARTY', 'DEACTIVATE_COUNTERPARTY', 'REACTIVATE_COUNTERPARTY', 'CREATE_RECEIVABLE', 'CANCEL_RECEIVABLE',
    'REGISTER_MOVEMENT', 'CANCEL_MOVEMENT', 'REPLACE_MOVEMENT', 'REGISTER_TERMS', 'VOID_TERMS',
    'CREATE_EXPENSE', 'CREATE_INSTALLMENT_EXPENSE', 'DUPLICATE_EXPENSE', 'UPDATE_EXPENSE', 'CANCEL_EXPENSE', 'CREATE_INCOME', 'DUPLICATE_INCOME', 'UPDATE_INCOME', 'CANCEL_INCOME',
    'REGISTER_DEBT_PAYMENT', 'UPDATE_DEBT_PAYMENT', 'CANCEL_DEBT_PAYMENT', 'CREATE_DEBT', 'CANCEL_DEBT', 'UPDATE_BUDGET')) IS TRUE);
ALTER TABLE receivable_idempotency_keys DROP CONSTRAINT IF EXISTS chk_receivable_idempotency_resource;
ALTER TABLE receivable_idempotency_keys ADD CONSTRAINT chk_receivable_idempotency_resource CHECK ((
    (resource_type IS NULL AND resource_id IS NULL)
    OR (resource_type IS NOT NULL AND resource_id IS NOT NULL AND resource_id > 0
        AND resource_type IN ('COUNTERPARTY', 'RECEIVABLE', 'RECEIVABLE_MOVEMENT', 'RECEIVABLE_TERMS', 'EXPENSE', 'INCOME', 'DEBT_PAYMENT', 'DEBT', 'BUDGET'))) IS TRUE);

CREATE OR REPLACE FUNCTION prevent_audit_event_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_events is append-only';
END;
$$;

DROP TRIGGER IF EXISTS trg_audit_events_immutable ON audit_events;
CREATE TRIGGER trg_audit_events_immutable
    BEFORE UPDATE OR DELETE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION prevent_audit_event_mutation();

CREATE INDEX IF NOT EXISTS idx_audit_events_account_type_time
    ON audit_events(account_id, event_type, occurred_at DESC);
