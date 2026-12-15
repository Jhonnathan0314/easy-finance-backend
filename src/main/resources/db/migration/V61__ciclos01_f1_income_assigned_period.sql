-- CICLOS-01 F1: período financiero asignado a un ingreso (año y mes de la etiqueta; NULL = automático por fecha).
-- Aditiva y reversible: la fecha efectiva de recepción (income_date) no se toca y los ingresos existentes quedan automáticos.
ALTER TABLE incomes
    ADD COLUMN assigned_period_year SMALLINT NULL,
    ADD COLUMN assigned_period_month SMALLINT NULL,
    ADD CONSTRAINT chk_incomes_assigned_period CHECK (
        (assigned_period_year IS NULL AND assigned_period_month IS NULL)
        OR (assigned_period_year IS NOT NULL AND assigned_period_month IS NOT NULL
            AND assigned_period_year BETWEEN 2000 AND 2100 AND assigned_period_month BETWEEN 1 AND 12));

CREATE INDEX idx_incomes_assigned_period ON incomes (account_id, assigned_period_year, assigned_period_month)
    WHERE assigned_period_year IS NOT NULL;

ALTER TABLE receivable_idempotency_keys DROP CONSTRAINT IF EXISTS chk_receivable_idempotency_operation;
ALTER TABLE receivable_idempotency_keys ADD CONSTRAINT chk_receivable_idempotency_operation CHECK (operation IN (
 'CREATE_COUNTERPARTY','DEACTIVATE_COUNTERPARTY','REACTIVATE_COUNTERPARTY','CREATE_RECEIVABLE','CANCEL_RECEIVABLE','REGISTER_MOVEMENT','CANCEL_MOVEMENT','REPLACE_MOVEMENT','REGISTER_TERMS','VOID_TERMS',
 'CREATE_EXPENSE','CREATE_INSTALLMENT_EXPENSE','DUPLICATE_EXPENSE','UPDATE_EXPENSE','CANCEL_EXPENSE','CREATE_INCOME','DUPLICATE_INCOME','UPDATE_INCOME','CANCEL_INCOME','REGISTER_DEBT_PAYMENT','UPDATE_DEBT_PAYMENT','CANCEL_DEBT_PAYMENT',
 'CREATE_DEBT','CANCEL_DEBT','UPDATE_BUDGET','CREATE_CATEGORY','UPDATE_CATEGORY','DEACTIVATE_CATEGORY','CREATE_RECURRENCE','UPDATE_RECURRENCE','REFRESH_ALERTS','UPDATE_ALERT','CONFIRM_OCCURRENCE',
 'ASSIGN_INCOME_PERIOD','ASSIGN_INCOME_PERIODS'));
