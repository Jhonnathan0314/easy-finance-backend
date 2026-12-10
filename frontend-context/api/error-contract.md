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

`BusinessRuleViolationException` always maps to `422 Unprocessable Entity`. The backend does not use `409 Conflict` for business rule violations.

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
