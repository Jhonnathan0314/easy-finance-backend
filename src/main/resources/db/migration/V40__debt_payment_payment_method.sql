-- EF-09 (2/3): a debt payment without an associated expense can carry its OWN payment method (so its cash movement has a financial account).
-- Additive and compatible with the previous application image: ONE nullable column, NULL on every existing row (NO backfill: the payments that today have no
-- expense keep resolving to "no account"), the old image ignores it. Account resolution priority (view v_effective_payment_events): explicit method >
-- method of the reconciled expense (EF-03) > method of the generated expense. A payment ALREADY_WITHHELD has no cash movement, so it cannot carry a method.
-- Re-runnable: every statement guards on existence.
ALTER TABLE debt_payments ADD COLUMN IF NOT EXISTS payment_method_id BIGINT NULL;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_debt_payments_payment_method') THEN
        ALTER TABLE debt_payments ADD CONSTRAINT fk_debt_payments_payment_method
            FOREIGN KEY (account_id, payment_method_id) REFERENCES payment_methods (account_id, id) ON DELETE RESTRICT;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_debt_payments_method_cash_outflow') THEN
        ALTER TABLE debt_payments ADD CONSTRAINT chk_debt_payments_method_cash_outflow CHECK ((payment_method_id IS NULL OR cashflow_treatment = 'CASH_OUTFLOW') IS TRUE);
    END IF;
END
$$;
CREATE INDEX IF NOT EXISTS idx_debt_payments_payment_method ON debt_payments (account_id, payment_method_id) WHERE payment_method_id IS NOT NULL;
