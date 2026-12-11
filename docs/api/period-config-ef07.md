# EF-07 - Configurable financial cycles

Base path `/api/v1/accounts/{accountId}`. All endpoints need a JWT. Reads: any active member. Writes: account admin of an ACTIVE account (403 otherwise; non-members get 404).

## Concepts

- Label `(year, month)` = month in which the period closes. Start inclusive: with day S the period of label L runs from day S of the previous month to the day before day S of L. S = 1 is the calendar month. S is 1..28.
- A change of S is a validity `(cycleStartDay, effectiveYear, effectiveMonth)`: the label from which the new day applies. Labels before it keep the previous rule; the label right before the change is a transition (short or long) period (`transition: true`).
- Budgets keep an immutable snapshot `periodType/periodStart/periodEnd`; execution (expenses, incomes, impacts) uses the snapshot.
- Business date: America/Bogota.

## Endpoints

| Method | Path | Notes |
|---|---|---|
| GET | `/period-config` | `{accountId, businessDate, mode, currentPeriod, configs[], pendingConfig}`. `configs` = started validities, `pendingConfig` = scheduled one or null. |
| PUT | `/period-config` | Body `{cycleStartDay, effectiveYear, effectiveMonth}`. Replaces the pending validity. Same content again = 200 unchanged (idempotent). Audit `ACCOUNT_PERIOD_CONFIG_SET` / `ACCOUNT_PERIOD_CONFIG_REPLACED`. Never touches budgets or transactions. |
| GET | `/periods/resolve` | `?year&month` or `?date`, optional `periodType` (default FINANCIAL_CYCLE = operative), `cycleStartDay` (only with RETROSPECTIVE_CYCLE). |
| GET | `/periods` | Bare array; `count` (default 12, max 60) ending at the last closed period, or `fromYear/fromMonth/toYear/toMonth`. |
| GET | `/budgets/cycle-adaptation-proposal` | `?cycleStartDay&effectiveYear&effectiveMonth`. Read-only. Items with current/proposed range, `suggestedAction` REPLACE_EMPTY / REVIEW_WITH_PLAN / TRANSITION_SHORT_MANUAL / NO_CHANGE and `conflicts[{code,year,month,budgetId}]`. |
| PUT/GET | `/budgets/{year}/{month}` | `?periodType=` optional disambiguation. Response adds `periodType, periodStart, periodEnd, transition`. |

Analytics: `monthly-summary`, `budget-summary`, `budget-vs-expenses` accept `periodType` (default CALENDAR_MONTH) and `cycleStartDay` (RETROSPECTIVE_CYCLE only); responses add `periodType, periodStart, periodEnd`. `cashflow?groupBy=CYCLE` (default mode FINANCIAL_CYCLE) items add `periodStart/periodEnd`; other groupings answer `periodType=CALENDAR_MONTH`. Incomes list accepts `year/month` + `periodType`. Exports with a cycle name the file `...-ciclo_yyyyMMdd-yyyyMMdd`.

## Errors (`{code, message}`)

| HTTP | code | When |
|---|---|---|
| 422 | PERIOD_CONFIG_INVALID_DAY | day outside 1..28 |
| 422 | PERIOD_CONFIG_INVALID_PERIOD | label outside 2000..2100 / month not 1..12 |
| 422 | PERIOD_CONFIG_EFFECTIVE_IN_PAST | label not after the current label, or its first day is not after today |
| 422 | PERIOD_CYCLE_START_DAY_REQUIRED / PERIOD_CYCLE_START_DAY_NOT_ALLOWED | cycleStartDay vs RETROSPECTIVE_CYCLE |
| 422 | PERIOD_QUERY_INVALID | malformed resolve/list query |
| 409 | BUDGET_PERIOD_OVERLAP | a new budget range would overlap another budget of the account |
| 409 | BUDGET_PERIOD_TYPE_CONFLICT | explicit `periodType` differs from the stored budget of that label |
| 422 | ANALYTICS_GROUP_BY_INVALID | groupBy=CYCLE on debt analytics |

## COR-04B: nuevo error en `PUT /period-config`

`422 PERIOD_CONFIG_CONFLICTS_WITH_ADAPTED_BUDGETS` cuando la cuenta ya aplicó una adaptación de presupuestos y la nueva configuración resolvería otro tipo/rango para alguno de los presupuestos adaptados (reemplazar/revertir la vigencia pendiente adaptada o una vigencia que alcance una etiqueta adaptada). El PUT idéntico sigue siendo 200. Cuentas sin adaptaciones: sin cambios. Ver `budget-period-adaptation-cor04b.md`.
