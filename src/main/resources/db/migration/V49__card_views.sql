-- EF-11 (4/4): read-only views of the card domain. NEW views only (v2): v_card_liability_movements, v_financial_events, v_liquidity_movements and every analytics view stay byte for byte untouched
-- and are OBSOLETE for the card liability (kept only so the previous application image keeps working after a rollback, with the old liability figures). Re-runnable (CREATE OR REPLACE).
--
-- ONE interpretation of the card liability (v_card_liability_events_v2) for EVERY consumer of the new image (liquidity balances / ledger / reconciliations, financial position and flows, fund
-- obligations, card billing): every ACTIVE simple expense charged to the card counts from ITS expense_date whatever its payment_state (PENDING, PARTIAL, IN_POCKET or PAID) - the legacy
-- credit-card-closing only changes that legacy state, so it is neutral for the liability; the new card movements (interest, fees, credits) and the LIABILITY_PAYMENT transfers complete it.
-- INSTALLMENT purchases NEVER enter: their debt (INSTALLMENT_EXPENSE) is the liability of the purchase. Parity: with only PAID expenses, no card movements, this view equals v_card_liability_movements.

-- (a) expenses charged to a card, any payment state, EF-03 effective amount (same expression as v_fe_expense_base). A card = the financial account resolved by the link in force on the expense
-- date is a CREDIT_CARD or, unassigned, the payment method is of type CREDIT_CARD. No state of the financial account is considered: an INACTIVE card keeps its residual liability.
CREATE OR REPLACE VIEW v_card_expense_charges_v2 AS
SELECT ev.account_id, ev.expense_id, ev.event_date, ev.amount, ev.payment_method_id, ev.participant_id, l.financial_account_id, (ev.payment_state = 'PAID') AS paid
FROM (
    SELECT e.account_id, e.id AS expense_id, e.expense_date AS event_date,
           (CASE WHEN e.reconciled_debt_payment_id IS NULL THEN e.amount
                 WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - rp.amount
                 ELSE 0 END)::numeric(19, 2) AS amount,
           e.payment_method_id, e.participant_id, e.payment_state
    FROM expenses e
    LEFT JOIN debt_payments rp ON rp.account_id = e.account_id AND rp.id = e.reconciled_debt_payment_id
    WHERE e.status = 'ACTIVE' AND e.expense_type = 'SIMPLE' AND e.source_type <> 'DEBT_PAYMENT'
) ev
LEFT JOIN payment_methods pm ON pm.account_id = ev.account_id AND pm.id = ev.payment_method_id
LEFT JOIN payment_method_account_links l ON l.account_id = ev.account_id AND l.payment_method_id = ev.payment_method_id AND l.status = 'ACTIVE'
     AND ev.event_date >= l.effective_from AND (l.effective_to IS NULL OR ev.event_date <= l.effective_to)
LEFT JOIN financial_accounts fa ON fa.account_id = l.account_id AND fa.id = l.financial_account_id
WHERE ev.amount > 0 AND (CASE WHEN fa.id IS NOT NULL THEN fa.kind = 'CREDIT_CARD' ELSE pm.type = 'CREDIT_CARD' END);

-- (b) THE card liability: + charges, - credits and payments. source_type: EXPENSE_CHARGE | DEBT_PAYMENT_CHARGE | RECEIVABLE_DISBURSEMENT_CHARGE (+); CARD_MOVEMENT_CHARGE (+); CARD_MOVEMENT_CREDIT,
-- LOAN_DISBURSEMENT_PAYMENT, RECEIVABLE_COLLECTION_PAYMENT, CARD_PAYMENT (-). A CLASSIFY_EXISTING_EXPENSE movement adds NOTHING here (the expense is already the charge).
CREATE OR REPLACE VIEW v_card_liability_events_v2 AS
SELECT c.account_id, c.financial_account_id, c.event_date AS movement_date, c.amount::numeric(19, 2) AS signed_amount, 'EXPENSE_CHARGE'::text AS source_type, c.expense_id AS source_id,
       c.participant_id, c.payment_method_id
FROM v_card_expense_charges_v2 c
UNION ALL
SELECT ev.account_id, ev.financial_account_id, ev.event_date, ev.amount::numeric(19, 2), 'DEBT_PAYMENT_CHARGE'::text, ev.source_id, ev.participant_id, ev.payment_method_id
FROM v_effective_payment_events ev
WHERE ev.domain = 'CARD' AND ev.event_type = 'DEBT_PAYMENT'
UNION ALL
SELECT t.account_id, t.to_financial_account_id, t.transfer_date, (-t.amount)::numeric(19, 2), 'CARD_PAYMENT'::text, t.id, NULL::bigint, NULL::bigint
FROM account_transfers t
WHERE t.status = 'ACTIVE' AND t.transfer_kind = 'LIABILITY_PAYMENT'
UNION ALL
SELECT x.account_id, x.financial_account_id, x.event_date, (CASE x.event_type WHEN 'RECEIVABLE_DISBURSEMENT' THEN x.amount ELSE -x.amount END)::numeric(19, 2),
       (CASE x.event_type WHEN 'RECEIVABLE_DISBURSEMENT' THEN 'RECEIVABLE_DISBURSEMENT_CHARGE' WHEN 'LOAN_DISBURSEMENT' THEN 'LOAN_DISBURSEMENT_PAYMENT' ELSE 'RECEIVABLE_COLLECTION_PAYMENT' END)::text,
       x.source_id, x.participant_id, x.payment_method_id
FROM v_extra_cash_events x
WHERE x.domain = 'CARD'
UNION ALL
SELECT m.account_id, m.financial_account_id, m.movement_date, (CASE m.direction WHEN 'CHARGE' THEN m.amount ELSE -m.amount END)::numeric(19, 2),
       (CASE m.direction WHEN 'CHARGE' THEN 'CARD_MOVEMENT_CHARGE' ELSE 'CARD_MOVEMENT_CREDIT' END)::text, m.id, NULL::bigint, NULL::bigint
FROM card_movements m
WHERE m.status = 'ACTIVE' AND m.recording_mode = 'NEW_CHARGE';

-- (c) amount of each expense that CLASSIFY_EXISTING_EXPENSE movements reclassify (all kinds / financial kinds only), accumulated
CREATE OR REPLACE VIEW v_card_expense_reclass_v2 AS
SELECT m.account_id, m.expense_id, SUM(m.amount)::numeric(19, 2) AS classified,
       COALESCE(SUM(m.amount) FILTER (WHERE m.kind IN ('INTEREST', 'LATE_INTEREST', 'FEE')), 0)::numeric(19, 2) AS financial
FROM card_movements m
WHERE m.status = 'ACTIVE' AND m.recording_mode = 'CLASSIFY_EXISTING_EXPENSE'
GROUP BY m.account_id, m.expense_id;

-- (d) simple expenses with the card resolution of EVERY payment state (PAID ones keep exactly the V41 domain) and the part reclassified as financial cost (never more than the expense without the part lent)
CREATE OR REPLACE VIEW v_fe_expense_base_v2 AS
SELECT b.account_id, b.expense_id, b.expense_date, b.participant_id, b.payment_method_id, b.paid, b.effective, b.lent,
       COALESCE(b.financial_account_id, c.financial_account_id) AS financial_account_id,
       COALESCE(b.domain, CASE WHEN c.expense_id IS NOT NULL THEN 'CARD' END)::text AS domain,
       LEAST(b.effective - b.lent, COALESCE(r.financial, 0))::numeric(19, 2) AS reclass
FROM v_fe_expense_base b
LEFT JOIN v_card_expense_charges_v2 c ON c.account_id = b.account_id AND c.expense_id = b.expense_id AND NOT b.paid
LEFT JOIN v_card_expense_reclass_v2 r ON r.account_id = b.account_id AND r.expense_id = b.expense_id;

-- (e) THE financial classification v2 = v_financial_events (V42) with: card_liability_delta of EVERY card expense (not only PAID), the CLASSIFY reclassification and the card movements
-- (refunds count on the date of the refund). Same columns. The liability it adds up equals v_card_liability_events_v2 (tested).
CREATE OR REPLACE VIEW v_financial_events_v2 AS
SELECT u.account_id, (u.source_type || ':' || u.source_id || ':' || u.component)::text AS event_id, u.event_date, u.source_type, u.source_id, u.component, u.economic_class, u.cash_section,
       u.participant_id, u.payment_method_id, u.financial_account_id, u.domain, u.monetary, u.amount, u.consumption_amount, u.financing_cost_amount, u.liquidity_delta,
       u.card_liability_delta, u.debt_delta, u.receivable_delta, u.financial_net_worth_delta, u.cash_exact, u.flags
FROM (
    -- simple expenses: consumption part
    SELECT b.account_id, b.expense_date AS event_date, 'EXPENSE'::text AS source_type, b.expense_id AS source_id, 'CONSUMPTION'::text AS component, 'CONSUMPTION'::text AS economic_class,
           (CASE WHEN b.paid THEN 'OPERATING' ELSE 'NONE' END)::text AS cash_section, b.participant_id, b.payment_method_id, b.financial_account_id, b.domain, TRUE AS monetary,
           (b.effective - b.lent - b.reclass)::numeric(19, 2) AS amount, (b.effective - b.lent - b.reclass)::numeric(19, 2) AS consumption_amount, 0::numeric(19, 2) AS financing_cost_amount,
           (CASE WHEN b.paid AND b.domain = 'LIQUIDITY' THEN -(b.effective - b.lent) ELSE 0 END)::numeric(19, 2) AS liquidity_delta,
           (CASE WHEN b.domain = 'CARD' THEN (b.effective - b.lent) ELSE 0 END)::numeric(19, 2) AS card_liability_delta,
           0::numeric(19, 2) AS debt_delta, 0::numeric(19, 2) AS receivable_delta, (-(b.effective - b.lent))::numeric(19, 2) AS financial_net_worth_delta, TRUE AS cash_exact, NULL::text AS flags
    FROM v_fe_expense_base_v2 b WHERE b.effective - b.lent > 0
    UNION ALL
    -- EF-11: part of a card charge that a CLASSIFY_EXISTING_EXPENSE movement reclassifies as financial cost (interest, late interest, fee): consumption moves class, money and liability do NOT move again
    SELECT b.account_id, b.expense_date, 'EXPENSE', b.expense_id, 'RECLASSIFIED', 'FINANCIAL_COST', (CASE WHEN b.paid THEN 'OPERATING' ELSE 'NONE' END), b.participant_id, b.payment_method_id, b.financial_account_id,
           b.domain, TRUE, b.reclass, b.reclass, b.reclass, 0, 0, 0, 0, 0, TRUE, 'RECLASSIFIED_BY_CARD_MOVEMENT'
    FROM v_fe_expense_base_v2 b WHERE b.reclass > 0
    UNION ALL
    -- simple expenses: part that is money lent (cash recorded here, receivable registered by the referencing movement)
    SELECT b.account_id, b.expense_date, 'EXPENSE', b.expense_id, 'LENT', 'LENDING', (CASE WHEN b.paid THEN 'LENDING' ELSE 'NONE' END), b.participant_id, b.payment_method_id, b.financial_account_id,
           b.domain, TRUE, b.lent, 0, 0, (CASE WHEN b.paid AND b.domain = 'LIQUIDITY' THEN -b.lent ELSE 0 END), (CASE WHEN b.domain = 'CARD' THEN b.lent ELSE 0 END),
           0, 0, 0, TRUE, 'RECLASSIFIED_BY_CASH_REFERENCE'
    FROM v_fe_expense_base_v2 b WHERE b.lent > 0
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
    UNION ALL
    -- EF-11: card movements recorded as NEW movements (interest, fees, insurance, taxes, refunds, reversals, other credits). Dated by the movement date (a refund counts on ITS date, never on the date of the purchase).
    -- charges: + card liability and consumption (financial cost for INTEREST / LATE_INTEREST / FEE); credits: - card liability and consumption of the same class; OTHER_CREDIT only changes the liability.
    SELECT m.account_id, m.movement_date, 'CARD_MOVEMENT'::text, m.id, m.kind::text,
           (CASE WHEN m.kind IN ('INTEREST', 'LATE_INTEREST', 'FEE') OR (m.kind = 'CHARGE_REVERSAL' AND m.reversed_kind IN ('INTEREST', 'LATE_INTEREST', 'FEE')) THEN 'FINANCIAL_COST'
                 WHEN m.kind = 'OTHER_CREDIT' THEN 'NON_CASH_OR_UNDATED' ELSE 'CONSUMPTION' END)::text,
           'NONE'::text, NULL::bigint, NULL::bigint, m.financial_account_id, 'CARD'::text, (m.kind <> 'OTHER_CREDIT'),
           (CASE WHEN m.direction = 'CHARGE' THEN m.amount ELSE -m.amount END)::numeric(19, 2),
           (CASE WHEN m.kind = 'OTHER_CREDIT' THEN 0 WHEN m.direction = 'CHARGE' THEN m.amount ELSE -m.amount END)::numeric(19, 2),
           (CASE WHEN m.kind IN ('INTEREST', 'LATE_INTEREST', 'FEE') THEN m.amount
                 WHEN m.kind = 'CHARGE_REVERSAL' AND m.reversed_kind IN ('INTEREST', 'LATE_INTEREST', 'FEE') THEN -m.amount ELSE 0 END)::numeric(19, 2),
           0::numeric(19, 2), (CASE WHEN m.direction = 'CHARGE' THEN m.amount ELSE -m.amount END)::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2),
           (CASE WHEN m.direction = 'CHARGE' THEN -m.amount ELSE m.amount END)::numeric(19, 2), TRUE,
           (CASE WHEN m.kind = 'OTHER_CREDIT' THEN 'UNCLASSIFIED_CARD_CREDIT' WHEN m.kind IN ('INSURANCE', 'TAX', 'OTHER_CHARGE') THEN 'CARD_CHARGE_CLASSIFICATION_PENDING' ELSE 'CARD_MOVEMENT' END)::text
    FROM card_movements m
    WHERE m.status = 'ACTIVE' AND m.recording_mode = 'NEW_CHARGE'
) u;

-- (f) billing periods DECLARED by the bank with the calculated figures of the same dates (the application builds the complete period sequence, estimated + declared, with the same inputs)
CREATE OR REPLACE VIEW v_card_billing_periods AS
SELECT s.account_id, s.financial_account_id, s.id AS statement_id, s.period_start, s.cut_date, s.due_date, 'DECLARED'::text AS basis,
       s.statement_total, s.payment_total, s.minimum_payment,
       COALESCE(SUM(e.signed_amount) FILTER (WHERE e.source_type IN ('EXPENSE_CHARGE', 'DEBT_PAYMENT_CHARGE', 'RECEIVABLE_DISBURSEMENT_CHARGE', 'CARD_MOVEMENT_CHARGE')), 0)::numeric(19, 2) AS calculated_charges,
       (-COALESCE(SUM(e.signed_amount) FILTER (WHERE e.source_type IN ('CARD_MOVEMENT_CREDIT', 'LOAN_DISBURSEMENT_PAYMENT', 'RECEIVABLE_COLLECTION_PAYMENT')), 0))::numeric(19, 2) AS calculated_credits,
       (-COALESCE(SUM(e.signed_amount) FILTER (WHERE e.source_type = 'CARD_PAYMENT'), 0))::numeric(19, 2) AS calculated_payments
FROM card_statements s
LEFT JOIN v_card_liability_events_v2 e ON e.account_id = s.account_id AND e.financial_account_id = s.financial_account_id AND e.movement_date >= s.period_start AND e.movement_date <= s.cut_date
WHERE s.status = 'ACTIVE'
GROUP BY s.account_id, s.financial_account_id, s.id, s.period_start, s.cut_date, s.due_date, s.statement_total, s.payment_total, s.minimum_payment;

-- (g) obligations of the DECLARED statements: what the bank asks (DECLARED) and the estimated pending after the payments of the card dated after the cut (ESTIMATED, FIFO is applied by the
-- application when several statements are open). minimum_payment NULL = unknown (never calculated).
CREATE OR REPLACE VIEW v_card_obligations AS
SELECT s.account_id, s.financial_account_id, s.id AS statement_id, s.cut_date, s.due_date, s.statement_total, s.payment_total, s.minimum_payment,
       (s.minimum_payment IS NOT NULL) AS minimum_known,
       COALESCE(p.paid, 0)::numeric(19, 2) AS payments_after_cut,
       GREATEST(COALESCE(s.payment_total, 0) - COALESCE(p.paid, 0), 0)::numeric(19, 2) AS estimated_pending,
       'DECLARED'::text AS basis, 'ESTIMATED_FIFO'::text AS payment_application
FROM card_statements s
LEFT JOIN LATERAL (SELECT SUM(-e.signed_amount) AS paid FROM v_card_liability_events_v2 e
                   WHERE e.account_id = s.account_id AND e.financial_account_id = s.financial_account_id AND e.source_type = 'CARD_PAYMENT' AND e.movement_date > s.cut_date) p ON TRUE
WHERE s.status = 'ACTIVE';

CREATE INDEX IF NOT EXISTS idx_account_transfers_to_kind ON account_transfers (account_id, to_financial_account_id, transfer_kind, transfer_date) WHERE status = 'ACTIVE';
