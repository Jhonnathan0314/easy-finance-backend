# Error Contract

All errors use `ApiErrorResponse`.

```ts
interface ApiErrorResponse {
  timestamp: string;
  status: number;
  error: string;
  code: string;
  message: string;
  path: string;
  correlationId: string | null;
  details: FieldErrorResponse[] | null;
}

interface FieldErrorResponse {
  field: string;
  message: string;
}
```

`error` is `HttpStatus.name()` (`GlobalExceptionHandler`/`RestSecurityExceptionHandler`), so it is always SCREAMING_SNAKE_CASE (`BAD_REQUEST`, `UNAUTHORIZED`, `FORBIDDEN`, `NOT_FOUND`, `UNPROCESSABLE_ENTITY`, `PAYLOAD_TOO_LARGE`), never the HTTP reason phrase (`"Bad Request"`).

## Validation Error

```json
{
  "timestamp": "2026-05-12T17:00:00Z",
  "status": 400,
  "error": "BAD_REQUEST",
  "code": "VALIDATION_ERROR",
  "message": "Request validation failed.",
  "path": "/api/v1/accounts",
  "correlationId": "c-123",
  "details": [
    { "field": "name", "message": "Account name is required." }
  ]
}
```

## Unauthorized

```json
{
  "timestamp": "2026-05-12T17:00:00Z",
  "status": 401,
  "error": "UNAUTHORIZED",
  "code": "INVALID_TOKEN",
  "message": "Invalid authentication token.",
  "path": "/api/v1/accounts",
  "correlationId": "c-123",
  "details": []
}
```

## Forbidden

```json
{
  "timestamp": "2026-05-12T17:00:00Z",
  "status": 403,
  "error": "FORBIDDEN",
  "code": "ACCOUNT_ADMIN_REQUIRED",
  "message": "Account admin role is required.",
  "path": "/api/v1/accounts/1/categories",
  "correlationId": "c-123",
  "details": []
}
```

## Not Found

```json
{
  "timestamp": "2026-05-12T17:00:00Z",
  "status": 404,
  "error": "NOT_FOUND",
  "code": "ACCOUNT_NOT_FOUND",
  "message": "Account was not found.",
  "path": "/api/v1/accounts/99",
  "correlationId": "c-123",
  "details": []
}
```

## Business Rule

```json
{
  "timestamp": "2026-05-12T17:00:00Z",
  "status": 422,
  "error": "UNPROCESSABLE_ENTITY",
  "code": "DEBT_PAYMENT_EXCEEDS_REMAINING_BALANCE",
  "message": "Debt payment exceeds remaining balance.",
  "path": "/api/v1/accounts/1/debts/1/payments",
  "correlationId": "c-123",
  "details": []
}
```

### Debt payment cash-flow treatment (EF-02)

`POST /api/v1/accounts/{accountId}/debts/{debtId}/payments` returns 422 with
`code: "DEBT_PAYMENT_ALREADY_WITHHELD_EXPENSE_NOT_ALLOWED"` when `cashflowTreatment` is `ALREADY_WITHHELD` and
`createExpense` is `true`. Nothing is persisted (no payment, no expense, debt unchanged). The frontend prevents this
combination by disabling "Crear gasto asociado" when "Este pago ya fue descontado de mis ingresos" is checked.

`PATCH …/payments/{paymentId}/cashflow-treatment` (reclassification) returns 422 with:

| code | when |
|---|---|
| `DEBT_PAYMENT_ALREADY_WITHHELD_EXPENSE_NOT_ALLOWED` | target `ALREADY_WITHHELD` and the payment has an **active** associated expense |
| `DEBT_PAYMENT_CASHFLOW_REASON_INVALID` | `reason` (after trimming) is missing, shorter than 5 or longer than 500 characters |
| `DEBT_PAYMENT_NOT_ACTIVE` | the payment is cancelled |
| `DEBT_CANCELLED` | the debt is cancelled (a `PAID` debt is allowed) |

404: `ACCOUNT_NOT_FOUND` (also for non-members), `DEBT_NOT_FOUND`, `DEBT_PAYMENT_NOT_FOUND` (payment not in that account/debt). 400: missing or unknown `cashflowTreatment`.

`BusinessRuleViolationException` always maps to `422 Unprocessable Entity`. `409 Conflict` is used only for `ConflictException` (reconciliation staleness codes and `CAPITAL_MOVEMENT_IDEMPOTENCY_CONFLICT`).

## Malformed JSON

```json
{
  "timestamp": "2026-05-12T17:00:00Z",
  "status": 400,
  "error": "BAD_REQUEST",
  "code": "MALFORMED_JSON",
  "message": "Malformed JSON request.",
  "path": "/api/v1/accounts",
  "correlationId": "c-123",
  "details": []
}
```

## Import File Too Large

```json
{
  "timestamp": "2026-05-12T17:00:00Z",
  "status": 413,
  "error": "PAYLOAD_TOO_LARGE",
  "code": "IMPORT_FILE_TOO_LARGE",
  "message": "Import file exceeds the configured maximum size.",
  "path": "/api/v1/accounts/1/imports/expenses/preview",
  "correlationId": "c-123",
  "details": []
}
```


### Debt payment ↔ expense reconciliation (EF-03)

Endpoints under `…/debts/{debtId}/payments` (`reconciliation-candidates`, `reconciliation-preview`, `duplicate-check`, `reconciled-expense`, `reconciled-expense/unlink`).

| status | code | when |
|---|---|---|
| 409 | `RECONCILIATION_PREVIEW_STALE` | the reviewed records changed (amount, date, treatment…); request a new preview and review again |
| 409 | `RECONCILIATION_LINK_STALE` | unlink of a link that is no longer the reviewed one |
| 409 | `DEBT_PAYMENT_ALREADY_RECONCILED` / `EXPENSE_ALREADY_RECONCILED` | the payment / expense is already linked to another expense / payment |
| 409 | `DEBT_PAYMENT_RECONCILIATION_TREATMENT_CONFLICT` | same pair, different treatment: unlink first |
| 422 | `RECONCILIATION_TREATMENT_REQUIRED` / `_INVALID`, `RECONCILIATION_DIFFERENCES_NOT_ACKNOWLEDGED`, `DEBT_PAYMENT_RECONCILIATION_REASON_INVALID` | invalid decision |
| 422 | `EXPENSE_RECONCILIATION_*`, `DEBT_PAYMENT_RECONCILIATION_PAYMENT_*`, `DEBT_RECONCILIATION_*` | ineligible expense / payment / debt (also listed as `blockingReasons` in previews and candidates) |
| 422 | `EXPENSE_RECONCILED_*_NOT_ALLOWED`, `DEBT_PAYMENT_RECONCILED_*_NOT_ALLOWED`, `DEBT_RECONCILED_CANCEL_NOT_ALLOWED` | financial edit / cancel / duplicate blocked while reconciled |
| 403 | `DEBT_PAYMENT_RECONCILIATION_NOT_ALLOWED` | not allowed to reconcile that expense |
| 404 | `DEBT_PAYMENT_RECONCILIATION_NOT_FOUND` | the payment has no reconciled expense |

Full list and semantics: `docs/domain/debt-payment-expense-reconciliation.md` (backend).

## EF-05 error codes (INTEREST_ONLY debts, capital movements, projection)

The backend messages stay in English; the frontend translates **by `code`**. `BusinessRuleViolationException` maps to **422**;
`ConflictException` to **409**; `NotFoundException` to **404**. Every EF-05 write rejects **without persisting anything**.

| HTTP | Code | When (endpoint) | Meaning for the user |
|---|---|---|---|
| 422 | `DEBT_REPAYMENT_MODE_INVALID` | `POST /debts`: `repaymentMode` is not `STANDARD` / `INTEREST_ONLY` (`SCHEDULED_INSTALLMENTS` no longer exists) | Unknown repayment mode |
| 422 | `DEBT_INTEREST_PERIOD_INVALID` | `POST /debts`: `interestPeriod` is not `MONTHLY` | Unknown interest period |
| 422 | `DEBT_INTEREST_RATE_INVALID` | `POST /debts`: INTEREST_ONLY without rate, rate <= 0, > 1 or with more than 6 decimals; any rate or interest period sent for a `STANDARD` debt | Invalid interest rate |
| 422 | `DEBT_INTEREST_ONLY_INSTALLMENTS_NOT_ALLOWED` | `POST /debts`: INTEREST_ONLY with `installmentCount` / `installmentAmount` | An interest-only loan has no installments |
| 422 | `DEBT_NOT_INTEREST_ONLY` | capital movements (register / cancel) or `interest-projection` on a `STANDARD` debt | The operation only applies to interest-only debts |
| 422 | `INTEREST_PROJECTION_EXTRA_CAPITAL_INVALID` | `GET /interest-projection?extraCapital=`: value <= 0 or greater than the current balance | Simulated extra payment must be > 0 and <= balance |
| 422 | `CAPITAL_MOVEMENT_AMOUNT_INVALID` | register: amount <= 0 or not COP | Amount must be greater than zero |
| 422 | `CAPITAL_MOVEMENT_DATE_INVALID` | register: `datePrecision = EXACT` without `movementDate` (or a cash inflow without exact date) | An exact date is required |
| 422 | `CAPITAL_MOVEMENT_DATE_PRECISION_INVALID` | register / create debt: unknown `datePrecision` / `initialPrincipalDatePrecision` | Unknown date precision |
| 422 | `CAPITAL_MOVEMENT_TYPE_INVALID` | register: `movementType` unknown or not `ADDITIONAL_DISBURSEMENT` (the initial principal is created with the debt) | Only additional disbursements can be registered |
| 422 | `CAPITAL_MOVEMENT_CASH_EFFECT_INVALID` | register: unknown `cashEffect` | Unknown cash effect |
| 422 | `CAPITAL_MOVEMENT_CASH_INFLOW_NOT_SUPPORTED` | register: `cashEffect = CASH_INFLOW` (no income is generated in this phase) | Disbursements with a real cash inflow are not supported yet |
| 422 | `CAPITAL_MOVEMENT_DEBT_PAID` | register on a `PAID` debt (replaces `DEBT_ALREADY_PAID` for this endpoint) | The debt is settled; capital cannot be added |
| 422 | `CAPITAL_MOVEMENT_DEBT_CANCELLED` | register on a `CANCELLED` debt (replaces `DEBT_CANCELLED` for this endpoint) | The debt is cancelled; capital cannot be added |
| 422 | `CAPITAL_MOVEMENT_INITIAL_NOT_CANCELLABLE` | cancel the `INITIAL_PRINCIPAL` | The initial principal cannot be cancelled |
| 422 | `CAPITAL_MOVEMENT_ALREADY_CANCELLED` | cancel a movement that is already `CANCELLED` | Already cancelled |
| 422 | `CAPITAL_MOVEMENT_CANCEL_EXCEEDS_REMAINING_BALANCE` | cancel a disbursement whose amount is greater than the pending capital (capital already amortized would exceed the new total) | Not cancellable: part of that capital was already paid back |
| 409 | `CAPITAL_MOVEMENT_IDEMPOTENCY_CONFLICT` | register: the `idempotencyKey` was already used on that debt with different content (type, amount, date, precision, cash effect or notes) | The retry does not match the original request: generate a new key for a new action |
| 422 | `DEBT_CAPITAL_INCONSISTENT` | any write on an INTEREST_ONLY debt (register / cancel movement, register / update / cancel payment, cancel debt) when `sum(ACTIVE movements) != totalAmount` or `remainingAmount != totalAmount - amortized capital` | Data integrity problem: nothing was changed; contact support. `capital.consistent = false` shows it on reads |
| 422 | `DEBT_INTEREST_ONLY_CANCEL_WITH_ACTIVE_PAYMENTS` | `PATCH /debts/{id}/cancel` on an INTEREST_ONLY debt that has ACTIVE payments | Cancel (revert) its payments first. Reason: cancelling would hide the interest history and break traceability / backward compatibility. `STANDARD` debts keep their historical behaviour |
| 404 | `DEBT_CAPITAL_MOVEMENT_NOT_FOUND` | cancel: movement does not exist for that debt/account | Movement not found |

Other codes that can appear on the same endpoints (pre-existing): `DEBT_NOT_FOUND` (404), `ACCOUNT_NOT_FOUND` (404, also for non-members),
`ACCOUNT_NOT_ACTIVE` (403), `DEBT_ALREADY_CANCELLED` / `DEBT_NOT_ACTIVE` (422, cancelling a movement on a cancelled / non-active debt),
`DEBT_ALREADY_PAID`, `DEBT_CANCELLED`, `DEBT_PAYMENT_EXCEEDS_REMAINING_BALANCE` (payments), `VALIDATION_ERROR` (400: `amount <= 0`,
`idempotencyKey` **missing, null, blank**, shorter than 8 or longer than 100 chars (after trimming), notes too long). A missing key answers exactly `HTTP 400` with `code = "VALIDATION_ERROR"`, `message = "Request validation failed."` and `details = [{ "field": "idempotencyKey", "message": "must not be blank" }]` (extra entries for the same field may appear, e.g. the size/pattern messages for a blank value); nothing is written (no movement, no audit event).

`POST …/capital-movements` success statuses: **201** created, **200** idempotent replay (same key and content: existing movement and
current debt, nothing created, no second audit event).
