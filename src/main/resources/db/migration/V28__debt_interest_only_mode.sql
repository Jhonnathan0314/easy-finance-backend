-- EF-05: interest-only repayment mode. Additive: existing debts keep STANDARD and no interest data.
ALTER TABLE debts ADD COLUMN repayment_mode VARCHAR(30) NOT NULL DEFAULT 'STANDARD';
ALTER TABLE debts ADD COLUMN periodic_interest_rate NUMERIC(9, 6) NULL;
ALTER TABLE debts ADD COLUMN interest_period VARCHAR(10) NULL;
ALTER TABLE debts ADD COLUMN originated_on DATE NULL;

ALTER TABLE debts ADD CONSTRAINT chk_debts_repayment_mode
    CHECK (repayment_mode IN ('STANDARD', 'INTEREST_ONLY'));
ALTER TABLE debts ADD CONSTRAINT chk_debts_interest_rate
    CHECK (periodic_interest_rate IS NULL OR (periodic_interest_rate > 0 AND periodic_interest_rate <= 1));
ALTER TABLE debts ADD CONSTRAINT chk_debts_interest_period
    CHECK (interest_period IS NULL OR interest_period = 'MONTHLY');
ALTER TABLE debts ADD CONSTRAINT chk_debts_interest_only
    CHECK (repayment_mode <> 'INTEREST_ONLY' OR (
        source_type = 'MANUAL'
        AND installment_count IS NULL
        AND installment_amount IS NULL
        AND periodic_interest_rate IS NOT NULL
        AND interest_period IS NOT NULL
    ));
