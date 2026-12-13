-- EF-12 (V52): read views of the patrimony. Strictly additive: V41/V42/V49 views are NOT modified; v_financial_events_v3 = v_financial_events_v2 + overlay rows.
-- Re-runnable (CREATE OR REPLACE only).

-- (a) valuations as step intervals: a valuation is in force from its date until the next ACTIVE valuation of the same asset (valid_to exclusive, NULL = open). Never interpolated, never back-extrapolated.
CREATE OR REPLACE VIEW v_asset_valuation_intervals AS
SELECT v.account_id, v.asset_id, v.id AS valuation_id, v.amount, v.method,
       v.valuation_date AS valid_from,
       LEAD(v.valuation_date) OVER (PARTITION BY v.asset_id ORDER BY v.valuation_date, v.id) AS valid_to
FROM asset_valuations v
WHERE v.status = 'ACTIVE';

-- (b) ownership percent as step intervals (a version is in force from its effective date until the next ACTIVE version).
CREATE OR REPLACE VIEW v_asset_ownership_intervals AS
SELECT o.account_id, o.asset_id, o.id AS ownership_version_id, o.percent, o.origin,
       o.effective_from AS valid_from,
       LEAD(o.effective_from) OVER (PARTITION BY o.asset_id ORDER BY o.effective_from, o.id) AS valid_to
FROM asset_ownership_versions o
WHERE o.status = 'ACTIVE';

-- (c) financial events v3 = v2 + the reclassifications of EF-12. Same columns.
--   capitalization ACQUISITION / IMPROVEMENT: the consumption of the expense is reversed (consumption_amount < 0, monetary, financial net worth + c) and the investment appears as an asset row
--     (financial net worth - c): the money and the liabilities do not move again and the financial net worth is unchanged by the reclassification. MAINTENANCE only associates (no rows).
--   disposal: the income that carried the sale proceeds stops being operating income (liquidity - a, financial net worth - a) and becomes ASSET_DISPOSAL_PROCEEDS (liquidity + a, financial net worth + a, section DISINVESTMENT).
CREATE OR REPLACE VIEW v_financial_events_v3 AS
SELECT v2.* FROM v_financial_events_v2 v2
UNION ALL
SELECT c.account_id, ('ASSET_CAPITALIZATION:' || c.id || ':CONSUMPTION_REVERSAL')::text, e.expense_date, 'ASSET_CAPITALIZATION'::text, c.id, 'CONSUMPTION_REVERSAL'::text, 'CONSUMPTION'::text, 'NONE'::text,
       e.participant_id, e.payment_method_id, NULL::bigint, NULL::text, TRUE,
       (-c.amount)::numeric(19, 2), (-c.amount)::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), c.amount::numeric(19, 2), TRUE, 'RECLASSIFIED_BY_ASSET'::text
FROM asset_capitalizations c
JOIN expenses e ON e.account_id = c.account_id AND e.id = c.expense_id
WHERE c.status = 'ACTIVE' AND c.treatment IN ('ACQUISITION', 'IMPROVEMENT') AND e.status = 'ACTIVE'
UNION ALL
SELECT c.account_id, ('ASSET_CAPITALIZATION:' || c.id || ':' || c.treatment)::text, e.expense_date, 'ASSET_CAPITALIZATION'::text, c.id, c.treatment::text,
       (CASE WHEN c.treatment = 'ACQUISITION' THEN 'ASSET_ACQUISITION' ELSE 'ASSET_IMPROVEMENT' END)::text, 'NONE'::text,
       e.participant_id, e.payment_method_id, NULL::bigint, NULL::text, FALSE,
       c.amount::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), (-c.amount)::numeric(19, 2), TRUE, 'ASSET_CAPITALIZED'::text
FROM asset_capitalizations c
JOIN expenses e ON e.account_id = c.account_id AND e.id = c.expense_id
WHERE c.status = 'ACTIVE' AND c.treatment IN ('ACQUISITION', 'IMPROVEMENT') AND e.status = 'ACTIVE'
UNION ALL
SELECT di.account_id, ('ASSET_DISPOSAL_INCOME:' || di.id || ':RECLASSIFIED')::text, i.income_date, 'ASSET_DISPOSAL_INCOME'::text, di.id, 'RECLASSIFIED'::text, 'OPERATING_INCOME'::text, 'OPERATING'::text,
       i.participant_id, NULL::bigint, i.financial_account_id, 'LIQUIDITY'::text, TRUE,
       (-di.amount)::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), (-di.amount)::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), (-di.amount)::numeric(19, 2), TRUE, 'RECLASSIFIED_BY_ASSET'::text
FROM asset_disposal_incomes di
JOIN asset_disposals d ON d.account_id = di.account_id AND d.id = di.disposal_id AND d.status = 'ACTIVE'
JOIN incomes i ON i.account_id = di.account_id AND i.id = di.income_id AND i.status = 'ACTIVE'
UNION ALL
SELECT di.account_id, ('ASSET_DISPOSAL_INCOME:' || di.id || ':PROCEEDS')::text, i.income_date, 'ASSET_DISPOSAL_INCOME'::text, di.id, 'PROCEEDS'::text, 'ASSET_DISPOSAL_PROCEEDS'::text, 'DISINVESTMENT'::text,
       i.participant_id, NULL::bigint, i.financial_account_id, 'LIQUIDITY'::text, TRUE,
       di.amount::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), di.amount::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), 0::numeric(19, 2), di.amount::numeric(19, 2), TRUE, 'ASSET_DISPOSAL_PROCEEDS'::text
FROM asset_disposal_incomes di
JOIN asset_disposals d ON d.account_id = di.account_id AND d.id = di.disposal_id AND d.status = 'ACTIVE'
JOIN incomes i ON i.account_id = di.account_id AND i.id = di.income_id AND i.status = 'ACTIVE';
