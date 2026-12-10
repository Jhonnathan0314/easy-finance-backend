# EF-04 — Derived financial state of installment purchases

Status: implemented on branch `feature/ef-04-installment-financial-state`. No migration, no persisted data, not deployed.

## 1. Four different "states" (never mix them)
| Concept | Where | Meaning | Who changes it |
|---|---|---|---|
| Record state (`status`) | `expenses.status` ACTIVE/CANCELLED | Lifecycle of the record. | Cancel operations. |
| Registered payment state (`paymentState`) | `expenses.payment_state` PENDING/PARTIAL/IN_POCKET/PAID | Historical, **recorded** state of a simple expense (drives cash flow, credit-card closing). For an INSTALLMENT purchase it is always `PENDING` (the request has no `paymentState`; any value sent is ignored) and is **never** synchronized with the debt. | The user (simple expenses only). |
| Derived financial state (`financialState`) | computed on read | Financial situation of an INSTALLMENT purchase derived from its debt. Never persisted. `null` for SIMPLE expenses. | Nobody: it follows the debt and its ACTIVE payments. |
| Debt state (`debts.state`) | `debts.state` ACTIVE/PAID/CANCELLED | State of the obligation. | Debt payments / cancel debt. |

## 2. Rules (precedence order; first match wins)
Inputs: purchase amount and status; debt `totalAmount` (**original capital** = purchase amount; it excludes interest and `scheduledTotalAmount`),
`remainingBalance` (stored), `state`; capital and interest summed over **ACTIVE** payments only. Interest never amortizes capital.

1. `REQUIRES_REVIEW`: no debt; original capital != purchase amount; amortized capital < 0 or > original; balance < 0;
   balance != original - amortized; interest < 0; debt PAID with balance > 0; debt ACTIVE with capital fully amortized;
   purchase CANCELLED with a debt that is not CANCELLED.
2. `NO_ACTIVE_OBLIGATION`: debt CANCELLED (consistent figures). A cancelled debt is **never** SETTLED.
3. `SETTLED`: debt PAID (capital fully amortized, balance 0).
4. `PARTIALLY_PAID`: debt ACTIVE and 0 < amortized < original.
5. `PENDING`: debt ACTIVE without amortized capital (no payments, only interest, or cancelled payments).

Ambiguous cases decided: debt CANCELLED with an ACTIVE purchase -> `NO_ACTIVE_OBLIGATION` (the obligation no longer exists; the app
cancels both together, so this only appears through direct data changes); debt CANCELLED with amortized capital -> `NO_ACTIVE_OBLIGATION`
if the figures are consistent (the response keeps the real amortized capital); both cancelled -> `NO_ACTIVE_OBLIGATION`.

### Record status vs derived state in the listing (independent filters)
- `status` (record) and `financialState` (derived) are independent. Historical default: absent `status` = ACTIVE.
- `includeCancelled=true` (optional, default false) without `status` lists ACTIVE and CANCELLED. An explicit `status` always wins over
  `includeCancelled`. Without the parameter the behavior is identical to before.
- `financialState` accepts several values: OR between states, AND with all the other filters (`status`/`includeCancelled`, participant, category, dates, search, `paymentState`, ...).
  NO_ACTIVE_OBLIGATION with a cancelled purchase is therefore reachable with `includeCancelled=true` or `status=CANCELLED`.

### `installmentDebt` of a NO_ACTIVE_OBLIGATION purchase: historical balance, not current obligation
Nothing is modified or invented: `debtState=CANCELLED`, `originalCapital`, `amortizedCapital` and `interestPaid` come from the debt and its ACTIVE payments, and
`pendingCapital` is the stored balance of the cancelled debt (historical balance, **not** a current obligation). Clients must present it as such and must not add it to pending debt.

### Java/SQL consistency (reviewed rule by rule)
`InstallmentFinancialStateSpecification` applies exactly the same nine inconsistency conditions and the same precedence as `InstallmentFinancialStateClassifier`
(original != amount; amortized < 0; amortized > original; balance < 0; balance != original - amortized; interest < 0; PAID with balance > 0;
ACTIVE with amortized = original; cancelled purchase with non-cancelled debt), then CANCELLED -> NO_ACTIVE_OBLIGATION, PAID -> SETTLED, ACTIVE with amortized > 0 -> PARTIALLY_PAID, else PENDING;
no debt -> REQUIRES_REVIEW. Not reachable through the database because of CHECK constraints (covered only by the unit decision table): original capital 0
(`chk_debts_total_amount_positive`), balance > original or negative (`chk_debts_remaining_amount_valid`), negative interest (`chk_debt_payments_interest_amount_non_negative`).

## 3. API
`ExpenseResponse` (additive): `financialState` and `installmentDebt {debtId, debtState, originalCapital, amortizedCapital, pendingCapital,
interestPaid, consistent}`. Both `null` for SIMPLE; without a debt: `financialState=REQUIRES_REVIEW`, `installmentDebt=null`.
`pendingCapital` is the persisted debt balance; the percentage is not sent (compute `amortizedCapital/originalCapital` only when
`consistent` and `originalCapital > 0`).
`GET /expenses?financialState=PENDING&financialState=SETTLED` filters before paginating (implies INSTALLMENT; independent of `paymentState`).

## 4. Implementation
- Single Java rule set: `InstallmentFinancialStateClassifier` (domain). Batch read: one grouped query per page (`JdbcInstallmentDebtFactsAdapter`, debts by
  `origin_expense_id` + `SUM` of ACTIVE payments), no N+1.
- SQL mirror for the filter: `InstallmentFinancialStateSpecification` (correlated subqueries). Equivalence with the Java classifier is verified by
  `InstallmentFinancialStateIT` over a matrix of synthetic cases and both expense statuses. Any rule change must be applied to both.
- `expense-summary` (analytics) is intentionally unchanged: it feeds only the dashboard (own filters), not the expense listing totals.
- Excel export: last column "Estado financiero de compra a cuotas" (empty for SIMPLE); informational, never read on import.

## 5. Financial impact
Read-only. Cash flow (requires `expense_type = SIMPLE`), budgets, EF-02 and EF-03 are untouched; SETTLED does not turn the purchase into a paid simple expense.
