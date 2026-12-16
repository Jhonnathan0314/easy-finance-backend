ALTER TABLE debts
    ADD COLUMN include_in_budget BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN debts.include_in_budget IS
    'Controls future budget planning for manual debts; independent from cashflow treatment.';
