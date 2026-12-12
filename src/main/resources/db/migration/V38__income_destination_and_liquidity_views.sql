-- EF-08 (3/3): explicit destination of an income and the read-only views of the liquidity / card liability domains.
-- Additive and compatible with the previous application image: the only change to an existing table is ONE nullable column (incomes.financial_account_id,
-- NULL on every existing row, no backfill); the old image ignores it. Views are read-only and never change data. Re-runnable.
ALTER TABLE incomes ADD COLUMN IF NOT EXISTS financial_account_id BIGINT NULL;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_incomes_financial_account') THEN
        ALTER TABLE incomes ADD CONSTRAINT fk_incomes_financial_account
            FOREIGN KEY (account_id, financial_account_id) REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT;
    END IF;
END
$$;
CREATE INDEX IF NOT EXISTS idx_incomes_financial_account ON incomes (account_id, financial_account_id, income_date) WHERE financial_account_id IS NOT NULL;

-- Common base: the effective payment events of the account, with the eligibility rules of the legacy cash analytics stated ONCE:
--   * EXPENSE: ACTIVE + SIMPLE + PAID + not generated from a debt payment (INSTALLMENT purchases are DEBTS, never events; the generated DEBT_PAYMENT expense is excluded);
--     net of EF-03 (a reconciled expense counts only its excess over the payment, PAYMENT_PLUS_EXCESS; PAYMENT_ONLY counts 0 because the payment counts).
--   * DEBT_PAYMENT: ACTIVE + CASH_OUTFLOW (ALREADY_WITHHELD has no effect) + debt not CANCELLED. Its payment method is the one of the reconciled expense (EF-03),
--     else the one of the expense generated from the payment; the ORIGIN purchase method (a credit card for installments) is deliberately NOT used: that card
--     liability is already the debt, so using it would count the purchase twice.
-- The payment method is resolved to a financial account through the link history BY THE EVENT DATE; no link in force on that date = unassigned (NULL).
-- domain: CARD when the resolved account is a CREDIT_CARD (or, unassigned, the method type is CREDIT_CARD), else LIQUIDITY.
CREATE OR REPLACE VIEW v_effective_payment_events AS
SELECT ev.account_id, ev.event_type, ev.source_id, ev.event_date, ev.amount, ev.payment_method_id, ev.participant_id,
       pm.type AS payment_method_type, l.financial_account_id, fa.kind AS financial_account_kind,
       CASE WHEN fa.id IS NOT NULL THEN (CASE WHEN fa.kind = 'CREDIT_CARD' THEN 'CARD' ELSE 'LIQUIDITY' END)
            WHEN pm.type = 'CREDIT_CARD' THEN 'CARD' ELSE 'LIQUIDITY' END AS domain
FROM (
    SELECT e.account_id, 'EXPENSE'::text AS event_type, e.id AS source_id, e.expense_date AS event_date,
           (CASE WHEN e.reconciled_debt_payment_id IS NULL THEN e.amount
                 WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - rp.amount
                 ELSE 0 END)::numeric(19, 2) AS amount,
           e.payment_method_id, e.participant_id
    FROM expenses e
    LEFT JOIN debt_payments rp ON rp.account_id = e.account_id AND rp.id = e.reconciled_debt_payment_id
    WHERE e.status = 'ACTIVE' AND e.expense_type = 'SIMPLE' AND e.payment_state = 'PAID' AND e.source_type <> 'DEBT_PAYMENT'
    UNION ALL
    SELECT dp.account_id, 'DEBT_PAYMENT'::text, dp.id, dp.payment_date, dp.amount::numeric(19, 2),
           CASE WHEN rec.id IS NOT NULL THEN rec.payment_method_id ELSE gen.payment_method_id END, dp.participant_id
    FROM debt_payments dp
    JOIN debts d ON d.account_id = dp.account_id AND d.id = dp.debt_id
    LEFT JOIN expenses rec ON rec.account_id = dp.account_id AND rec.reconciled_debt_payment_id = dp.id AND rec.status = 'ACTIVE'
    LEFT JOIN LATERAL (SELECT g.payment_method_id FROM expenses g WHERE g.account_id = dp.account_id AND g.source_debt_payment_id = dp.id
                       ORDER BY (g.status = 'ACTIVE') DESC, g.id LIMIT 1) gen ON TRUE
    WHERE dp.status = 'ACTIVE' AND dp.cashflow_treatment = 'CASH_OUTFLOW' AND d.state <> 'CANCELLED'
) ev
LEFT JOIN payment_methods pm ON pm.account_id = ev.account_id AND pm.id = ev.payment_method_id
LEFT JOIN payment_method_account_links l ON l.account_id = ev.account_id AND l.payment_method_id = ev.payment_method_id AND l.status = 'ACTIVE'
     AND ev.event_date >= l.effective_from AND (l.effective_to IS NULL OR ev.event_date <= l.effective_to)
LEFT JOIN financial_accounts fa ON fa.account_id = l.account_id AND fa.id = l.financial_account_id
WHERE ev.amount > 0;

-- Liquidity: movements of cash / bank / wallet accounts. financial_account_id NULL = UNASSIGNED bucket (never imputed to any account).
CREATE OR REPLACE VIEW v_liquidity_movements AS
SELECT ev.account_id, ev.financial_account_id, ev.event_date AS movement_date, (-ev.amount)::numeric(19, 2) AS signed_amount,
       ev.event_type AS source_type, ev.source_id, ev.participant_id, ev.payment_method_id
FROM v_effective_payment_events ev
WHERE ev.domain = 'LIQUIDITY'
UNION ALL
SELECT i.account_id, i.financial_account_id, i.income_date, i.amount::numeric(19, 2), 'INCOME'::text, i.id, i.participant_id, NULL::bigint
FROM incomes i
WHERE i.status = 'ACTIVE'
UNION ALL
SELECT t.account_id, t.from_financial_account_id, t.transfer_date, (-t.amount)::numeric(19, 2), 'TRANSFER_OUT'::text, t.id, NULL::bigint, NULL::bigint
FROM account_transfers t
WHERE t.status = 'ACTIVE'
UNION ALL
SELECT t.account_id, t.to_financial_account_id, t.transfer_date, t.amount::numeric(19, 2), 'TRANSFER_IN'::text, t.id, NULL::bigint, NULL::bigint
FROM account_transfers t
WHERE t.status = 'ACTIVE' AND t.transfer_kind = 'ASSET_TRANSFER';

-- Card liability (informational): + charges (simple PAID purchases / debt payments made with the card), - payments of the card (LIABILITY_PAYMENT transfers).
-- INSTALLMENT purchases never appear here (they are debts, EF-05).
CREATE OR REPLACE VIEW v_card_liability_movements AS
SELECT ev.account_id, ev.financial_account_id, ev.event_date AS movement_date, ev.amount::numeric(19, 2) AS signed_amount,
       (CASE ev.event_type WHEN 'EXPENSE' THEN 'EXPENSE_CHARGE' ELSE 'DEBT_PAYMENT_CHARGE' END)::text AS source_type,
       ev.source_id, ev.participant_id, ev.payment_method_id
FROM v_effective_payment_events ev
WHERE ev.domain = 'CARD'
UNION ALL
SELECT t.account_id, t.to_financial_account_id, t.transfer_date, (-t.amount)::numeric(19, 2), 'CARD_PAYMENT'::text, t.id, NULL::bigint, NULL::bigint
FROM account_transfers t
WHERE t.status = 'ACTIVE' AND t.transfer_kind = 'LIABILITY_PAYMENT';
