-- EF-09 (1/3): loans received. debt_capital_movements may now carry a REAL cash inflow (cash_effect CASH_INFLOW) with everything needed to place it in
-- the liquidity of a financial account: exact date, payment method and participant ("cash ready", like receivable_movements since V32).
-- Additive and compatible with the previous application image: only NULLable columns are added, the CHECK is WIDENED (NONE stays valid), no row is read or
-- rewritten (the existing movements, cash_effect NONE, are untouched) and no backfill exists. Re-runnable: every statement guards on existence.
ALTER TABLE debt_capital_movements ADD COLUMN IF NOT EXISTS payment_method_id BIGINT NULL;
ALTER TABLE debt_capital_movements ADD COLUMN IF NOT EXISTS participant_id BIGINT NULL;
ALTER TABLE debt_capital_movements ADD COLUMN IF NOT EXISTS cash_none_reason VARCHAR(30) NULL;
ALTER TABLE debt_capital_movements ADD COLUMN IF NOT EXISTS cash_reference_kind VARCHAR(20) NULL;
ALTER TABLE debt_capital_movements ADD COLUMN IF NOT EXISTS cash_reference_id BIGINT NULL;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_debt_capital_movements_payment_method') THEN
        ALTER TABLE debt_capital_movements ADD CONSTRAINT fk_debt_capital_movements_payment_method
            FOREIGN KEY (account_id, payment_method_id) REFERENCES payment_methods (account_id, id) ON DELETE RESTRICT;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_debt_capital_movements_participant') THEN
        ALTER TABLE debt_capital_movements ADD CONSTRAINT fk_debt_capital_movements_participant
            FOREIGN KEY (account_id, participant_id) REFERENCES account_participants (account_id, participant_id) ON DELETE RESTRICT;
    END IF;
    -- NONE (legacy) or CASH_INFLOW (EF-09)
    ALTER TABLE debt_capital_movements DROP CONSTRAINT IF EXISTS chk_debt_capital_movements_cash_effect;
    ALTER TABLE debt_capital_movements ADD CONSTRAINT chk_debt_capital_movements_cash_effect CHECK ((cash_effect IN ('NONE', 'CASH_INFLOW')) IS TRUE);
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_debt_capital_movements_cash_ready') THEN
        -- a real cash inflow needs everything required to place it: exact date, payment method and participant
        ALTER TABLE debt_capital_movements ADD CONSTRAINT chk_debt_capital_movements_cash_ready CHECK ((cash_effect = 'NONE'
            OR (date_precision = 'EXACT' AND movement_date IS NOT NULL AND payment_method_id IS NOT NULL AND participant_id IS NOT NULL)) IS TRUE);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_debt_capital_movements_none_reason') THEN
        ALTER TABLE debt_capital_movements ADD CONSTRAINT chk_debt_capital_movements_none_reason CHECK ((cash_none_reason IS NULL
            OR (cash_effect = 'NONE' AND cash_none_reason IN ('ALREADY_RECORDED_ELSEWHERE', 'NON_CASH', 'HISTORICAL_PRE_REGISTRATION'))) IS TRUE);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_debt_capital_movements_reference') THEN
        -- a loan already recorded as an income points to it (verified by the application: there is no FK to incomes); no other reference exists
        ALTER TABLE debt_capital_movements ADD CONSTRAINT chk_debt_capital_movements_reference CHECK ((
            (cash_none_reason IS DISTINCT FROM 'ALREADY_RECORDED_ELSEWHERE' AND cash_reference_kind IS NULL AND cash_reference_id IS NULL)
            OR (cash_none_reason = 'ALREADY_RECORDED_ELSEWHERE' AND cash_reference_kind = 'EF_INCOME' AND cash_reference_id IS NOT NULL AND cash_reference_id > 0)) IS TRUE);
    END IF;
END
$$;
-- read path of the loans received (real cash effects only)
CREATE INDEX IF NOT EXISTS idx_debt_capital_movements_cash ON debt_capital_movements (account_id, movement_date) WHERE cash_effect <> 'NONE' AND status = 'ACTIVE';
