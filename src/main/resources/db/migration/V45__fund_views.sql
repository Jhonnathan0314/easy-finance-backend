-- EF-10 (3/3): read-only views over the fund tables. NEW views only: v_financial_events, v_liquidity_movements, v_card_liability_movements and every analytics view stay untouched,
-- so a fund movement can never produce a consumption, a cash event or a liquidity ledger row. Re-runnable (CREATE OR REPLACE).
CREATE OR REPLACE VIEW v_fund_balances AS
SELECT f.account_id, f.id AS fund_id, f.state,
       COALESCE(SUM(m.amount) FILTER (WHERE m.movement_type IN ('OPENING_BALANCE', 'CONTRIBUTION')), 0) AS inflows,
       COALESCE(SUM(m.amount) FILTER (WHERE m.movement_type = 'WITHDRAWAL'), 0) AS withdrawals,
       COALESCE(SUM(m.amount) FILTER (WHERE m.movement_type = 'UTILIZATION'), 0) AS utilizations,
       COALESCE(SUM(CASE WHEN m.movement_type IN ('OPENING_BALANCE', 'CONTRIBUTION') THEN m.amount ELSE -m.amount END), 0) AS balance,
       COUNT(m.id) AS active_movements,
       MIN(m.movement_date) AS first_movement_date,
       MAX(m.movement_date) AS last_movement_date
FROM funds f
LEFT JOIN fund_movements m ON m.account_id = f.account_id AND m.fund_id = f.id AND m.status = 'ACTIVE'
GROUP BY f.account_id, f.id, f.state;

-- Amount of each expense covered by fund utilizations (the expense keeps its category, consumption and cash). effective_amount = EF-03 net, the same expression as v_fe_expense_base.
CREATE OR REPLACE VIEW v_fund_expense_coverage AS
SELECT e.account_id, e.id AS expense_id,
       (CASE WHEN e.reconciled_debt_payment_id IS NULL THEN e.amount
             WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - COALESCE((SELECT p.amount FROM debt_payments p WHERE p.account_id = e.account_id AND p.id = e.reconciled_debt_payment_id), 0)
             ELSE 0 END) AS effective_amount,
       c.covered_amount, c.fund_count
FROM expenses e
JOIN (SELECT m.account_id, m.expense_id, SUM(m.amount) AS covered_amount, COUNT(DISTINCT m.fund_id) AS fund_count
      FROM fund_movements m WHERE m.status = 'ACTIVE' AND m.movement_type = 'UTILIZATION' AND m.expense_id IS NOT NULL GROUP BY m.account_id, m.expense_id) c
  ON c.account_id = e.account_id AND c.expense_id = e.id;
