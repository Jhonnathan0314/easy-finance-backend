-- EF-09 (3/3): single financial classification of every economic event + integration of loans received, money lent and collections into liquidity.
-- Views only (read-only projections, no data is read or rewritten by the migration) plus ONE nullable column and a widened CHECK on balance_reconciliations.
-- Additive and compatible with the previous application image: CREATE OR REPLACE keeps the columns and the meaning of the EF-08 views for every row the old
-- image could produce (the three new source types only appear once an EF-09 movement with a real cash effect exists); the old image keeps writing
-- completeness PARTIAL_EF09_PENDING, which stays valid. Re-runnable.

-- (a) balance_reconciliations: honest completeness (COMPLETE | PARTIAL) and the concrete limitations that justify it.
ALTER TABLE balance_reconciliations ADD COLUMN IF NOT EXISTS limitations_json JSONB NOT NULL DEFAULT '[]'::jsonb;
DO $$
BEGIN
    ALTER TABLE balance_reconciliations DROP CONSTRAINT IF EXISTS chk_balance_reconciliations_completeness;
    ALTER TABLE balance_reconciliations ADD CONSTRAINT chk_balance_reconciliations_completeness CHECK ((completeness IN ('PARTIAL_EF09_PENDING', 'PARTIAL', 'COMPLETE')) IS TRUE);
END
$$;

-- (b) effective payment events: the debt payment may carry its OWN payment method (V40). Priority: explicit > reconciled expense (EF-03) > generated expense.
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
           COALESCE(dp.payment_method_id, CASE WHEN rec.id IS NOT NULL THEN rec.payment_method_id ELSE gen.payment_method_id END), dp.participant_id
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

-- (c) cash events of loans received, money lent and collections (EF-09). event_type: LOAN_DISBURSEMENT | RECEIVABLE_DISBURSEMENT | RECEIVABLE_COLLECTION.
-- Only REAL cash effects with an EXACT date (the CHECK "cash ready" guarantees method and participant). The payment method resolves to a financial account
-- through the link history BY THE EVENT DATE, exactly as in v_effective_payment_events; no link in force = unassigned (NULL), never imputed.
CREATE OR REPLACE VIEW v_extra_cash_events AS
SELECT ev.account_id, ev.event_type, ev.source_id, ev.event_date, ev.amount, ev.payment_method_id, ev.participant_id,
       pm.type AS payment_method_type, l.financial_account_id, fa.kind AS financial_account_kind,
       CASE WHEN fa.id IS NOT NULL THEN (CASE WHEN fa.kind = 'CREDIT_CARD' THEN 'CARD' ELSE 'LIQUIDITY' END)
            WHEN pm.type = 'CREDIT_CARD' THEN 'CARD' ELSE 'LIQUIDITY' END AS domain
FROM (
    SELECT m.account_id, 'LOAN_DISBURSEMENT'::text AS event_type, m.id AS source_id, m.movement_date AS event_date, m.amount::numeric(19, 2) AS amount,
           m.payment_method_id, m.participant_id
    FROM debt_capital_movements m
    JOIN debts d ON d.account_id = m.account_id AND d.id = m.debt_id
    WHERE m.status = 'ACTIVE' AND m.cash_effect = 'CASH_INFLOW' AND m.date_precision = 'EXACT' AND d.state <> 'CANCELLED'
    UNION ALL
    SELECT r.account_id, 'RECEIVABLE_DISBURSEMENT'::text, r.id, r.movement_date, r.capital_amount::numeric(19, 2), r.payment_method_id, r.participant_id
    FROM receivable_movements r
    WHERE r.status = 'ACTIVE' AND r.movement_type = 'DISBURSEMENT' AND r.cash_effect = 'CASH_OUTFLOW' AND r.date_precision = 'EXACT'
    UNION ALL
    SELECT r.account_id, 'RECEIVABLE_COLLECTION'::text, r.id, r.movement_date, (r.capital_amount + r.interest_amount)::numeric(19, 2), r.payment_method_id, r.participant_id
    FROM receivable_movements r
    WHERE r.status = 'ACTIVE' AND r.movement_type = 'COLLECTION' AND r.cash_effect = 'CASH_INFLOW' AND r.date_precision = 'EXACT'
) ev
LEFT JOIN payment_methods pm ON pm.account_id = ev.account_id AND pm.id = ev.payment_method_id
LEFT JOIN payment_method_account_links l ON l.account_id = ev.account_id AND l.payment_method_id = ev.payment_method_id AND l.status = 'ACTIVE'
     AND ev.event_date >= l.effective_from AND (l.effective_to IS NULL OR ev.event_date <= l.effective_to)
LEFT JOIN financial_accounts fa ON fa.account_id = l.account_id AND fa.id = l.financial_account_id
WHERE ev.amount > 0;

-- (d) liquidity: the EF-08 movements + loans received (+), money lent (-), collections (+). The application (BalanceMath) and the ledger read THIS view.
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
WHERE t.status = 'ACTIVE' AND t.transfer_kind = 'ASSET_TRANSFER'
UNION ALL
SELECT x.account_id, x.financial_account_id, x.event_date, (CASE x.event_type WHEN 'RECEIVABLE_DISBURSEMENT' THEN -x.amount ELSE x.amount END)::numeric(19, 2),
       x.event_type, x.source_id, x.participant_id, x.payment_method_id
FROM v_extra_cash_events x
WHERE x.domain = 'LIQUIDITY';

-- (e) card liability (informational): EF-08 + the EF-09 cash events whose payment method resolves to a credit card (a cash advance lent / a loan or collection paid
-- into the card). INSTALLMENT purchases never appear here (they are debts).
CREATE OR REPLACE VIEW v_card_liability_movements AS
SELECT ev.account_id, ev.financial_account_id, ev.event_date AS movement_date, ev.amount::numeric(19, 2) AS signed_amount,
       (CASE ev.event_type WHEN 'EXPENSE' THEN 'EXPENSE_CHARGE' ELSE 'DEBT_PAYMENT_CHARGE' END)::text AS source_type,
       ev.source_id, ev.participant_id, ev.payment_method_id
FROM v_effective_payment_events ev
WHERE ev.domain = 'CARD'
UNION ALL
SELECT t.account_id, t.to_financial_account_id, t.transfer_date, (-t.amount)::numeric(19, 2), 'CARD_PAYMENT'::text, t.id, NULL::bigint, NULL::bigint
FROM account_transfers t
WHERE t.status = 'ACTIVE' AND t.transfer_kind = 'LIABILITY_PAYMENT'
UNION ALL
SELECT x.account_id, x.financial_account_id, x.event_date, (CASE x.event_type WHEN 'RECEIVABLE_DISBURSEMENT' THEN x.amount ELSE -x.amount END)::numeric(19, 2),
       (CASE x.event_type WHEN 'RECEIVABLE_DISBURSEMENT' THEN 'RECEIVABLE_DISBURSEMENT_CHARGE' WHEN 'LOAN_DISBURSEMENT' THEN 'LOAN_DISBURSEMENT_PAYMENT'
                          ELSE 'RECEIVABLE_COLLECTION_PAYMENT' END)::text,
       x.source_id, x.participant_id, x.payment_method_id
FROM v_extra_cash_events x
WHERE x.domain = 'CARD';

-- (f) principal balance changes with an EXACT date, used to rebuild the balance of debts / receivables AT a past date by reversal:
--     balance(t) = balance_now - SUM(delta WHERE change_date > t). Opening balances, initial principals and movements without an exact date are never reversed.
CREATE OR REPLACE VIEW v_debt_principal_changes AS
SELECT dp.account_id, dp.debt_id, dp.payment_date AS change_date, (-dp.capital_amount)::numeric(19, 2) AS delta, 'DEBT_PAYMENT'::text AS source_type, dp.id AS source_id
FROM debt_payments dp
JOIN debts d ON d.account_id = dp.account_id AND d.id = dp.debt_id
WHERE dp.status = 'ACTIVE' AND d.state <> 'CANCELLED' AND dp.capital_amount > 0
UNION ALL
SELECT m.account_id, m.debt_id, m.movement_date, m.amount::numeric(19, 2), 'DEBT_CAPITAL_MOVEMENT'::text, m.id
FROM debt_capital_movements m
JOIN debts d ON d.account_id = m.account_id AND d.id = m.debt_id
WHERE m.status = 'ACTIVE' AND m.movement_type = 'ADDITIONAL_DISBURSEMENT' AND m.date_precision = 'EXACT' AND d.state <> 'CANCELLED'
UNION ALL
SELECT d.account_id, d.id, e.expense_date, d.total_amount::numeric(19, 2), 'DEBT_CREATION'::text, d.id
FROM debts d
JOIN expenses e ON e.account_id = d.account_id AND e.id = d.origin_expense_id
WHERE d.source_type = 'INSTALLMENT_EXPENSE' AND d.state <> 'CANCELLED' AND e.status = 'ACTIVE';

CREATE OR REPLACE VIEW v_receivable_principal_changes AS
SELECT r.account_id, r.receivable_id, r.movement_date AS change_date,
       (CASE r.movement_type WHEN 'DISBURSEMENT' THEN r.capital_amount ELSE -r.capital_amount END)::numeric(19, 2) AS delta,
       'RECEIVABLE_MOVEMENT'::text AS source_type, r.id AS source_id
FROM receivable_movements r
JOIN receivables rc ON rc.account_id = r.account_id AND rc.id = r.receivable_id
WHERE r.status = 'ACTIVE' AND r.movement_type IN ('DISBURSEMENT', 'COLLECTION') AND r.date_precision = 'EXACT' AND rc.state <> 'CANCELLED' AND r.capital_amount > 0;

-- (g) cash recorded elsewhere: expenses / incomes that a movement points to (ALREADY_RECORDED_ELSEWHERE) are RECLASSIFIED, never rewritten.
CREATE OR REPLACE VIEW v_fe_expense_refs AS
SELECT r.account_id, r.cash_reference_id AS expense_id, SUM(r.capital_amount)::numeric(19, 2) AS lent
FROM receivable_movements r
WHERE r.status = 'ACTIVE' AND r.movement_type = 'DISBURSEMENT' AND r.cash_effect = 'NONE' AND r.cash_none_reason = 'ALREADY_RECORDED_ELSEWHERE' AND r.cash_reference_kind = 'EF_EXPENSE'
GROUP BY r.account_id, r.cash_reference_id;

CREATE OR REPLACE VIEW v_fe_income_refs AS
SELECT x.account_id, x.income_id, SUM(x.loan)::numeric(19, 2) AS loan, SUM(x.recovered)::numeric(19, 2) AS recovered, SUM(x.interest)::numeric(19, 2) AS interest
FROM (
    SELECT m.account_id, m.cash_reference_id AS income_id, m.amount AS loan, 0::numeric AS recovered, 0::numeric AS interest
    FROM debt_capital_movements m
    WHERE m.status = 'ACTIVE' AND m.cash_effect = 'NONE' AND m.cash_none_reason = 'ALREADY_RECORDED_ELSEWHERE' AND m.cash_reference_kind = 'EF_INCOME'
    UNION ALL
    SELECT r.account_id, r.cash_reference_id, 0::numeric, r.capital_amount, r.interest_amount
    FROM receivable_movements r
    WHERE r.status = 'ACTIVE' AND r.movement_type = 'COLLECTION' AND r.cash_effect = 'NONE' AND r.cash_none_reason = 'ALREADY_RECORDED_ELSEWHERE' AND r.cash_reference_kind = 'EF_INCOME'
) x
GROUP BY x.account_id, x.income_id;

-- (h) simple expenses (any payment state) with the effective amount (EF-03 net), the part reclassified as money lent and the cash resolution of the PAID ones.
CREATE OR REPLACE VIEW v_fe_expense_base AS
SELECT e.account_id, e.id AS expense_id, e.expense_date, e.participant_id, e.payment_method_id, (e.payment_state = 'PAID') AS paid, eff.amount AS effective,
       LEAST(eff.amount, COALESCE(lr.lent, 0))::numeric(19, 2) AS lent, ev.financial_account_id, ev.domain
FROM expenses e
LEFT JOIN debt_payments rp ON rp.account_id = e.account_id AND rp.id = e.reconciled_debt_payment_id
CROSS JOIN LATERAL (SELECT (CASE WHEN e.reconciled_debt_payment_id IS NULL THEN e.amount
                                 WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - rp.amount
                                 ELSE 0 END)::numeric(19, 2) AS amount) eff
LEFT JOIN v_fe_expense_refs lr ON lr.account_id = e.account_id AND lr.expense_id = e.id
LEFT JOIN v_effective_payment_events ev ON ev.event_type = 'EXPENSE' AND ev.account_id = e.account_id AND ev.source_id = e.id
WHERE e.status = 'ACTIVE' AND e.expense_type = 'SIMPLE' AND e.source_type <> 'DEBT_PAYMENT';

CREATE OR REPLACE VIEW v_fe_income_base AS
SELECT i.account_id, i.id AS income_id, i.income_date, i.participant_id, i.financial_account_id, i.amount::numeric(19, 2) AS amount,
       LEAST(i.amount, COALESCE(ir.loan, 0))::numeric(19, 2) AS loan,
       LEAST(i.amount - LEAST(i.amount, COALESCE(ir.loan, 0)), COALESCE(ir.recovered, 0))::numeric(19, 2) AS recovered,
       LEAST(i.amount - LEAST(i.amount, COALESCE(ir.loan, 0)) - LEAST(i.amount - LEAST(i.amount, COALESCE(ir.loan, 0)), COALESCE(ir.recovered, 0)), COALESCE(ir.interest, 0))::numeric(19, 2) AS interest
FROM incomes i
LEFT JOIN v_fe_income_refs ir ON ir.account_id = i.account_id AND ir.income_id = i.id
WHERE i.status = 'ACTIVE';

-- (i) THE financial classification: one row per component of every economic event, with signed deltas. Single source of the EF-09 indicators.
--   economic_class: CONSUMPTION | FINANCIAL_COST | PRINCIPAL_REPAYMENT | NON_CASH_PRINCIPAL | OPERATING_INCOME | FINANCIAL_INCOME | LOAN_PROCEEDS | LENDING | LENDING_RECOVERY |
--                   TRANSFER | SUPERSEDED | NON_CASH_OR_UNDATED
--   cash_section:   OPERATING | FINANCING | LENDING | FINANCIAL_INCOME | TRANSFER | NONE
--   consumption_amount: economic consumption (non-financial consumption + financial cost; financing_cost_amount is the financial-cost subset). monetary=false: no money moved
--   (interest / principal withheld from the income before it arrived: the registered income is already net of it).
--   liquidity_delta / card_liability_delta follow the SAME eligibility as v_liquidity_movements / v_card_liability_movements (one financial account or NULL = unassigned).
--   financial_net_worth_delta: variation of the financial net worth explained by the flow (income - consumption + withheld principal); 0 for every change of composition.
--   cash_exact: the event has an exact date; events without one carry no deltas and are listed only as UNDATED.
CREATE OR REPLACE VIEW v_financial_events AS
SELECT u.account_id, (u.source_type || ':' || u.source_id || ':' || u.component)::text AS event_id, u.event_date, u.source_type, u.source_id, u.component, u.economic_class, u.cash_section,
       u.participant_id, u.payment_method_id, u.financial_account_id, u.domain, u.monetary, u.amount, u.consumption_amount, u.financing_cost_amount, u.liquidity_delta,
       u.card_liability_delta, u.debt_delta, u.receivable_delta, u.financial_net_worth_delta, u.cash_exact, u.flags
FROM (
    -- simple expenses: consumption part
    SELECT b.account_id, b.expense_date AS event_date, 'EXPENSE'::text AS source_type, b.expense_id AS source_id, 'CONSUMPTION'::text AS component, 'CONSUMPTION'::text AS economic_class,
           (CASE WHEN b.paid THEN 'OPERATING' ELSE 'NONE' END)::text AS cash_section, b.participant_id, b.payment_method_id, b.financial_account_id, b.domain, TRUE AS monetary,
           (b.effective - b.lent) AS amount, (b.effective - b.lent) AS consumption_amount, 0::numeric(19, 2) AS financing_cost_amount,
           (CASE WHEN b.paid AND b.domain = 'LIQUIDITY' THEN -(b.effective - b.lent) ELSE 0 END)::numeric(19, 2) AS liquidity_delta,
           (CASE WHEN b.paid AND b.domain = 'CARD' THEN (b.effective - b.lent) ELSE 0 END)::numeric(19, 2) AS card_liability_delta,
           0::numeric(19, 2) AS debt_delta, 0::numeric(19, 2) AS receivable_delta, (-(b.effective - b.lent))::numeric(19, 2) AS financial_net_worth_delta, TRUE AS cash_exact, NULL::text AS flags
    FROM v_fe_expense_base b WHERE b.effective - b.lent > 0
    UNION ALL
    -- simple expenses: part that is money lent (cash recorded here, receivable registered by the referencing movement)
    SELECT b.account_id, b.expense_date, 'EXPENSE', b.expense_id, 'LENT', 'LENDING', (CASE WHEN b.paid THEN 'LENDING' ELSE 'NONE' END), b.participant_id, b.payment_method_id, b.financial_account_id,
           b.domain, TRUE, b.lent, 0, 0, (CASE WHEN b.paid AND b.domain = 'LIQUIDITY' THEN -b.lent ELSE 0 END), (CASE WHEN b.paid AND b.domain = 'CARD' THEN b.lent ELSE 0 END),
           0, 0, 0, TRUE, 'RECLASSIFIED_BY_CASH_REFERENCE'
    FROM v_fe_expense_base b WHERE b.lent > 0
    UNION ALL
    -- INSTALLMENT purchase: complete consumption when bought; the debt is born (never a card liability)
    SELECT e.account_id, e.expense_date, 'EXPENSE', e.id, 'PURCHASE', 'CONSUMPTION', 'NONE', e.participant_id, e.payment_method_id, NULL::bigint, NULL::text, TRUE,
           e.amount::numeric(19, 2), e.amount::numeric(19, 2), 0, 0, 0, COALESCE(d.total_amount, 0)::numeric(19, 2), 0, (-e.amount)::numeric(19, 2), TRUE, 'INSTALLMENT_PURCHASE'
    FROM expenses e
    LEFT JOIN debts d ON d.account_id = e.account_id AND d.origin_expense_id = e.id AND d.state <> 'CANCELLED'
    WHERE e.status = 'ACTIVE' AND e.expense_type = 'INSTALLMENT'
    UNION ALL
    -- expense generated from a debt payment: replaced by the capital and interest rows of the payment
    SELECT e.account_id, e.expense_date, 'EXPENSE', e.id, 'GENERATED', 'SUPERSEDED', 'NONE', e.participant_id, e.payment_method_id, NULL::bigint, NULL::text, TRUE,
           e.amount::numeric(19, 2), 0, 0, 0, 0, 0, 0, 0, TRUE, 'SUPERSEDED_BY_DEBT_PAYMENT'
    FROM expenses e
    WHERE e.status = 'ACTIVE' AND e.source_type = 'DEBT_PAYMENT'
    UNION ALL
    -- debt payment (cash): capital = amortization, not consumption
    SELECT ev.account_id, dp.payment_date, 'DEBT_PAYMENT', dp.id, 'CAPITAL', 'PRINCIPAL_REPAYMENT', 'FINANCING', ev.participant_id, ev.payment_method_id, ev.financial_account_id, ev.domain, TRUE,
           dp.capital_amount::numeric(19, 2), 0, 0, (CASE WHEN ev.domain = 'LIQUIDITY' THEN -dp.capital_amount ELSE 0 END)::numeric(19, 2),
           (CASE WHEN ev.domain = 'CARD' THEN dp.capital_amount ELSE 0 END)::numeric(19, 2), (-dp.capital_amount)::numeric(19, 2), 0, 0, TRUE, NULL
    FROM v_effective_payment_events ev
    JOIN debt_payments dp ON dp.account_id = ev.account_id AND dp.id = ev.source_id
    WHERE ev.event_type = 'DEBT_PAYMENT' AND dp.capital_amount > 0
    UNION ALL
    -- debt payment (cash): interest = financial cost (consumption)
    SELECT ev.account_id, dp.payment_date, 'DEBT_PAYMENT', dp.id, 'INTEREST', 'FINANCIAL_COST', 'FINANCING', ev.participant_id, ev.payment_method_id, ev.financial_account_id, ev.domain, TRUE,
           dp.interest_amount::numeric(19, 2), dp.interest_amount::numeric(19, 2), dp.interest_amount::numeric(19, 2),
           (CASE WHEN ev.domain = 'LIQUIDITY' THEN -dp.interest_amount ELSE 0 END)::numeric(19, 2), (CASE WHEN ev.domain = 'CARD' THEN dp.interest_amount ELSE 0 END)::numeric(19, 2),
           0, 0, (-dp.interest_amount)::numeric(19, 2), TRUE, NULL
    FROM v_effective_payment_events ev
    JOIN debt_payments dp ON dp.account_id = ev.account_id AND dp.id = ev.source_id
    WHERE ev.event_type = 'DEBT_PAYMENT' AND dp.interest_amount > 0
    UNION ALL
    -- debt payment ALREADY_WITHHELD: no money moves; the withheld capital lowers the debt (non monetary variation, + financial net worth)
    SELECT dp.account_id, dp.payment_date, 'DEBT_PAYMENT', dp.id, 'CAPITAL', 'NON_CASH_PRINCIPAL', 'NONE', dp.participant_id, NULL::bigint, NULL::bigint, NULL::text, FALSE,
           dp.capital_amount::numeric(19, 2), 0, 0, 0, 0, (-dp.capital_amount)::numeric(19, 2), 0, dp.capital_amount::numeric(19, 2), TRUE, 'ALREADY_WITHHELD'
    FROM debt_payments dp
    JOIN debts d ON d.account_id = dp.account_id AND d.id = dp.debt_id
    WHERE dp.status = 'ACTIVE' AND dp.cashflow_treatment = 'ALREADY_WITHHELD' AND d.state <> 'CANCELLED' AND dp.capital_amount > 0
    UNION ALL
    -- debt payment ALREADY_WITHHELD: the withheld interest is a financial cost that is NOT subtracted again (the registered income is already net of it)
    SELECT dp.account_id, dp.payment_date, 'DEBT_PAYMENT', dp.id, 'INTEREST', 'FINANCIAL_COST', 'NONE', dp.participant_id, NULL::bigint, NULL::bigint, NULL::text, FALSE,
           dp.interest_amount::numeric(19, 2), dp.interest_amount::numeric(19, 2), dp.interest_amount::numeric(19, 2), 0, 0, 0, 0, 0, TRUE, 'ALREADY_WITHHELD'
    FROM debt_payments dp
    JOIN debts d ON d.account_id = dp.account_id AND d.id = dp.debt_id
    WHERE dp.status = 'ACTIVE' AND dp.cashflow_treatment = 'ALREADY_WITHHELD' AND d.state <> 'CANCELLED' AND dp.interest_amount > 0
    UNION ALL
    -- incomes: operating part
    SELECT b.account_id, b.income_date, 'INCOME', b.income_id, 'OPERATING', 'OPERATING_INCOME', 'OPERATING', b.participant_id, NULL::bigint, b.financial_account_id, 'LIQUIDITY', TRUE,
           (b.amount - b.loan - b.recovered - b.interest), 0, 0, (b.amount - b.loan - b.recovered - b.interest), 0, 0, 0, (b.amount - b.loan - b.recovered - b.interest), TRUE, NULL
    FROM v_fe_income_base b WHERE b.amount - b.loan - b.recovered - b.interest > 0
    UNION ALL
    -- incomes: part that is a loan received recorded as income
    SELECT b.account_id, b.income_date, 'INCOME', b.income_id, 'LOAN', 'LOAN_PROCEEDS', 'FINANCING', b.participant_id, NULL::bigint, b.financial_account_id, 'LIQUIDITY', TRUE,
           b.loan, 0, 0, b.loan, 0, 0, 0, 0, TRUE, 'RECLASSIFIED_BY_CASH_REFERENCE'
    FROM v_fe_income_base b WHERE b.loan > 0
    UNION ALL
    -- incomes: part that is the principal of money lent that came back
    SELECT b.account_id, b.income_date, 'INCOME', b.income_id, 'RECOVERED', 'LENDING_RECOVERY', 'LENDING', b.participant_id, NULL::bigint, b.financial_account_id, 'LIQUIDITY', TRUE,
           b.recovered, 0, 0, b.recovered, 0, 0, 0, 0, TRUE, 'RECLASSIFIED_BY_CASH_REFERENCE'
    FROM v_fe_income_base b WHERE b.recovered > 0
    UNION ALL
    -- incomes: part that is interest collected on money lent (financial income)
    SELECT b.account_id, b.income_date, 'INCOME', b.income_id, 'INTEREST', 'FINANCIAL_INCOME', 'FINANCIAL_INCOME', b.participant_id, NULL::bigint, b.financial_account_id, 'LIQUIDITY', TRUE,
           b.interest, 0, 0, b.interest, 0, 0, 0, b.interest, TRUE, 'RECLASSIFIED_BY_CASH_REFERENCE'
    FROM v_fe_income_base b WHERE b.interest > 0
    UNION ALL
    -- transfers between own financial accounts: neither consumption nor income. An asset transfer is one row (zero net); a payment of a card liability has a liquidity leg
    -- (from the liquid account) and a card leg (to the card account), each owned by its own financial account
    SELECT t.account_id, t.transfer_date, 'TRANSFER', t.id, 'ASSET', 'TRANSFER', 'TRANSFER', NULL::bigint, NULL::bigint, t.from_financial_account_id, 'LIQUIDITY', TRUE,
           t.amount::numeric(19, 2), 0, 0, 0, 0, 0, 0, 0, TRUE, t.transfer_kind::text
    FROM account_transfers t
    WHERE t.status = 'ACTIVE' AND t.transfer_kind = 'ASSET_TRANSFER'
    UNION ALL
    SELECT t.account_id, t.transfer_date, 'TRANSFER', t.id, 'LIQUIDITY_LEG', 'TRANSFER', 'TRANSFER', NULL::bigint, NULL::bigint, t.from_financial_account_id, 'LIQUIDITY', TRUE,
           t.amount::numeric(19, 2), 0, 0, (-t.amount)::numeric(19, 2), 0, 0, 0, 0, TRUE, t.transfer_kind::text
    FROM account_transfers t
    WHERE t.status = 'ACTIVE' AND t.transfer_kind = 'LIABILITY_PAYMENT'
    UNION ALL
    SELECT t.account_id, t.transfer_date, 'TRANSFER', t.id, 'CARD_LEG', 'TRANSFER', 'TRANSFER', NULL::bigint, NULL::bigint, t.to_financial_account_id, 'CARD', TRUE,
           t.amount::numeric(19, 2), 0, 0, 0, (-t.amount)::numeric(19, 2), 0, 0, 0, TRUE, t.transfer_kind::text
    FROM account_transfers t
    WHERE t.status = 'ACTIVE' AND t.transfer_kind = 'LIABILITY_PAYMENT'
    UNION ALL
    -- loan received with a real cash inflow
    SELECT x.account_id, x.event_date, 'DEBT_CAPITAL_MOVEMENT', x.source_id, 'LOAN', 'LOAN_PROCEEDS', 'FINANCING', x.participant_id, x.payment_method_id, x.financial_account_id, x.domain, TRUE,
           x.amount, 0, 0, (CASE WHEN x.domain = 'LIQUIDITY' THEN x.amount ELSE 0 END)::numeric(19, 2), (CASE WHEN x.domain = 'CARD' THEN -x.amount ELSE 0 END)::numeric(19, 2),
           x.amount, 0, 0, TRUE, NULL
    FROM v_extra_cash_events x WHERE x.event_type = 'LOAN_DISBURSEMENT'
    UNION ALL
    -- capital movement of a debt WITHOUT cash effect: informative; only an additional disbursement with an exact date changes the debt balance
    SELECT m.account_id, m.movement_date, 'DEBT_CAPITAL_MOVEMENT', m.id, 'NO_CASH', 'NON_CASH_OR_UNDATED', 'NONE', m.participant_id, m.payment_method_id, NULL::bigint, NULL::text, FALSE,
           m.amount::numeric(19, 2), 0, 0, 0, 0,
           (CASE WHEN m.movement_type = 'ADDITIONAL_DISBURSEMENT' AND m.date_precision = 'EXACT' THEN m.amount ELSE 0 END)::numeric(19, 2), 0, 0,
           (m.date_precision = 'EXACT'),
           (CASE WHEN m.date_precision <> 'EXACT' OR m.movement_date IS NULL THEN 'UNDATED' WHEN m.cash_none_reason IS NOT NULL THEN m.cash_none_reason ELSE 'NO_CASH_DECLARED' END)::text
    FROM debt_capital_movements m
    JOIN debts d ON d.account_id = m.account_id AND d.id = m.debt_id
    WHERE m.status = 'ACTIVE' AND m.cash_effect = 'NONE' AND d.state <> 'CANCELLED'
    UNION ALL
    -- money lent with a real cash outflow
    SELECT x.account_id, x.event_date, 'RECEIVABLE_MOVEMENT', x.source_id, 'DISBURSEMENT', 'LENDING', 'LENDING', x.participant_id, x.payment_method_id, x.financial_account_id, x.domain, TRUE,
           x.amount, 0, 0, (CASE WHEN x.domain = 'LIQUIDITY' THEN -x.amount ELSE 0 END)::numeric(19, 2), (CASE WHEN x.domain = 'CARD' THEN x.amount ELSE 0 END)::numeric(19, 2),
           0, x.amount, 0, TRUE, NULL
    FROM v_extra_cash_events x WHERE x.event_type = 'RECEIVABLE_DISBURSEMENT'
    UNION ALL
    -- collection with a real cash inflow: capital recovered
    SELECT x.account_id, x.event_date, 'RECEIVABLE_MOVEMENT', x.source_id, 'CAPITAL', 'LENDING_RECOVERY', 'LENDING', x.participant_id, x.payment_method_id, x.financial_account_id, x.domain, TRUE,
           r.capital_amount::numeric(19, 2), 0, 0, (CASE WHEN x.domain = 'LIQUIDITY' THEN r.capital_amount ELSE 0 END)::numeric(19, 2),
           (CASE WHEN x.domain = 'CARD' THEN -r.capital_amount ELSE 0 END)::numeric(19, 2), 0, (-r.capital_amount)::numeric(19, 2), 0, TRUE, NULL
    FROM v_extra_cash_events x
    JOIN receivable_movements r ON r.account_id = x.account_id AND r.id = x.source_id
    WHERE x.event_type = 'RECEIVABLE_COLLECTION' AND r.capital_amount > 0
    UNION ALL
    -- collection with a real cash inflow: interest collected = financial income (never an income row)
    SELECT x.account_id, x.event_date, 'RECEIVABLE_MOVEMENT', x.source_id, 'INTEREST', 'FINANCIAL_INCOME', 'FINANCIAL_INCOME', x.participant_id, x.payment_method_id, x.financial_account_id, x.domain, TRUE,
           r.interest_amount::numeric(19, 2), 0, 0, (CASE WHEN x.domain = 'LIQUIDITY' THEN r.interest_amount ELSE 0 END)::numeric(19, 2),
           (CASE WHEN x.domain = 'CARD' THEN -r.interest_amount ELSE 0 END)::numeric(19, 2), 0, 0, r.interest_amount::numeric(19, 2), TRUE, NULL
    FROM v_extra_cash_events x
    JOIN receivable_movements r ON r.account_id = x.account_id AND r.id = x.source_id
    WHERE x.event_type = 'RECEIVABLE_COLLECTION' AND r.interest_amount > 0
    UNION ALL
    -- receivable movements WITHOUT cash effect: opening balances, historical or recorded elsewhere. Only an exact disbursement / collection changes the receivable balance
    SELECT r.account_id, r.movement_date, 'RECEIVABLE_MOVEMENT', r.id, 'NO_CASH', 'NON_CASH_OR_UNDATED', 'NONE', r.participant_id, r.payment_method_id, NULL::bigint, NULL::text, FALSE,
           (r.capital_amount + r.interest_amount)::numeric(19, 2), 0, 0, 0, 0, 0,
           (CASE WHEN r.movement_type = 'DISBURSEMENT' AND r.date_precision = 'EXACT' THEN r.capital_amount
                 WHEN r.movement_type = 'COLLECTION' AND r.date_precision = 'EXACT' THEN -r.capital_amount ELSE 0 END)::numeric(19, 2), 0,
           (r.date_precision = 'EXACT'),
           (CASE WHEN r.movement_type = 'OPENING_BALANCE' THEN 'OPENING_BALANCE' WHEN r.date_precision <> 'EXACT' THEN 'UNDATED' ELSE r.cash_none_reason END)::text
    FROM receivable_movements r
    JOIN receivables rc ON rc.account_id = r.account_id AND rc.id = r.receivable_id
    WHERE r.status = 'ACTIVE' AND r.cash_effect = 'NONE' AND rc.state <> 'CANCELLED'
) u;
