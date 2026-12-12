-- EF-09 integrity correction (V42): historical rebuilding of debts / receivables and EXISTENCE of the principal.
-- Views only (CREATE OR REPLACE, re-runnable, no data is read or rewritten) and additive: every column and every row the V41 views produced is kept; the only new
-- rows / deltas appear for debts and receivables whose ORIGIN has an EXACT date (see below). The previous application image keeps working unchanged.
--
-- EXISTENCE of a debt / receivable (the component that is "born" on a date; it is reversed exactly ONCE, never together with another one):
--   * debt INSTALLMENT_EXPENSE ........ DEBT_CREATION (V41: total amount at the date of the origin expense). Nothing else is added (no INITIAL_PRINCIPAL exists for them).
--   * MANUAL debt WITH an active INITIAL_PRINCIPAL movement: the movement itself, ONLY when its date_precision is EXACT (amount = movement amount, date = movement_date).
--     If the movement date is NULL / APPROXIMATE / UNKNOWN the origin is UNCERTAIN: it is never dated, the debt keeps being counted in full at every past date (previous behaviour).
--   * MANUAL debt WITHOUT an INITIAL_PRINCIPAL movement (plain / legacy): debts.start_date (a mandatory, user stated date), amount = remaining_amount + SUM(active capital
--     payments) = the principal the debt had when it started. The date is moved back to the first active payment when a payment predates start_date (never negative).
--   * receivable: its OPENING_BALANCE movement, ONLY with date_precision EXACT. Opening balances with MONTH / YEAR / UNKNOWN precision are uncertain (previous behaviour).
-- principalAt(asOf) = current balance - SUM(delta WHERE change_date > asOf), so a debt / receivable born after asOf contributes 0 and one born before it its rebuilt balance.
-- The same rows (same date, same amount) feed v_financial_events (debt_delta / receivable_delta), so snapshots and flows reconcile (unexplained = 0).

CREATE OR REPLACE VIEW v_debt_origin_dates AS
SELECT o.account_id, o.debt_id, o.participant_id, o.origin_date, o.origin_amount, 'START_DATE'::text AS basis
FROM (
    SELECT d.account_id, d.id AS debt_id, d.participant_id,
           LEAST(d.start_date, COALESCE((SELECT MIN(dp.payment_date) FROM debt_payments dp WHERE dp.account_id = d.account_id AND dp.debt_id = d.id AND dp.status = 'ACTIVE'), d.start_date)) AS origin_date,
           (d.remaining_amount + COALESCE((SELECT SUM(COALESCE(dp.capital_amount, dp.amount)) FROM debt_payments dp WHERE dp.account_id = d.account_id AND dp.debt_id = d.id AND dp.status = 'ACTIVE'), 0))::numeric(19, 2) AS origin_amount
    FROM debts d
    WHERE d.source_type = 'MANUAL' AND d.state <> 'CANCELLED'
      AND NOT EXISTS (SELECT 1 FROM debt_capital_movements m WHERE m.account_id = d.account_id AND m.debt_id = d.id AND m.movement_type = 'INITIAL_PRINCIPAL' AND m.status = 'ACTIVE')
) o
WHERE o.origin_amount > 0;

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
WHERE d.source_type = 'INSTALLMENT_EXPENSE' AND d.state <> 'CANCELLED' AND e.status = 'ACTIVE'
UNION ALL
-- V42: MANUAL debt born with an INITIAL_PRINCIPAL movement of EXACT date
SELECT m.account_id, m.debt_id, m.movement_date, m.amount::numeric(19, 2), 'DEBT_CAPITAL_MOVEMENT'::text, m.id
FROM debt_capital_movements m
JOIN debts d ON d.account_id = m.account_id AND d.id = m.debt_id
WHERE m.status = 'ACTIVE' AND m.movement_type = 'INITIAL_PRINCIPAL' AND m.date_precision = 'EXACT' AND d.source_type = 'MANUAL' AND d.state <> 'CANCELLED'
UNION ALL
-- V42: MANUAL debt without INITIAL_PRINCIPAL: born on its start date
SELECT o.account_id, o.debt_id, o.origin_date, o.origin_amount, 'DEBT_ORIGIN'::text, o.debt_id
FROM v_debt_origin_dates o;

CREATE OR REPLACE VIEW v_receivable_principal_changes AS
SELECT r.account_id, r.receivable_id, r.movement_date AS change_date,
       (CASE r.movement_type WHEN 'COLLECTION' THEN -r.capital_amount ELSE r.capital_amount END)::numeric(19, 2) AS delta,
       'RECEIVABLE_MOVEMENT'::text AS source_type, r.id AS source_id
FROM receivable_movements r
JOIN receivables rc ON rc.account_id = r.account_id AND rc.id = r.receivable_id
WHERE r.status = 'ACTIVE' AND r.movement_type IN ('DISBURSEMENT', 'COLLECTION', 'OPENING_BALANCE') AND r.date_precision = 'EXACT' AND rc.state <> 'CANCELLED' AND r.capital_amount > 0;

-- (c) THE financial classification (V41 definition + the origin of manual debts and opening balances, V42): one row per component of every economic event, with signed deltas. Single source of the EF-09 indicators.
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
           (CASE WHEN m.date_precision = 'EXACT' AND (m.movement_type = 'ADDITIONAL_DISBURSEMENT' OR (m.movement_type = 'INITIAL_PRINCIPAL' AND d.source_type = 'MANUAL')) THEN m.amount ELSE 0 END)::numeric(19, 2), 0, 0,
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
           (CASE WHEN r.movement_type IN ('DISBURSEMENT', 'OPENING_BALANCE') AND r.date_precision = 'EXACT' THEN r.capital_amount
                 WHEN r.movement_type = 'COLLECTION' AND r.date_precision = 'EXACT' THEN -r.capital_amount ELSE 0 END)::numeric(19, 2), 0,
           (r.date_precision = 'EXACT'),
           (CASE WHEN r.movement_type = 'OPENING_BALANCE' THEN 'OPENING_BALANCE' WHEN r.date_precision <> 'EXACT' THEN 'UNDATED' ELSE r.cash_none_reason END)::text
    FROM receivable_movements r
    JOIN receivables rc ON rc.account_id = r.account_id AND rc.id = r.receivable_id
    WHERE r.status = 'ACTIVE' AND r.cash_effect = 'NONE' AND rc.state <> 'CANCELLED'
    UNION ALL
    -- origin of a MANUAL debt WITHOUT an INITIAL_PRINCIPAL movement (legacy / plain debts): the debt exists from debts.start_date (V42). Debts whose initial principal
    -- carries a movement take the origin from that movement (row above) and debts with an uncertain origin date are never dated.
    SELECT o.account_id, o.origin_date, 'DEBT'::text, o.debt_id, 'ORIGIN'::text, 'NON_CASH_OR_UNDATED'::text, 'NONE'::text, o.participant_id, NULL::bigint, NULL::bigint, NULL::text, FALSE,
           o.origin_amount, 0, 0, 0, 0, o.origin_amount, 0, 0, TRUE, 'DEBT_ORIGIN'::text
    FROM v_debt_origin_dates o
    WHERE o.basis = 'START_DATE'
) u;
