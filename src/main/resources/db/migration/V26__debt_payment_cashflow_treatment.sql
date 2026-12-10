-- EF-02: how a debt payment is treated by cash-flow analytics.
-- CASH_OUTFLOW (default, legacy behavior): the payment is an additional cash outflow.
-- ALREADY_WITHHELD: the amount was withheld before the registered income was received
-- (e.g. payroll deduction), so it must not be subtracted again from net income.
-- Additive and non-destructive: every existing row keeps CASH_OUTFLOW (no historical reclassification).
--
-- Rollout / recovery: see docs/database/migration-recovery.md. In short: take a backup first; the column is
-- backward compatible (older application versions ignore it and inserts rely on the DEFAULT), so the application
-- can be rolled back WITHOUT touching the schema. Do not drop the column or edit flyway_schema_history by hand;
-- any correction is made with a new forward migration.
ALTER TABLE debt_payments
    ADD COLUMN cashflow_treatment VARCHAR(30) NOT NULL DEFAULT 'CASH_OUTFLOW';

ALTER TABLE debt_payments
    ADD CONSTRAINT chk_debt_payments_cashflow_treatment
        CHECK (cashflow_treatment IN ('CASH_OUTFLOW', 'ALREADY_WITHHELD'));
