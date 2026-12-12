# EF-09 — Consumption, cash flow and financial net worth variation

Base path `/api/v1/accounts/{accountId}/analytics`. Reads: any active member (401 without a valid JWT, 404 for non members, no cross-account leaks). All endpoints are pure reads over one consistent snapshot. The scope is ALWAYS the FINANCIAL net worth.

## Endpoints
| Method | Path | Notes |
|---|---|---|
| GET | `/financial-flows?from&to&groupBy&periodType&cycleStartDay&participantId` | `groupBy=TOTAL` (default) or `PERIOD` (EF-07 periods; `periodType` CALENDAR_MONTH default, FINANCIAL_CYCLE, RETROSPECTIVE_CYCLE + `cycleStartDay`). Range <= 10 years, `to` <= today. |
| GET | `/financial-position?asOf` | liquidity + receivables principal - debts principal - card liabilities at a date (default today). |
| GET | `/financial-events?from&to&economicClass&page&size` | the classified events behind the indicators (audit trail). `size` <= 200. |

Errors (422 unless noted): `FLOWS_RANGE_INVALID`, `TO_IN_FUTURE`, `FLOWS_RANGE_TOO_LARGE`, `FLOWS_GROUP_BY_INVALID`, `FLOWS_PARTICIPANT_INVALID`, `ASOF_IN_FUTURE`, `PAGINATION_INVALID`, `ECONOMIC_CLASS_INVALID`, `PERIOD_CYCLE_START_DAY_REQUIRED|NOT_ALLOWED`.

## Response of `/financial-flows`
`scope="FINANCIAL"`, `totalNetWorth=null` (EF-12 extension point), `periods[]` (empty with `TOTAL`), `total`, each with:
- `consumption {nonFinancial, financialCost{paid, withheld}, total, monetaryTotal}`: `total = nonFinancial + paid + withheld`; `monetaryTotal = total - withheld`.
- `income {operating, financial, total}`: registered incomes (already net) + interest collected on money lent (financial income, never an income row).
- `economicResult = income.total - consumption.monetaryTotal`. The retained interest is informative: the registered income is already net of it, so it is NOT subtracted again.
- `cash {operating{inflows,outflows}, financing{loanProceeds, principalRepaid, interestPaid}, lending{disbursed, recovered}, financialIncome, transfersNet, netLiquidityChange, cardLiabilityChange}`: only events with an EXACT date after the opening of the account that owns them. `null` when no account is initialized.
- `nonMonetary {withheldInterestCost, withheldPrincipal}`: `ALREADY_WITHHELD` payments (no money moves).
- `financialNetWorthChange {byFlows{incomes, monetaryConsumption, withheldPrincipal, total}, bySnapshots{start,end,delta}|null, difference, explanations[], unexplained}`: `byFlows.total = economicResult + withheldPrincipal`. `bySnapshots` compares the financial net position at `from-1` and `to` (null with `participantId`, or when an opening is missing at `from-1`). `difference = delta - byFlows.total`, explained by `UNASSIGNED_MOVEMENTS`, `MOVEMENTS_NOT_COVERED_BY_BALANCES`, `NON_CASH_MOVEMENTS`.
- Root: `legacyBridge[]` (legacy cash outflow -> economic consumption), `coverage`, `completeness` (`COMPLETE|PARTIAL`), `limitations[]`, `structuralWarnings[]` (`NON_FINANCIAL_ASSETS_NOT_INCLUDED_EF12`; `CONSUMPTION_MAY_INCLUDE_ASSET_ACQUISITIONS_EF12` whenever there is economic consumption), `dataWarnings[]` (`HISTORICAL_MOVEMENTS_WITHOUT_CASH_EFFECT`, informative).

## Completeness (balance, liquidity, position, flows, reconciliations)
`COMPLETE` only if every ACTIVE financial account has an opening, at least one account is initialized, nothing unassigned exists after the cutoff, no loan movement lacks cash effect and reason after the cutoff, and the date does not precede an opening. Otherwise `PARTIAL` with `limitations[]`: `ACCOUNT_NOT_INITIALIZED`, `COVERAGE_BEFORE_OPENING`, `UNASSIGNED_MOVEMENTS` (count, net, bySourceType), `UNDATED_FINANCING_MOVEMENTS` (count, amount), `UNRESOLVED_CASH_REFERENCE`. Historical `NONE` movements (e.g. a 50M debt without cash effect, undated or dated before the cutoff) never degrade it. Reconciliations persist `completeness` and `limitations_json`; `planHash` includes a completeness fingerprint.

## EF-08 views changes (additive)
`completeness` is now `COMPLETE|PARTIAL` (was `PARTIAL_EF09_PENDING`, still readable in old rows); `structuralWarnings` is empty; new `limitations[]`; balances add `loanProceeds`, `moneyLent`, `collections`. Ledger / balances / liquidity / reconciliations know the new source types `LOAN_DISBURSEMENT`, `RECEIVABLE_DISBURSEMENT`, `RECEIVABLE_COLLECTION` (cards: `*_CHARGE` / `*_PAYMENT`); `BalanceMath` fails loudly on an unknown source type.

## Debt changes
- `POST /debts/{id}/capital-movements`: new `cashEffect=CASH_INFLOW` with `paymentMethodId` (active, not a credit card), `participantId`, exact `movementDate` (not future, after the opening of the resolved account); `cashNoneReason` (`ALREADY_RECORDED_ELSEWHERE|NON_CASH|HISTORICAL_PRE_REGISTRATION`) and `cashReference{kind: EF_INCOME, id}` with `NONE`. Errors: `CAPITAL_MOVEMENT_CASH_NOT_READY`, `CAPITAL_MOVEMENT_CASH_BEFORE_OPENING`, `CAPITAL_MOVEMENT_PAYMENT_METHOD_INVALID`, `CAPITAL_MOVEMENT_PARTICIPANT_INVALID`, `CAPITAL_MOVEMENT_DATE_IN_FUTURE`, `CAPITAL_MOVEMENT_CASH_REFERENCE_INVALID`, `CAPITAL_MOVEMENT_CASH_DATA_NOT_ALLOWED`. Idempotency key unchanged. Without the new fields the behavior is the historical one (no cash).
- register payment: optional `paymentMethodId` (only `CASH_OUTFLOW` without created/reconciled expense); `ALREADY_WITHHELD` with a method gives 422 `DEBT_PAYMENT_METHOD_NOT_ALLOWED`; `DEBT_PAYMENT_METHOD_INVALID` for an unusable method. Payments have no idempotency key (existing design).

## Final adjustments (EF-09 closing)

### Permissions homologated with EF-08 (403)
EF-08 only lets a MEMBER receive an income in a financial account **it owns** (`ownerParticipantId` = the member; an account without owner is not "owned"), 403 `INCOME_DESTINATION_NOT_ALLOWED`. EF-09 applies the same criterion (same HTTP 403, `{code,message}` structure) to every money movement that lands in a financial account, with one error code per module (as EF-08 used one per operation):

| Operation (MEMBER only; OWNER/ACCOUNT_ADMIN are never restricted) | Error 403 |
|---|---|
| `POST /debts/{id}/capital-movements` with `cashEffect=CASH_INFLOW`; `POST .../capital-movements/{mid}/cancel` of a `CASH_INFLOW` movement | `DEBT_FINANCIAL_ACCOUNT_NOT_ALLOWED` |
| Debt payment with `paymentMethodId` (explicit, or with an associated expense): create, `PUT` (old date AND new date), `PATCH .../cashflow-treatment`, `DELETE` | `DEBT_FINANCIAL_ACCOUNT_NOT_ALLOWED` |
| Receivable movement with `cashEffect <> NONE`: register, replace (the replaced AND the new movement) and cancel | `RECEIVABLE_FINANCIAL_ACCOUNT_NOT_ALLOWED` |

The financial account is resolved from the payment method through the link in force on the movement date (same resolution as the liquidity views). A method without a linked account is **not** blocked (the movement stays unassigned). Movements without cash effect (`NONE`), payments without method, `ALREADY_WITHHELD`, expenses and everything legacy behave exactly as before. The check runs inside the write transaction after the account/debt/payment-method locks (the resolved financial account is locked FOR SHARE); a rejection writes nothing and records no audit event. Limitation: a debt payment backed by an expense (no explicit method of its own) is cancelled/edited under the expense rules.

### Two different "net" figures (D2)
- `GET /liquidity`: `liquidNetPosition` = `liquidTotal - liabilityTotal` (liquidity minus card liabilities). `financialNetPosition` is kept (EF-08 compatibility) with the same value and is **deprecated**: it is NOT the financial net worth.
- `GET /analytics/financial-position`: `financialNetPosition` = liquidity + `receivablesPrincipal` - `debtsPrincipal` - `cardLiabilities` (components explicit). New `reconciliationToLiquidity {liquidity, cardLiabilities, liquidNetPosition, receivablesPrincipal, debtsPrincipal, financialNetPosition, formula}` bridges both: `liquidNetPosition` (equals `/liquidity.liquidNetPosition` at the same date) + receivables - debts = `financialNetPosition`. Covered by a numeric test.

### Capital movement contract (D5)
Create response: `{movement, debt, replayed}`; `replayed=true` (HTTP 200) on an idempotent retry, `false` (HTTP 201) otherwise. Reads (create, replay, list) return `cashReference {kind: EF_INCOME, id}`, the same object the request accepts. The EF-09-only field `cashReferenceIncomeId` was never public in a released contract and was removed.

### Periods (D6)
`periodType=RETROSPECTIVE_CYCLE` without `cycleStartDay` is 422 `PERIOD_CYCLE_START_DAY_REQUIRED` with any `groupBy` (also `TOTAL`).

### CASH_INFLOW with a method without a linked account (D7, documented decision)
It is accepted (201). The movement cannot be assigned to any financial account, so it appears as `UNASSIGNED_MOVEMENTS` and completeness is `PARTIAL` until the method is linked (the same treatment as expenses). Not rejected on purpose: no money, security or contract integrity is at stake (the figure is never imputed to a balance, and the MEMBER rule above does not depend on it), and blocking it would reject legitimate loans received before the method is configured. `UNRESOLVED_CASH_REFERENCE` is a different limitation (an unverifiable `cashReference`).

## Integrity correction (V42)

### 1. Historical reconstruction (`financial-position?asOf`, `bySnapshots`)
`principalAt(asOf) = current balance - SUM(exact-dated changes after asOf)`. A debt / receivable that did not exist yet contributes 0 and one that existed contributes its rebuilt balance; cancelled ones stay excluded. What "existence" is, per kind (reversed exactly once, never two components at once):

| Kind | Existence (date, amount) |
|---|---|
| Debt `INSTALLMENT_EXPENSE` | `DEBT_CREATION`: date of the origin expense, total amount (unchanged since V41). No other origin row is added. |
| MANUAL debt with an `INITIAL_PRINCIPAL` movement | that movement, **only with `datePrecision = EXACT`**: its date and amount. |
| MANUAL debt without `INITIAL_PRINCIPAL` | `debts.start_date` (moved back to the first active payment if one predates it, so a balance is never negative); amount = remaining + active capital payments = the principal it had at the start. |
| Receivable | its `OPENING_BALANCE` movement, **only with `datePrecision = EXACT`**. |

Origins with a NULL / APPROXIMATE / MONTH / YEAR / UNKNOWN date are **never dated**: they keep the previous treatment (counted in full at every past date), the figures do not change (e.g. a 50M debt with an undated initial principal and an APPROXIMATE additional disbursement) and they are announced in `dataWarnings` as `DEBT_ORIGIN_DATE_UNCERTAIN` / `RECEIVABLE_ORIGIN_DATE_UNCERTAIN` (`count`, `currentPrincipal`; in `financial-flows` when `bySnapshots` is computed, in `financial-position` only when `asOf` is before today). They do not degrade `completeness` (informative). A debt with a future `start_date` is not part of today's position until that date.
The same origin appears in `financial-events` as a `NON_CASH_OR_UNDATED` row (`DEBT_ORIGIN` flag for debts without initial principal movement; the existing `DEBT_CAPITAL_MOVEMENT` / `RECEIVABLE_MOVEMENT` rows now carry the delta for `INITIAL_PRINCIPAL` / `OPENING_BALANCE` with EXACT date) with `debtDelta` / `receivableDelta`, so a debt or receivable created inside a period is explained as `NON_CASH_MOVEMENTS` and `unexplained` stays 0.

### 2. Accumulated cash references (`ALREADY_RECORDED_ELSEWHERE`)
The sum of the ACTIVE movements that reference the same expense / income cannot exceed its effective amount: expense = EF-03 net amount (as in the classification); income = `amount`. Counted against an **expense**: receivable `DISBURSEMENT` capital (`EF_EXPENSE`). Against an **income**: loans received (`debt_capital_movements`, `EF_INCOME`) + receivable `COLLECTION` capital + interest (`EF_INCOME`). Cancelled movements do not count; a replacement excludes the movement it replaces; an idempotent replay returns before validating (never validated against itself); previews report the same error without locking.
- `422 CASH_REFERENCE_EXCEEDS_RECORD` (same code for receivables and debts): `The referenced expense|income has an amount of X, of which Y is already referenced by other active movements; this movement adds Z.` (no personal data).
- `422 CASH_REFERENCE_NOT_FOUND` also when the referenced record is not ACTIVE (cancelled, not a simple expense).
- Concurrency / lock order: the referenced row is locked `FOR UPDATE` after the debt / receivable row and **before** the sums are read. Order: account row (shared, debts only) -> debt or receivable row -> referenced income / expense row. Income / expense writers lock only their own row first, so there is no cycle. Two simultaneous registrations against the same record serialize: only what fits is accepted.

### 3. Existing inconsistent data (never modified)
`dataWarnings` of `financial-flows`: `REFERENCE_AMOUNT_EXCEEDS_RECORD` (`count`, `excessAmount`, `expenseIds[]`, `incomeIds[]`: active references add up to more than the record; the classification keeps capping them, figures unchanged) and `REFERENCE_RECORD_UNAVAILABLE` (`count`, `referencedAmount`, `expenseIds[]`, `incomeIds[]`: the referenced expense / income is cancelled, deleted, or not a reclassifiable simple expense; the reference has no effect). Decision: they are data findings, they do **not** degrade `completeness`.

### 4. Editing / cancelling the referenced record
`409 RECORD_REFERENCED_BY_CASH_MOVEMENTS` when the change leaves active references invalid; changes that do not affect them (description, date, category, payment state, raising the amount) work as before; records nobody references behave exactly as before.
- Cancel an income (`PATCH /incomes/{id}/cancel`) or an expense (`PATCH /expenses/{id}/cancel`) referenced by active movements.
- `PUT` an income / expense with an amount lower than the referenced sum.
- Reconcile (EF-03) an expense referenced by active money-lent movements (reconciling changes its effective amount; the referenced expense must be freed first).
Not implemented (not ambiguous enough to block): changing the payment method / paid state of a referenced expense (does not alter the reference), and references that combine kinds the classification never reads (a collection pointing to an expense).
