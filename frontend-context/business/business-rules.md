# Business Rules

## Identity And Access

- A user has a 1:1 participant.
- Global roles do not grant direct access to financial data.
- Financial access is always scoped by account membership.
- `SUPER_ADMIN` does not bypass account financial authorization in the MVP.
- Authenticated endpoints revalidate active user and participant status.
- Inactive or blocked users cannot operate with still-valid JWTs.
- A user can update their own `fullName` via `PUT /auth/me`. This always updates `Participant.displayName` to the
  same value in the same transaction; the two fields are never allowed to diverge. Email and password are not
  editable through this endpoint.

## Account Roles

- `ACCOUNT_ADMIN` can manage account settings, members, catalogs, budgets, and all financial records allowed by ownership/admin rules.
- `ACCOUNT_MEMBER` can create/list financial records where permitted, but cannot manage members, catalogs, account settings, or manual budgets.
- Access denied by non-membership is exposed as `ACCOUNT_NOT_FOUND` to avoid account existence leaks.

## Accounts And Members

- New accounts are `ACTIVE`.
- New account creator becomes active `ACCOUNT_ADMIN`.
- A participant cannot be duplicated in the same account.
- At least one active `ACCOUNT_ADMIN` must remain.
- Archived accounts block writes.

## Catalogs

- Categories belong to one account and are either `EXPENSE` or `INCOME`.
- Payment methods belong to one account.
- Inactive categories and payment methods cannot be used for new financial records.
- Category and payment method names are unique per account in their active scope.

## Expenses

- Simple expense creates only an expense.
- Installment expense creates exactly one derived debt and budget impacts.
- Expense amount must be greater than zero.
- Currency is `COP`.
- Expenses expose `sourceType`:
  - `MANUAL` for normal API-created expenses.
  - `IMPORT` for normal imported expenses.
  - `DEBT_PAYMENT` for conceptual expenses associated with a debt payment.
- Cashflow excludes `DEBT_PAYMENT` expenses because the debt payment already represents the real cash movement.
- `INSTALLMENT` expenses cannot be updated or cancelled through the simple expense endpoints in this MVP.
- `DEBT_PAYMENT` expenses cannot be updated (`EXPENSE_DEBT_PAYMENT_UPDATE_NOT_ALLOWED`) or cancelled (`EXPENSE_DEBT_PAYMENT_CANCEL_NOT_ALLOWED`) directly; they must be managed from the associated debt payment.
- `DEBT_PAYMENT` expenses can still be duplicated. The duplicate is always created as `sourceType = MANUAL` with `sourceDebtPaymentId = null` and `sourceDebtId = null`; it has no remaining association with the original debt payment.
- `sourceDebtId` (when present on a `DEBT_PAYMENT` expense) identifies the debt the payment was registered against, resolved and stored at creation time. It may be `null` on expenses created before this field existed.

## Debts And Payments

- Manual debts do not create expenses or budget impacts.
- Installment debts are derived from installment expenses.
- A debt payment is entered as `capitalAmount` + optional `interestAmount` (defaults to `0`). Only `capitalAmount`
  reduces `remainingAmount`; `interestAmount` is recorded on the payment for reporting/analytics only and never
  affects the debt balance. This models a standard bank loan/credit amortization (cuota fija split between capital
  and interest).
- `CAPITAL_PAYMENT` ("abono a capital") never carries an interest amount; a nonzero `interestAmount` on a
  `CAPITAL_PAYMENT` is rejected (`DEBT_PAYMENT_CAPITAL_PAYMENT_INTEREST_NOT_ALLOWED`).
- Capital amount cannot exceed the remaining debt balance.
- A total payment marks the debt `PAID`.
- Payments on `PAID` or `CANCELLED` debts are rejected.
- Debt payment registration uses pessimistic locking to avoid concurrent overpayment.
- Manual debt payment registration can optionally create an associated conceptual expense when `createExpense=true`.
- The associated expense uses the payment's total amount (`capitalAmount + interestAmount`, the real cash outflow); it is explicit, account-scoped, and excluded from cashflow simple outflow.
- Debt payments registered before the capital/interest split existed are treated as 100% capital (`interestAmount = 0`); this is not retroactively recalculated.
- A manual debt can optionally start with an `initialRemainingBalance` lower than `totalAmount` (must be `>= 0` and `<= totalAmount`), for the case of registering/importing a debt that has already been partially paid down elsewhere. When omitted, `remainingAmount` starts equal to `totalAmount` as before.

## Budgets And Impacts

- Budgets are monthly per account: unique `(accountId, year, month)`.
- Budget impacts are generated from derived installment debts.
- One impact is created per installment period.
- For installment expenses, the original expense `totalAmount` may be lower than the financed debt total.
- Budget impacts must total the financed debt amount: `installmentAmount * installmentCount`.
- `installmentAmount * installmentCount` cannot be lower than the original expense `totalAmount`.
- Debt payments are applied chronologically to unpaid impacts.
- Full impact payment marks impact `PAID`; partial payment keeps it `ACTIVE`.
- Manual sub-budgets can be edited; derived sub-budgets cannot.
- Manual sub-budget execution is calculated from active simple expenses in the same budget month/category.
- Manual execution includes `MANUAL` and `IMPORT` expenses and excludes `DEBT_PAYMENT` expenses.

## Income

- Income must use an active `INCOME` category in the same account.
- Income amount must be greater than zero and currency is `COP`.
- Cancelled income cannot be updated.

## Analytics

- Analytics endpoints are read-only.
- Metrics are scoped by account and return zero/empty lists when no data exists.
- Cancelled debts are excluded from financial totals but counted separately.
- Cashflow counts real money movement and avoids double counting debt-payment associated expenses.
- Conceptual expense analytics can include expenses associated with debt payments.
- Budget summary combines manual planned amounts, dynamic manual execution from expenses, and debt impacts.

## Imports

- Expense imports are Excel `.xlsx` only.
- Flow is preview then confirm.
- Preview validates rows and does not create expenses.
- Preview returns parsed row data including optional row-level participant resolution (`participantLabel`, `participantId`).
- Confirm creates expenses only for valid rows and registers debt payments for valid rows marked with debt payment.
- Confirm creates each imported expense with the participant resolved for that row; blank participant falls back to the authenticated participant.
- A row marked with debt payment creates both the imported expense and the debt payment in one transaction.
- Invalid rows remain reported in the batch.
- Confirm is locked per batch to avoid duplicate expenses.
- Confirm is transactional: if one valid row fails, no partial expenses or partial row updates remain.
- Income and annual-budget imports also support optional `Participante` in their templates/previews. For budgets, blank participant means a global sub-budget, while a selected participant creates participant-scoped execution.
- Debt import creates manual debts only (`INSTALLMENT_EXPENSE` debts can only be derived from an installment expense, never imported directly). It follows the same direct validate-then-create pattern as income/categories/payment methods/annual budgets (no persisted batch); if any row is invalid, nothing is created. `ACCOUNT_MEMBER` or `ACCOUNT_ADMIN` can import, matching who can create a manual debt via `POST /debts`. The optional `SaldoPendiente` column sets `initialRemainingBalance` per row.

## Debt payment cash-flow treatment (EF-02)

`RegisterDebtPaymentRequest.cashflowTreatment` (optional, default `CASH_OUTFLOW`):

- `CASH_OUTFLOW` (default, legacy behavior): the payment is a cash outflow in cashflow analytics.
- `ALREADY_WITHHELD`: the amount was already withheld before the registered income arrived (e.g. a payroll-deducted
  libranza). The payment reduces capital and records interest normally, stays in debt / debt-service indicators and in
  budget execution, but is **not** subtracted again from net income in cash analytics.
- It is independent of `createExpense`, except that `ALREADY_WITHHELD` + `createExpense=true` is rejected with HTTP 422
  `DEBT_PAYMENT_ALREADY_WITHHELD_EXPENSE_NOT_ALLOWED` and nothing is persisted.
- It is never inferred from participant, bank, debt name or `createExpense`.
- It cannot be changed through `PUT` (update keeps it); cancellation keeps it and restores the debt as before.

Analytics:

- `GET /analytics/cashflow-summary` adds `totalDebtPaymentAlreadyWithheld`; `totalDebtPaymentOutflow`, `totalOutflow` and
  `netCashflow` only count `CASH_OUTFLOW` payments.
- `GET /analytics/monthly-summary` adds `netCashBalance` = income - cash simple outflow - `CASH_OUTFLOW` debt payments
  (same definition as `netCashflow`; it is NOT a real bank balance). `netBalance` keeps its meaning
  (income - all active expenses) and `totalDebtPaidInMonth` still includes withheld payments.

### Net indicators: `netBalance` vs `netCashBalance` vs `netCashflow`

| Indicator | Endpoint | Definition |
|---|---|---|
| `netBalance` | monthly-summary | Income - **all** active expenses (conceptual; includes installment purchases and expenses linked to debt payments). Unchanged. |
| `netCashBalance` | monthly-summary | Income - paid simple expenses - `CASH_OUTFLOW` debt payments. |
| `netCashflow` | cashflow-summary / cashflow | Same definition as `netCashBalance`, for any date range / grouping. |

**Cash indicators are approximations, not bank balances.** The system does not record the effective payment date of credit-card
statements nor bank account balances; cash movements are dated by the expense/income/payment date registered. Do not label
`netCashBalance` / `netCashflow` as "saldo bancario" or "dinero disponible" in the UI.

### Reclassifying the cash-flow treatment of an existing payment (EF-02)

`PATCH /api/v1/accounts/{accountId}/debts/{debtId}/payments/{paymentId}/cashflow-treatment`

```json
{ "cashflowTreatment": "ALREADY_WITHHELD", "reason": "Pago descontado directamente de nómina" }
```

- Response `200`: the payment (`DebtPaymentResponse`) with the resulting `cashflowTreatment`.
- Works in both directions. Same permissions as editing a debt payment (active account member); non-members get 404.
- Only `cashflowTreatment` (and the technical modification metadata) changes. Capital, interest, amount, date, payment status,
  debt balance/state, budget impacts and associated expenses are untouched; no financial movement is created.
- Allowed for ACTIVE payments of ACTIVE or PAID debts; rejected for cancelled payments (`DEBT_PAYMENT_NOT_ACTIVE`) and cancelled debts (`DEBT_CANCELLED`).
- `ALREADY_WITHHELD` is rejected while the payment has an **active** associated expense (`DEBT_PAYMENT_ALREADY_WITHHELD_EXPENSE_NOT_ALLOWED`).
- `reason` is required: trimmed, 5 to 500 characters (`DEBT_PAYMENT_CASHFLOW_REASON_INVALID`).
- Requesting the current treatment returns 200 with no change and no audit event.
- Concurrency: serialized with the debt row lock used by register/update/cancel.
- Every effective change writes the functional audit event `DEBT_PAYMENT_CASHFLOW_TREATMENT_CHANGED` in the same transaction.
- The traditional `PUT` still cannot change the treatment; it preserves it.
- Cash analytics (`cashflow-summary`, `cashflow`, `monthly-summary.netCashBalance`) change immediately; debt and budget indicators do not.

Example: payment 50, previously `CASH_OUTFLOW`, with income 6,000,000, expenses 500,000 and payment 1,200,000 → `netCashflow` goes from 4,300,000 to 5,500,000 and `totalDebtPaymentAlreadyWithheld` becomes 1,200,000.

## Debt payment ↔ expense reconciliation (EF-03)

- Reconciling links an existing expense and an existing debt payment that are the same operation. It does not delete or change any record and does not change the debt balance, capital or interest.
- The server decides eligibility, differences, blocking reasons and impact; candidates are only possible matches, never confirmed duplicates. The ±10 day search is a starting point and can be widened. No amount tolerance.
- If the amounts differ the user must choose a treatment: `PAYMENT_ONLY` (cash = payment; expense excess is a recording difference) or `PAYMENT_PLUS_EXCESS` (expense > payment only; the excess is also a cash outflow on the expense date). Payment > expense: only `PAYMENT_ONLY`; the whole payment stays in cash and debt service.
- Cash/conceptual of a reconciled operation use the original expense's participant, category and payment method; debt service keeps the payment's.
- While reconciled: financial edit/cancel/duplicate of the expense, financial edit/cancel of the payment, cancelling the debt and reclassifying to `ALREADY_WITHHELD` are blocked; notes/descriptions are editable. Unlink first to change them.
- Analytics add an informational `reconciliation` block (five non-negative, not necessarily additive fields); `netBalance` may rise because the duplicated expense stops counting and is not the bank balance.
- Duplicate warnings when registering a payment are informative and never block it.
