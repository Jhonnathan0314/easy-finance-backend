ALTER TABLE debts ADD COLUMN budget_category_id BIGINT;

ALTER TABLE debts
    ADD CONSTRAINT fk_debts_budget_category
    FOREIGN KEY (budget_category_id) REFERENCES categories(id);

COMMENT ON COLUMN debts.budget_category_id IS 'Explicit account category used by future debt budget planning; never inferred.';
