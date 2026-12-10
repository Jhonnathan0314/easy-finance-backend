-- EF-03: explicit reconciliation of an existing expense with an existing debt payment that represent the SAME
-- economic operation. Additive and non-destructive: no row is modified, every historical expense stays unreconciled.
--
-- The link lives on the expense (the "representative" record). It is independent of source_debt_payment_id /
-- source_type (which describe expenses GENERATED from a payment) and never changes the original origin
-- (MANUAL / IMPORT / DEBT_PAYMENT), amount, date, category, participant or payment method of any record.
--
-- Monetary values are NOT duplicated here: the covered amount and the difference are derived from the two
-- (immutable while reconciled) rows. Only the explicit decision about the difference is persisted.
--
-- Rollout / recovery: see docs/database/migration-recovery.md. An application version older than this migration
-- ignores the columns (inserts and updates do not mention them), so it can run against a V27 schema, but it would
-- show again the duplicates that reconciliations removed and would not block edits of reconciled records.
-- Do not drop the columns or edit flyway_schema_history by hand; correct forward with a new migration.
ALTER TABLE expenses
    ADD COLUMN reconciled_debt_payment_id BIGINT NULL,
    ADD COLUMN reconciliation_difference_treatment VARCHAR(30) NULL,
    ADD COLUMN reconciled_at TIMESTAMPTZ NULL,
    ADD COLUMN reconciled_by BIGINT NULL;

-- Same-account ownership: the composite FK also targets (account_id, id) of debt_payments.
ALTER TABLE expenses
    ADD CONSTRAINT fk_expenses_reconciled_debt_payment
        FOREIGN KEY (account_id, reconciled_debt_payment_id) REFERENCES debt_payments (account_id, id) ON DELETE RESTRICT,
    ADD CONSTRAINT fk_expenses_reconciled_by
        FOREIGN KEY (reconciled_by) REFERENCES users (id) ON DELETE RESTRICT;

-- The four columns are all null or all set.
ALTER TABLE expenses
    ADD CONSTRAINT chk_expenses_reconciliation_nullability
        CHECK (
            (reconciled_debt_payment_id IS NULL
                AND reconciliation_difference_treatment IS NULL
                AND reconciled_at IS NULL
                AND reconciled_by IS NULL)
            OR
            (reconciled_debt_payment_id IS NOT NULL
                AND reconciliation_difference_treatment IS NOT NULL
                AND reconciled_at IS NOT NULL
                AND reconciled_by IS NOT NULL)
        ),
    ADD CONSTRAINT chk_expenses_reconciliation_treatment
        CHECK (reconciliation_difference_treatment IS NULL
            OR reconciliation_difference_treatment IN ('PAYMENT_ONLY', 'PAYMENT_PLUS_EXCESS')),
    -- Eligibility that can be proven from the expense's own row.
    ADD CONSTRAINT chk_expenses_reconciliation_eligible
        CHECK (reconciled_debt_payment_id IS NULL
            OR (expense_type = 'SIMPLE'
                AND source_type IN ('MANUAL', 'IMPORT')
                AND source_debt_payment_id IS NULL
                AND payment_state = 'PAID'
                AND status = 'ACTIVE'));

-- 1:1: a payment is reconciled with at most one expense (an expense holds one payment by construction).
CREATE UNIQUE INDEX uq_expenses_reconciled_debt_payment
    ON expenses (account_id, reconciled_debt_payment_id)
    WHERE reconciled_debt_payment_id IS NOT NULL;
