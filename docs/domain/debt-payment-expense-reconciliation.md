# EF-03 — Reconciliation of an existing expense with a debt payment

Status: implemented on branch `feature/ef-03-debt-payment-expense-reconciliation` (migration `V27`). Not deployed.

## 1. Domain rule
An existing expense **E** (the *conceptual representative*) and an existing debt payment **P** can be declared the **same economic operation**.
The reconciliation is an explicit, audited and reversible link. It never deletes, cancels or edits any record, never changes dates, amounts,
participants, payment methods or categories, and never changes the debt balance, capital or interest.

### Eligibility (decided only by the server)
- Expense: `ACTIVE`, `SIMPLE`, `PAID`, source `MANUAL` or `IMPORT` (never an expense generated from a debt payment), same currency as the payment.
- Payment: `ACTIVE` and `cashflow_treatment = CASH_OUTFLOW`.
- Debt: manual, not cancelled, no origin expense, no derived budget impacts.
- 1:1: a payment has at most one reconciled expense and an expense at most one payment.
- The same eligibility service answers for a persisted payment and for a payment that is not registered yet (see §3).

### Treatment of the difference (explicit, never inferred, no automatic tolerance)
| Case | Treatment | Cash of the pair | Difference reported as |
|---|---|---|---|
| E = P | none (server fixes `PAYMENT_ONLY`) | P | — |
| E > P | `PAYMENT_ONLY` | P | `recordDifferenceAmount = E−P` (recording difference, not a cash outflow) |
| E > P | `PAYMENT_PLUS_EXCESS` | P + (E−P) = E | `excessPaidAmount = E−P` (real outflow on the expense date) |
| P > E | only `PAYMENT_ONLY` | all of P | `paymentAboveExpenseAmount = P−E` (stays in cash and debt service; no artificial expense) |

### Dates and attribution
- P counts in cash on `payment_date`; the excess (if any) on `expense_date`.
- Cash and conceptual figures of a reconciled operation use the attributes (participant, category, payment method) of the **original expense**; debt service keeps the payment/debt attributes. There is no `COALESCE`: a null/GLOBAL participant of the expense is not replaced by the payment's participant.
- The expense generated from the payment (if any) is excluded from the conceptual total only while a valid, current reconciliation exists.
- Budget execution is unchanged (manual execution already counts `MANUAL`/`IMPORT` expenses and excludes `DEBT_PAYMENT` ones).

## 2. Informational analytics fields (`reconciliation` block)
Present in `monthly-summary` and `cashflow-summary` (`ReconciliationSummaryDto`). All values are **≥ 0**, each with one meaning, and they are
**not necessarily additive**. There is no signed `reconciliationDifferenceAmount`.

| Field | Exact formula (per reconciled pair) | Attributed to | Filter attributes |
|---|---|---|---|
| `reconciledExpensesAmount` | `E` | `expense_date` | expense |
| `cashDuplicateRemovedAmount` | `E − excess` (`PAYMENT_ONLY`: `E`; `PAYMENT_PLUS_EXCESS`: `E−(E−P) = P`; `P>E`: `E`) | `expense_date` | expense |
| `excessPaidAmount` | `E−P` if `E>P` and `PAYMENT_PLUS_EXCESS`, else 0 | `expense_date` | expense |
| `recordDifferenceAmount` | `E−P` if `E>P` and `PAYMENT_ONLY`, else 0 | `expense_date` | expense |
| `paymentAboveExpenseAmount` | `P−E` if `P>E`, else 0 | `payment_date` | payment |

- **No reconciliations in the period** → every field is `0.00`; the previous contracts keep their values (backward compatible).
- **Range contains only the expense date**: the expense-based fields (first four) are reported; the payment's cash outflow is not in the range. **Range contains only the payment date**: the expense-based fields are 0 (only `paymentAboveExpenseAmount` can be non-zero). A range with both dates reports everything once; periods add up to the range with no double counting.
- `recordDifferenceAmount` is **already included** in `cashDuplicateRemovedAmount` under `PAYMENT_ONLY` (E = P + difference); it must not be added again as an independent correction. The five figures are not components of one total.
- Example E = 1,699,633 / P = 1,699,442: `PAYMENT_ONLY` → removed 1,699,633, record difference 191, excess 0. `PAYMENT_PLUS_EXCESS` → removed 1,699,442, record difference 0, excess 191.
- Example P = 1,699,800 on Jun 28, E = 1,700,000 on Jul 2: `PAYMENT_PLUS_EXCESS` → June cash 1,699,800, July cash 200, range 1,700,000; `PAYMENT_ONLY` → June 1,699,800, July 0, range 1,699,800 (both verified by `DebtPaymentReconciliationIT.isolatedJuneJulyCase…`).
- `netBalance` may increase because the duplicated conceptual expense is no longer counted; it is not the bank balance (`netCashBalance` is also approximate).

## 3. REST contracts
Base: `/api/v1/accounts/{accountId}/debts/{debtId}/payments`. Requests/responses are REST DTOs (`ReconciliationPreviewResponseDto`, `ReconciliationCandidatesResponseDto`, `DebtPaymentReconciliationResponseDto`, `ReconciliationDuplicateCheckResponseDto`, `ReconciliationExpenseDto`, …) mapped by `DebtPaymentReconciliationRestMapper`. Amounts are JSON numbers, dates ISO-8601, enums strings, `…At` ISO instants.

| Method | Path | Purpose |
|---|---|---|
| GET | `/{paymentId}/reconciliation-candidates?from&to` | Candidates for an existing payment |
| GET | `/reconciliation-candidates?paymentDate&capitalAmount&interestAmount&paymentType&participantId&from&to` | Candidates for a payment not yet registered (same server service) |
| POST | `/{paymentId}/reconciliation-preview` | Server preview for an existing payment |
| POST | `/reconciliation-preview` | Server preview for a proposed payment (`proposedPayment`) |
| GET | `/duplicate-check?paymentDate&amount` | Informational possible duplicates |
| PUT | `/{paymentId}/reconciled-expense` | Link (idempotent for the same expense and treatment) |
| GET | `/{paymentId}/reconciled-expense` | Current reconciliation |
| POST | `/{paymentId}/reconciled-expense/unlink` | Unlink (204); body `{reason, expenseId, reconciledAt}` |

`POST …/payments` also accepts `reconcileExpense` (link an existing expense instead of generating one).

### Candidates
The server returns eligibility, blocking reasons, `amountDifference`, `daysDifference`, `monthDifferent`, `sameParticipant`, `samePaymentMethod`. The default window is payment date ±10 days; `from`/`to` widen it (max 400 days). The window is only the initial search, not an eligibility rule. A candidate is never a confirmed duplicate and nothing is linked automatically. `samePaymentMethod` is only meaningful when the payment has a generated expense to compare with.
`GET /expenses?debtPaymentOrigin=false` is supported by the backend (excludes expenses generated from debt payments) but the frontend no longer needs it for candidates.

### Preview fingerprint (no persistent tokens)
`previewFingerprint` = SHA-256 over a canonical v1 string (debt state/source/origin, treatment, payment values, generated expense, expense fields incl. its reconciliation). On confirmation the server recomputes under locks; any difference (e.g. 191 → 200 pesos, a date change, another treatment) → **409 `RECONCILIATION_PREVIEW_STALE`**. `acknowledgedDifferences` must equal `requiredAcknowledgements` computed by the server.

### Unlink validity control
`expenseId` + `reconciledAt` identify the link the user reviewed. The server compares them with the current link under the debt and expense locks; if they differ (the link was removed and a different one created in the meantime) → **409 `RECONCILIATION_LINK_STALE`** and nothing is removed. No general idempotency infrastructure was added.

## 4. Error contract
- **409:** `RECONCILIATION_PREVIEW_STALE`, `RECONCILIATION_LINK_STALE`, `DEBT_PAYMENT_ALREADY_RECONCILED`, `EXPENSE_ALREADY_RECONCILED`, `DEBT_PAYMENT_RECONCILIATION_TREATMENT_CONFLICT`. Only the known unique-index violation is mapped to 409; other `DataIntegrityViolationException`s propagate.
- **422:** `RECONCILIATION_DIFFERENCES_NOT_ACKNOWLEDGED`, `RECONCILIATION_TREATMENT_REQUIRED/_INVALID`, `DEBT_RECONCILIATION_{DEBT_NOT_MANUAL,DEBT_CANCELLED,BUDGET_IMPACT_NOT_SUPPORTED}`, `DEBT_PAYMENT_RECONCILIATION_PAYMENT_{NOT_ACTIVE,NOT_CASH_OUTFLOW}`, `EXPENSE_RECONCILIATION_{EXPENSE_NOT_ACTIVE,EXPENSE_NOT_SIMPLE,EXPENSE_NOT_PAID,EXPENSE_ORIGIN_NOT_ALLOWED,CURRENCY_MISMATCH}`, `DEBT_PAYMENT_RECONCILIATION_REASON_INVALID`, `RECONCILIATION_CANDIDATE_RANGE_INVALID`, `DEBT_PAYMENT_RECONCILIATION_CREATE_EXPENSE_NOT_ALLOWED`, `RECONCILIATION_PROPOSED_PAYMENT_REQUIRED`, `RECONCILIATION_EXPENSE_REQUIRED`, `RECONCILIATION_DUPLICATE_CHECK_INVALID`, and the mutation blocks of §5.
- **403** `DEBT_PAYMENT_RECONCILIATION_NOT_ALLOWED`; **404** `DEBT_PAYMENT_RECONCILIATION_NOT_FOUND`, `EXPENSE_NOT_FOUND`, `DEBT_PAYMENT_NOT_FOUND`.

## 5. Mutation protection and concurrency
While reconciled: financial edit, cancel and duplicate of the expense (`EXPENSE_RECONCILED_{FINANCIAL_EDIT,CANCEL,DUPLICATE}_NOT_ALLOWED`); financial edit and cancel of the payment, and EF-02 reclassification to `ALREADY_WITHHELD` (`DEBT_PAYMENT_RECONCILED_{FINANCIAL_EDIT,CANCEL,CASHFLOW_TREATMENT}_NOT_ALLOWED`); cancelling the debt (`DEBT_RECONCILED_CANCEL_NOT_ALLOWED`). Descriptions and notes stay editable and keep the link. Credit-card closing never touches reconciled expenses (it locks candidate rows and re-evaluates). No automatic unlinks. Lock order: debt → expense; the reconciliation is checked after the locks are held. No triggers: constraints, composite FK, partial unique index and transactional validation.

## 6. Audit
`DEBT_PAYMENT_EXPENSE_RECONCILED` and `DEBT_PAYMENT_EXPENSE_RECONCILIATION_REVERTED` through `AuditEventPort`, same transaction (audit failure rolls everything back). Metadata: reason, ids, treatment, amounts, differences, acknowledgements, fingerprint, origin (`EXISTING_PAYMENT`/`REGISTER_PAYMENT`), previous/new state; actor and correlation id.
