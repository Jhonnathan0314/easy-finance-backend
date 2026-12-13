# Logical Data Model

## Database

Use PostgreSQL.

Identifiers:

- PostgreSQL type: `BIGSERIAL`.
- Java type: `Long`.
- Primary key column name: `id`.

Currency:

- MVP currency is COP.
- Monetary columns should use `NUMERIC(19,2)`.
- Currency column should use `VARCHAR(3)` with default `COP` where applicable.

## Main Tables

### users

Purpose: authentication identity.

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `email VARCHAR(150) NOT NULL`
- `password_hash VARCHAR(255) NOT NULL`
- `full_name VARCHAR(150) NOT NULL`
- `status VARCHAR(30) NOT NULL`
- audit fields

Constraints:

- `uq_users_email`
- `chk_users_status`

### global_roles

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `name VARCHAR(50) NOT NULL`
- `description VARCHAR(255) NULL`

Constraints:

- `uq_global_roles_name`
- allowed values include `SUPER_ADMIN`, `USER`

### user_global_roles

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `user_id BIGINT NOT NULL`
- `global_role_id BIGINT NOT NULL`

Constraints:

- unique `(user_id, global_role_id)`
- foreign keys to `users` and `global_roles`

### participants

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `user_id BIGINT NOT NULL`
- `display_name VARCHAR(150) NOT NULL`
- `status VARCHAR(30) NOT NULL`
- audit fields

Constraints:

- `uq_participants_user_id`
- foreign key to `users`

### accounts

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `name VARCHAR(120) NOT NULL`
- `description VARCHAR(500) NULL`
- `status VARCHAR(30) NOT NULL`
- audit fields

Indexes:

- `idx_accounts_status`

### account_participants

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `account_id BIGINT NOT NULL`
- `participant_id BIGINT NOT NULL`
- `role VARCHAR(50) NOT NULL`
- `joined_at TIMESTAMPTZ NOT NULL`
- `status VARCHAR(30) NOT NULL`
- audit fields

Constraints:

- unique `(account_id, participant_id)`
- role allowed values: `ACCOUNT_ADMIN`, `ACCOUNT_MEMBER`
- foreign keys to `accounts` and `participants`

Indexes:

- `idx_account_participants_account_id`
- `idx_account_participants_participant_id`

### categories

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `account_id BIGINT NOT NULL`
- `name VARCHAR(120) NOT NULL`
- `description VARCHAR(500) NULL`
- `status VARCHAR(30) NOT NULL`
- audit fields

Constraints:

- active uniqueness by `(account_id, type, normalized_name)` for `ACTIVE` records
- foreign key to `accounts`

### payment_methods

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `account_id BIGINT NOT NULL`
- `name VARCHAR(120) NOT NULL`
- `normalized_name VARCHAR(120) NOT NULL`
- `description VARCHAR(500) NULL`
- `type VARCHAR(50) NOT NULL`
- `status VARCHAR(30) NOT NULL`
- audit fields

Constraints:

- active uniqueness by `(account_id, normalized_name)` for `ACTIVE` records
- allowed types: `CASH`, `BANK_ACCOUNT`, `CREDIT_CARD`, `DEBIT_CARD`, `DIGITAL_WALLET`, `OTHER`
- allowed statuses: `ACTIVE`, `INACTIVE`
- foreign key to `accounts`

Indexes:

- `idx_payment_methods_account_id`
- `idx_payment_methods_account_status`
- `idx_payment_methods_account_type_status`

### expenses

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `account_id BIGINT NOT NULL`
- `category_id BIGINT NOT NULL`
- `payment_method_id BIGINT NOT NULL`
- `participant_id BIGINT NOT NULL`
- `description VARCHAR(500) NOT NULL`
- `amount NUMERIC(19,2) NOT NULL`
- `currency VARCHAR(3) NOT NULL DEFAULT 'COP'`
- `expense_date DATE NOT NULL`
- `payment_state VARCHAR(30) NOT NULL`
- `status VARCHAR(30) NOT NULL`
- `expense_type VARCHAR(30) NOT NULL`
- `source_type VARCHAR(30) NOT NULL DEFAULT 'MANUAL'`
- `source_debt_payment_id BIGINT NULL`
- audit fields

Constraints:

- `amount > 0`
- allowed payment states: `PENDING`, `PARTIAL`, `PAID`
- allowed statuses: `ACTIVE`, `CANCELLED`
- allowed expense types: `SIMPLE`, `INSTALLMENT`
- allowed source types: `MANUAL`, `IMPORT`, `DEBT_PAYMENT`
- `source_debt_payment_id` is required only when `source_type = DEBT_PAYMENT`
- foreign keys to account, category, participant, and payment method
- composite foreign key `(account_id, source_debt_payment_id)` to `debt_payments(account_id, id)`

Indexes:

- `idx_expenses_account_date`
- `idx_expenses_account_category`
- `idx_expenses_account_participant`

### debts

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `account_id BIGINT NOT NULL`
- `participant_id BIGINT NOT NULL`
- `origin_expense_id BIGINT NULL`
- `source_type VARCHAR(30) NOT NULL`
- `name VARCHAR(150) NOT NULL`
- `description VARCHAR(500) NULL`
- `total_amount NUMERIC(19,2) NOT NULL`
- `scheduled_total_amount NUMERIC(19,2) NOT NULL`
- `total_currency VARCHAR(3) NOT NULL DEFAULT 'COP'`
- `remaining_amount NUMERIC(19,2) NOT NULL`
- `remaining_currency VARCHAR(3) NOT NULL DEFAULT 'COP'`
- `installment_count INTEGER NULL`
- `installment_amount NUMERIC(19,2) NULL`
- `installment_currency VARCHAR(3) NULL`
- `start_date DATE NOT NULL`
- `end_date DATE NULL`
- `state VARCHAR(30) NOT NULL`
- `notes VARCHAR(1000) NULL`
- audit fields

Constraints:

- `total_amount > 0`
- `scheduled_total_amount >= total_amount`
- `remaining_amount >= 0`
- `remaining_amount <= total_amount`
- installment count/amount are required only for `INSTALLMENT_EXPENSE`
- for `MANUAL` debts, `remaining_amount` defaults to `total_amount` at creation but can be set lower (still
  `>= 0` and `<= total_amount`) via an optional `initialRemainingBalance` on `Debt.createManual` (used by the
  debt import flow, via its optional `SaldoPendiente` column) - not yet exposed on the single manual-debt-creation
  API/form, which still always starts at the full `total_amount`
- allowed source types: `MANUAL`, `INSTALLMENT_EXPENSE`
- allowed states: `ACTIVE`, `PAID`, `CANCELLED`
- foreign keys to account, account participant membership, and optional origin expense

Indexes:

- `idx_debts_account_id`
- `idx_debts_account_state_start`
- `idx_debts_account_source_type`
- `idx_debts_account_participant`
- `idx_debts_origin_expense`

### debt_payments

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `account_id BIGINT NOT NULL`
- `debt_id BIGINT NOT NULL`
- `participant_id BIGINT NOT NULL`
- `payment_type VARCHAR(30) NOT NULL`
- `amount NUMERIC(19,2) NOT NULL` - derived total (`capital_amount + interest_amount`), kept for backward compatibility
- `capital_amount NUMERIC(19,2) NOT NULL` - portion applied to the debt's remaining balance
- `interest_amount NUMERIC(19,2) NOT NULL DEFAULT 0` - portion recorded for reporting only, never reduces the balance
- `currency VARCHAR(3) NOT NULL DEFAULT 'COP'`
- `payment_date DATE NOT NULL`
- `notes VARCHAR(1000) NULL`
- `status VARCHAR(20) NOT NULL`
- `cashflow_treatment VARCHAR(30) NOT NULL DEFAULT 'CASH_OUTFLOW'` - how the payment counts in cash analytics
  (`CASH_OUTFLOW`: subtracted as a cash outflow; `ALREADY_WITHHELD`: the amount was withheld before the registered income
  arrived, so it is not subtracted again). It never changes capital/interest or debt indicators.
- audit fields

Constraints:

- `amount > 0`
- `capital_amount > 0`
- `chk_debt_payments_cashflow_treatment`: `cashflow_treatment IN ('CASH_OUTFLOW','ALREADY_WITHHELD')`
- `cashflow_treatment` was added by `V26__debt_payment_cashflow_treatment.sql`; every pre-existing row is `CASH_OUTFLOW` (never reclassified automatically)
- `interest_amount >= 0`
- allowed payment types: `INSTALLMENT`, `CAPITAL_PAYMENT`
- allowed statuses: `ACTIVE`, `CANCELLED`
- foreign keys to account-scoped debts and account participant membership
- application-level rule (not a DB constraint): `interest_amount` must be `0` for `CAPITAL_PAYMENT` rows
- `capital_amount`/`interest_amount` were added by `V20__debt_payment_capital_interest_split.sql`; rows created
  before that migration were backfilled with `capital_amount = amount`, `interest_amount = 0` (no retroactive
  recalculation of what portion was "really" interest)

Indexes:

- `idx_debt_payments_account_id`
- `idx_debt_payments_account_debt`
- `idx_debt_payments_account_payment_date`
- `idx_debt_payments_account_participant`
- `idx_debt_payments_account_status`
- `idx_debt_payments_account_payment_type`

### budgets

Monthly account budget.

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `account_id BIGINT NOT NULL`
- `year INTEGER NOT NULL`
- `month INTEGER NOT NULL`
- `name VARCHAR(150) NULL`
- `status VARCHAR(30) NOT NULL`
- `period_type VARCHAR(30) NOT NULL` (EF-07, V34): `CALENDAR_MONTH` or `FINANCIAL_CYCLE`
- `period_start DATE NOT NULL`, `period_end DATE NOT NULL` (EF-07, V34): immutable snapshot of the executed range
- audit fields

`(year, month)` is the LABEL (month of closing); the executed range is `[period_start, period_end]`. There is no `description` column on `budgets`.

Constraints:

- unique `(account_id, year, month)`
- `year BETWEEN 2000 AND 2100 AND month BETWEEN 1 AND 12`
- foreign key to accounts
- `chk_budgets_period_type`, `chk_budgets_period_range` (start <= end, at most 62 days)
- trigger `trg_budgets_period_no_overlap`: ranges of one account never overlap (SQLSTATE 23P01, constraint name `ex_budgets_account_period_no_overlap`; advisory lock per account)
- trigger `trg_budgets_default_period`: legacy inserts without snapshot columns get the calendar month

Indexes:

- `idx_budgets_account_period`
- `idx_budgets_account_period_range` (account_id, period_start, period_end)

### sub_budgets

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `account_id BIGINT NOT NULL`
- `budget_id BIGINT NOT NULL`
- `category_id BIGINT NULL`
- `participant_id BIGINT NULL`
- `debt_id BIGINT NULL`
- `name VARCHAR(120) NOT NULL`
- `planned_amount NUMERIC(19,2) NOT NULL`
- `planned_currency VARCHAR(3) NOT NULL DEFAULT 'COP'`
- `spent_amount NUMERIC(19,2) NOT NULL DEFAULT 0`
- `spent_currency VARCHAR(3) NOT NULL DEFAULT 'COP'`
- `source_type VARCHAR(50) NOT NULL`
- `status VARCHAR(30) NOT NULL`
- audit fields

Constraints:

- `planned_amount >= 0`
- `spent_amount >= 0`
- allowed source types: `MANUAL`, `DEBT_DERIVED`
- allowed statuses: `ACTIVE`, `INACTIVE`
- debt-derived sub-budgets require `debt_id`
- manual sub-budgets cannot reference `debt_id`
- foreign keys to budgets, categories, optional participant membership, and optional debt

Read model note:

- Manual sub-budget `spentAmount` in API responses is calculated dynamically from active simple expenses in the same account/month/category with `source_type IN ('MANUAL', 'IMPORT')`.
- When `participant_id` is present, dynamic manual execution is scoped to that participant. When it is null, execution remains global by category.
- `source_type = 'DEBT_PAYMENT'` expenses are excluded from manual budget execution to avoid double counting debt payments.

Indexes:

- `idx_sub_budgets_budget_id`
- `idx_sub_budgets_account_participant`
- `idx_sub_budgets_debt_id`

### budget_impacts

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `account_id BIGINT NOT NULL`
- `budget_id BIGINT NOT NULL`
- `sub_budget_id BIGINT NULL`
- `expense_id BIGINT NULL`
- `debt_id BIGINT NULL`
- `period_year INTEGER NOT NULL`
- `period_month INTEGER NOT NULL`
- `expected_amount NUMERIC(19,2) NOT NULL`
- `expected_currency VARCHAR(3) NOT NULL DEFAULT 'COP'`
- `paid_amount NUMERIC(19,2) NOT NULL DEFAULT 0`
- `paid_currency VARCHAR(3) NOT NULL DEFAULT 'COP'`
- `status VARCHAR(30) NOT NULL`
- `source_type VARCHAR(50) NOT NULL`
- audit fields

Constraints:

- `expected_amount > 0`
- `paid_amount >= 0`
- `paid_amount <= expected_amount`
- `period_month BETWEEN 1 AND 12`
- allowed statuses: `ACTIVE`, `PAID`, `CANCELLED`
- allowed source types: `DEBT_INSTALLMENT`
- current impacts are debt/installment-oriented and require `debt_id`

Indexes:

- `idx_budget_impacts_account_period`
- `idx_budget_impacts_budget_id`
- `idx_budget_impacts_debt_id`
- `idx_budget_impacts_expense_id`

### incomes

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `account_id BIGINT NOT NULL`
- `category_id BIGINT NOT NULL`
- `participant_id BIGINT NOT NULL`
- `description VARCHAR(500) NOT NULL`
- `amount NUMERIC(19,2) NOT NULL`
- `currency VARCHAR(3) NOT NULL DEFAULT 'COP'`
- `income_date DATE NOT NULL`
- `status VARCHAR(30) NOT NULL`
- audit fields

Indexes:

- `idx_incomes_account_period`
- `idx_incomes_account_participant`

### audit_events

Columns:

- `id BIGSERIAL PRIMARY KEY`
- `event_type VARCHAR(100) NOT NULL`
- `aggregate_type VARCHAR(100) NOT NULL`
- `aggregate_id BIGINT NULL`
- `account_id BIGINT NULL`
- `actor_user_id BIGINT NULL`
- `actor_participant_id BIGINT NULL`
- `occurred_at TIMESTAMPTZ NOT NULL`
- `correlation_id VARCHAR(100) NULL`
- `metadata_json JSONB NULL`
- `previous_state_json JSONB NULL`
- `new_state_json JSONB NULL`

Indexes:

- `idx_audit_events_account_occurred_at`
- `idx_audit_events_actor_user_id`
- `idx_audit_events_aggregate`
- `idx_audit_events_correlation_id`

## Audit Fields

Use these fields on main financial tables:

```text
created_at TIMESTAMPTZ NOT NULL
updated_at TIMESTAMPTZ NOT NULL
created_by BIGINT NULL
updated_by BIGINT NULL
```

Main tables requiring audit fields:

- `participants`
- `accounts`
- `account_participants`
- `categories`
- `payment_methods`
- `expenses`
- `debts`
- `debt_payments`
- `budgets`
- `sub_budgets`
- `budget_impacts`
- `incomes`

## Recommended Constraint Strategy

- Use foreign keys for referential integrity.
- Use unique constraints for account-scoped names where needed.
- Use `CHECK` constraints for states and positive amounts.
- Avoid PostgreSQL enum types in the MVP to keep migrations easier.

## EF-06 — Receivables (V30–V32)

Additive, independent of `debts`. Third parties are `counterparties` (not participants). Single ledger `receivable_movements`
(`OPENING_BALANCE`, `DISBURSEMENT`, `COLLECTION`; capital and interest separate, partial dates via `date_precision`, explicit immutable `cash_effect`;
`ALREADY_RECORDED_ELSEWHERE` carries `cash_reference_kind/id/text`: an Easy Finance expense/income id checked by the application (no FK) or an
unverified external text). `receivables` stores aggregates (`opening/disbursed/recovered/interest/outstanding`, `ledger_revision`) guarded by CHECKs and by
an application consistency guard. `receivable_terms` holds versioned informational terms (`version_number` = registration order, `logical_position` =
logical order, corrections inherit the position). `receivable_idempotency_keys` is the transactional idempotency registry. All compound CHECKs are
`(expr) IS TRUE` (NULL-safe); triggers make content immutable and enforce same-transaction replacements/corrections. No existing table changes; no
expenses/incomes/budget impacts are ever created by this module (cash integration is EF-09).

## Outside the MVP

No mutual debt tables.

## Pending Decisions

- Whether `created_by` and `updated_by` reference `users(id)` or are nullable denormalized actor ids for operational resilience. Recommended default: reference `users(id)` when possible.
- Whether `budget_impacts.sub_budget_id` is mandatory for debt-derived impacts.
- Exact state values for archival behavior.

## V27 — expense ↔ debt payment reconciliation (EF-03)
`expenses` adds `reconciled_debt_payment_id`, `reconciliation_difference_treatment` (`PAYMENT_ONLY|PAYMENT_PLUS_EXCESS`), `reconciled_at` (microsecond precision) and `reconciled_by` (FK `users`).
Constraints: null-coherence of the four columns, valid treatment, composite FK `(account_id, reconciled_debt_payment_id) → debt_payments(account_id, id)` (RESTRICT), eligibility provable from the row itself (SIMPLE, MANUAL/IMPORT, no `source_debt_payment_id`, PAID, ACTIVE) and the partial unique index `uq_expenses_reconciled_debt_payment`. No derived amounts are stored; no triggers. See `docs/domain/debt-payment-expense-reconciliation.md`.

## EF-05 additions

- `debts` (V28): `repayment_mode` (`STANDARD` default | `INTEREST_ONLY`), `periodic_interest_rate NUMERIC(9,6)` NULL, `interest_period` NULL (`MONTHLY`), `originated_on` DATE NULL. `INTEREST_ONLY` requires MANUAL source, no installments, rate and period.
- `debt_capital_movements` (V29): `id`, `account_id`, `debt_id` (composite FK to `debts(account_id, id)`, `ON DELETE RESTRICT`), `movement_type` (`INITIAL_PRINCIPAL` | `ADDITIONAL_DISBURSEMENT`), `amount > 0`, `currency` COP, `movement_date` NULL, `date_precision` (`EXACT` | `APPROXIMATE` | `UNKNOWN`), `cash_effect` (CHECK `= 'NONE'` in this phase; EF-09 will widen it together with full cash-inflow support), `status` (`ACTIVE` | `CANCELLED`), `notes`, `idempotency_key VARCHAR(100)` NULL (required by the API for every additional disbursement; NULL only for the internally generated `INITIAL_PRINCIPAL`; CHECK 8-100 chars; partial unique index `(account_id, debt_id, idempotency_key) WHERE idempotency_key IS NOT NULL`), audit columns. One ACTIVE `INITIAL_PRINCIPAL` per debt (partial unique index). See `domain/interest-only-debts.md`.

## EF-07 — Configurable financial cycles (V33–V34)

- `account_period_configs` (V33): `id`, `account_id` FK, `cycle_start_day SMALLINT` (1..28), `effective_year`, `effective_month` (the first LABEL under the new day), `created_at`, `created_by`; `UNIQUE (account_id, effective_year, effective_month)`. Rows are validities: a started validity is immutable history; at most one pending validity (replaced by a new PUT). No row = calendar months.
- `budgets` (V34): `period_type`, `period_start`, `period_end` added, backfilled to the calendar month, NOT NULL, CHECKs, range index and the two triggers described above. `UNIQUE (account_id, year, month)` is kept. Both scripts are additive and re-runnable (`IF NOT EXISTS`, `WHERE ... IS NULL`, guarded constraints, `CREATE OR REPLACE`).
- Period rule: start(L) = day 1 of month L if S = 1, else day S of month L-1 (inclusive); end(L) = start(L+1) - 1. Day 1 is the calendar month.

## COR-04B — Budget period adaptations (V35)

- `budget_period_adaptations` (V35): `id`, `account_id` FK `accounts(id)` `ON DELETE RESTRICT`, `plan_hash VARCHAR(64)` (CHECK lowercase hex SHA-256), `applied_by BIGINT` NULL (user id), `applied_at TIMESTAMPTZ` default `NOW()`, `items_count INTEGER` (>= 0), `summary_json JSONB` (`businessDate` and the adapted budgets with their previous/new type and range); `UNIQUE (account_id, plan_hash)` (idempotency key of the apply: a replay of an applied hash finds the row and writes nothing); index `(account_id, applied_at)`. One row per applied plan.
- Additive and re-runnable (`CREATE TABLE IF NOT EXISTS`, `CREATE INDEX IF NOT EXISTS`); no existing table, row, constraint or trigger changes. The adaptation itself only updates `budgets.period_type`, `period_start`, `period_end`, `updated_at`, `updated_by` (through the V34 overlap trigger and its per-account advisory lock). See `docs/api/budget-period-adaptation-cor04b.md`.

## EF-08 — Balances, transfers and bank reconciliation (V36–V38)

All three scripts are additive and re-runnable (`IF NOT EXISTS`, guarded constraints, `CREATE OR REPLACE VIEW`); no backfill. The only change to an existing table is the nullable `incomes.financial_account_id`.

- `financial_accounts` (V36): `kind` (`CASH|BANK_ACCOUNT|DIGITAL_WALLET|CREDIT_CARD`; liquid vs liability derived from it), `owner_participant_id` (composite FK to `account_participants`), `status`, `normalized_name` (partial unique index over ACTIVE rows), `UNIQUE (account_id, id)` for composite FKs.
- `financial_account_opening_balances` (V36): opening balance at the CLOSE of `balance_date`; one ACTIVE per financial account (partial unique index); `idempotency_key` + `request_hash` (unique per account); replaced rows become `CANCELLED`.
- `payment_method_account_links` (V36): history of payment method to financial account links, `effective_from`/`effective_to`, `backdated`, composite FKs (same account); one open link per method; trigger `trg_pm_links_no_overlap` (advisory lock, raises `ex_pm_links_no_overlap`). Resolution is by movement date; movements before the first link stay unassigned.
- `account_transfers` (V37): `transfer_kind` (`ASSET_TRANSFER|LIABILITY_PAYMENT`, derived), `transfer_subtype` (`CASH_WITHDRAWAL`), `amount > 0`, from <> to, cancel metadata, idempotency columns.
- `balance_reconciliations` (V37): declared/computed/difference (CHECK difference = declared - computed), `unassigned_count/amount`, `movements_hash`, `plan_hash` (64 hex), `completeness`, `structural_warnings_json`, `data_warnings_json`, `status` (`MATCHED|DIFFERENCE_OPEN|DIFFERENCE_EXPLAINED|CANCELLED`), `cause_code`, idempotency columns.
- `incomes.financial_account_id` (V38): nullable, composite FK `fk_incomes_financial_account (account_id, financial_account_id)`, partial index.
- Views (V38, read-only): `v_effective_payment_events` (EXPENSE PAID/SIMPLE net of EF-03 reconciliation, excluding generated `DEBT_PAYMENT` expenses; `DEBT_PAYMENT` cash outflows), `v_liquidity_movements`, `v_card_liability_movements`. Installment purchases never enter the card liability view; their debt payments do, once. Existing analytics never read these views. See `docs/api/liquidity-ef08.md`.

## EF-09 — Financial flows (V39–V41)

Additive and re-runnable (`IF NOT EXISTS`, guarded constraints, `CREATE OR REPLACE VIEW`); no backfill; compatible with the previous image (every new column is nullable; the old `PARTIAL_EF09_PENDING` completeness value stays valid).

- `debt_capital_movements` (V39): `payment_method_id`, `participant_id` (composite FKs), `cash_none_reason`, `cash_reference_kind` (`EF_INCOME`), `cash_reference_id`; CHECKs `cash_effect IN ('NONE','CASH_INFLOW')`, `cash_ready` (CASH_INFLOW needs EXACT date + method + participant), `none_reason`, `reference`; index `idx_debt_capital_movements_cash`.
- `debt_payments.payment_method_id` (V40): nullable composite FK; CHECK `chk_debt_payments_method_cash_outflow` (a method only with `CASH_OUTFLOW`); partial index.
- `balance_reconciliations.limitations_json` and completeness CHECK `PARTIAL_EF09_PENDING | PARTIAL | COMPLETE` (V41).
- Views (V41, read-only): `v_effective_payment_events` (debt payment method = explicit, reconciled expense or generated expense), `v_extra_cash_events` (loans received, money lent, collections with an EXACT date), extended `v_liquidity_movements` / `v_card_liability_movements`, `v_debt_principal_changes`, `v_receivable_principal_changes`, `v_fe_expense_refs`, `v_fe_income_refs`, `v_fe_expense_base`, `v_fe_income_base` and `v_financial_events` (single classification: one row per component with `economic_class`, `cash_section` and signed deltas of liquidity, card liability, debts, receivables and financial net worth). Existing analytics never read these views. See `docs/api/financial-flows-ef09.md`.
- V42 (integrity correction, views only, `CREATE OR REPLACE`, re-runnable, no data/table change, compatible with the previous image): new `v_debt_origin_dates` (MANUAL debts without an `INITIAL_PRINCIPAL` movement: origin = `debts.start_date` moved back to the first active payment if one predates it; amount = `remaining_amount` + SUM(active capital payments)); `v_debt_principal_changes` adds the origin of MANUAL debts (an `INITIAL_PRINCIPAL` movement with `date_precision = EXACT`, or the row of `v_debt_origin_dates`); `v_receivable_principal_changes` adds `OPENING_BALANCE` movements with an EXACT date; `v_financial_events` gives the same origins a signed `debt_delta` / `receivable_delta` (so snapshots and flows reconcile). Origins with NULL / APPROXIMATE / MONTH / YEAR / UNKNOWN dates are never dated (previous behavior). INSTALLMENT_EXPENSE debts keep their single `DEBT_CREATION` row (no double reversal). `principalAt(asOf)` = current balance - SUM(delta WHERE change_date > asOf): a debt / receivable born after `asOf` contributes 0.

## EF-10 — Funds and financial provisions (V43–V45)

Additive and re-runnable (`IF NOT EXISTS`, guarded constraints, `CREATE OR REPLACE`); new tables and new views only; no backfill; existing tables, constraints, indexes, triggers and views (including `v_financial_events` and the liquidity views) are byte-for-byte unchanged (proved by `V43V45FundsMigrationIT`). Compatible with the previous image: it never touches the new tables.

- `funds` (V43): `kind` (CONTINGENCY|FUTURE_EXPENSE|RECURRING|...), `scope` FAMILY|INDIVIDUAL (`owner_participant_id` required iff INDIVIDUAL), optional `held_financial_account_id` (composite FK), target (`target_amount`, `target_date`, `target_date_precision` EXACT|MONTH|NONE, `recurrence_months`, `expected_amount`; RECURRING needs `target_amount = expected_amount` and a date), `state` ACTIVE|CLOSED|ARCHIVED, `version`, `renewal_count`, idempotency key + request hash. Unique live name per account (`uq_funds_live_name`, not ARCHIVED). The balance is NOT stored: it is derived from movements.
- `fund_target_history` (V43): immutable (trigger) record of every RENEWAL/ADJUSTMENT with previous and new target, previous state and balance at the change.
- `fund_movements` (V44): OPENING_BALANCE and CONTRIBUTION add, WITHDRAWAL and UTILIZATION subtract. Optional `expense_id` (utilizations) and `transfer_id` (TRANSFERRED contributions), composite account-scoped FKs. Immutable (only ACTIVE->CANCELLED); at most one ACTIVE opening per fund; per-fund idempotency key.
- Balance guarantee: the application validates the whole chronological sequence under `SELECT ... FOR UPDATE` of the fund (end-of-day balance >= 0 at every date; inflows of a day count before outflows). Defensive backstop: DEFERRED constraint triggers `trg_fund_movements_balance_ins/_upd` (function `fund_movements_check_balance`, locks the fund) reject any commit that would leave a negative point. The guarantee is therefore applicative AND enforced by the database.
- Views (V45): `v_fund_balances`, `v_fund_expense_coverage` (read-only, new).
- Lock order: account FOR SHARE -> idempotency advisory lock -> fund FOR UPDATE -> held financial account FOR SHARE -> transfer / expense FOR UPDATE.
- No EF-09 event or cash movement is produced by funds: a virtual fund is a reserve, not money movement.

## EF-11 — Credit-card billing and management (V46–V49)

Additive and re-runnable; new tables and new views only (plus two nullable columns in the EF-10 fund tables); no backfill; the legacy views (`v_card_liability_movements`, `v_financial_events`, `v_liquidity_movements`) are NOT modified and are obsolete (kept for the previous image).

- `card_terms` (V46): versioned DECLARED terms (limit, cut rule FIXED_DAY|PER_STATEMENT, due rule DAYS_AFTER_CUT|FIXED_DAY|PER_STATEMENT, informative rates). Trigger: no overlap of active versions, immutable except closing `effective_to` / cancelling.
- `card_opening_composition` (V46): declared_total = installment_capital (calculated, ids + hash frozen) + revolving_balance; one ACTIVE per card.
- `card_statements` (V47): bank-declared statements, immutable (only ACTIVE -> CANCELLED), no overlap of ACTIVE periods per card, `replaces_statement_id`.
- `card_movements` (V48): charges (INTEREST, LATE_INTEREST, FEE, INSURANCE, TAX, OTHER_CHARGE; NEW_CHARGE or CLASSIFY_EXISTING_EXPENSE) and credits (REFUND with expense, CHARGE_REVERSAL with reversed_kind, OTHER_CREDIT). Immutable, cancel only.
- `card_statement_reconciliations` (V48): immutable comparison + causes + `movements_hash` (stale detection).
- `funds.card_financial_account_id`, `fund_movements.card_payment_transfer_id` (V48, nullable; WITHDRAWAL only). `fund_movements_immutable()` also covers the new column.
- Views (V49): `v_card_expense_charges_v2`, `v_card_liability_events_v2` (THE canonical card liability: every card charge whatever its payment state), `v_card_expense_reclass_v2`, `v_fe_expense_base_v2`, `v_financial_events_v2` (EF-09 events + card liability delta + card movements), `v_card_billing_periods`, `v_card_obligations`.
- Installment-purchase capital is the purchase debt (`INSTALLMENT_EXPENSE`), never a card liability; cupo used = revolving liability + installment capital, counted once.
- Lock order: account FOR SHARE -> idempotency key -> card financial account FOR UPDATE -> statement -> referenced expense / transfer FOR UPDATE.

## EF-12 — Complete net worth: assets, valuations, capitalizations, disposals (V50–V52)

Additive and re-runnable (`CREATE ... IF NOT EXISTS` / `CREATE OR REPLACE` / drop-create of own triggers); new tables and new views only; no backfill; V41/V42/V49 views are NOT modified (`v_financial_events_v2` stays as the previous image knows it; the application reads `v_financial_events_v3`). Verified by `V50V52AssetsMigrationIT` (byte-for-byte structure/constraints/indexes/triggers/views/rows of everything pre-existing, v3 = v2 without assets, guards, immutability, twice with rows present).

- `assets` (V50): name (unique among non-ARCHIVED, case-insensitive), kind, scope FAMILY|INDIVIDUAL (+ owner), acquisition date with precision, declared acquisition cost, state ACTIVE|DISPOSED|ARCHIVED, optimistic `version`, idempotency key + request hash.
- `asset_ownership_versions` (V50): percent 0..100 in force from `effective_from` (one ACTIVE per asset+date), origin INITIAL|ADJUSTMENT|DISPOSAL (+ `disposal_id`), cancel/replace chain.
- `asset_valuations` (V50): DECLARED commercial value of the WHOLE asset at a date (one ACTIVE per asset+date), method, cancel/replace chain. The value of an asset at a date = last ACTIVE valuation <= date x ownership percent in force; before the first valuation it is NOT_RECOGNIZED (excluded, never zero). Never interpolated, never extrapolated backwards; capitalized improvements never raise it.
- `asset_debt_links` (V50): informative link asset - debt (one ACTIVE link per debt). Moves no figure.
- `asset_records_immutable()` + triggers (V50/V51): valuations, ownership versions, debt links, capitalizations and disposals are immutable except ACTIVE -> CANCELLED; never deleted. `asset_disposal_incomes` is fully immutable.
- `asset_capitalizations` (V51): treatment ACQUISITION|IMPROVEMENT (reclassify the expense out of consumption) | MAINTENANCE (only associates), expense, amount, cancel/replace chain. Exclusive with the other reclassifications of the same expense (money lent `EF_EXPENSE`, card CLASSIFY / REFUND): ONE accumulated guard in both directions.
- `asset_disposals` (V51) + `asset_disposal_incomes`: frozen carrying value, proceeds = sum of the referenced ACTIVE incomes, recovery of value, gain/loss, `valuation_id` used. The cumulative amount referenced on an income is shared with the EF-09 income references (loan / collection).
- Views (V52): `v_asset_valuation_intervals`, `v_asset_ownership_intervals` (step intervals `valid_from` / `valid_to` exclusive over the ACTIVE rows, LEAD), `v_financial_events_v3` = v2 + overlay: per ACTIVE ACQUISITION / IMPROVEMENT a consumption reversal row (class CONSUMPTION, section NONE, consumption -c, financial net worth +c) and an asset row (class ASSET_ACQUISITION / ASSET_IMPROVEMENT, financial net worth -c); per disposal income a reversal row (class OPERATING_INCOME, liquidity -a, net worth -a) and a PROCEEDS row (class ASSET_DISPOSAL_PROCEEDS, section DISINVESTMENT, liquidity +a, net worth +a). Money and the financial net worth are unchanged by both reclassifications.
- Lock order: account FOR SHARE -> idempotency key -> asset FOR UPDATE -> expenses / incomes by id FOR UPDATE -> debt.
