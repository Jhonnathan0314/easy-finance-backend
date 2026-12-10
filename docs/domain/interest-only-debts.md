# EF-05 — INTEREST_ONLY debts and capital movements

Status: implemented on branch `feature/ef-05-interest-only-debts` (backend). Migrations V28 and V29 (additive). Not deployed.

## 1. What it is
A debt can be repaid in one of two modes (`debts.repayment_mode`):

| Mode | Behaviour |
|---|---|
| `STANDARD` (default) | The historical behaviour of EVERY debt that existed before EF-05 (mortgages, payroll loans, installment purchases, manual debts with or without installments). Nothing changes. |
| `INTEREST_ONLY` | Open loan: the borrower pays interest periodically and may amortize capital voluntarily. No term, no installments, no schedule. |

`INTEREST_ONLY` is independent of the creditor: it is an attribute of the debt.

## 2. Creating an INTEREST_ONLY debt
`POST /api/v1/accounts/{accountId}/debts` with the usual fields plus (all optional for the historical mode):
`repaymentMode`, `periodicInterestRate`, `interestPeriod`, `originatedOn`, `initialPrincipalDate`, `initialPrincipalDatePrecision`.

Rules (422 on violation):
- Source is always `MANUAL`.
- No `installmentCount` / `installmentAmount` (`DEBT_INTEREST_ONLY_INSTALLMENTS_NOT_ALLOWED`).
- `periodicInterestRate` is mandatory: a fraction per period, `0 < rate <= 1`, at most 6 decimals (1 % = `0.01`) (`DEBT_INTEREST_RATE_INVALID`). A rate sent for a `STANDARD` debt is rejected with the same code.
- `interestPeriod` defaults to `MONTHLY` (the only value).
- `dueDate` is optional and becomes `endDate`; `scheduledTotalAmount = totalAmount`.
- `totalAmount` is the **initial principal**. In the same transaction an `INITIAL_PRINCIPAL` capital movement is created (`cashEffect = NONE`, optional `initialPrincipalDate`, `initialPrincipalDatePrecision` defaulting to `UNKNOWN`).
- Creating the debt **does not create** an expense, an income or any cash movement.

### What `startDate` means
For `INTEREST_ONLY` debts `startDate` is the **operational date the history starts in the system**, not the disbursement date. The disbursement carries its own date and precision (`initialPrincipalDate`, `initialPrincipalDatePrecision` = `EXACT | APPROXIMATE | UNKNOWN`). `originatedOn` is an optional, informative original date of the loan.

## 3. Capital movements (`debt_capital_movements`)
Append-only record of the capital put into the debt: one `INITIAL_PRINCIPAL` (partial unique index: one ACTIVE per debt) and any number of `ADDITIONAL_DISBURSEMENT`.

Fields: `movementType`, `amount > 0` (COP), `movementDate` (nullable), `datePrecision` (`EXACT` requires a date), `cashEffect` (only `NONE` is valid in this phase), `status` (`ACTIVE | CANCELLED`), `notes`.

| Operation | Endpoint | Rules |
|---|---|---|
| List | `GET /debts/{debtId}/capital-movements` | Ordered by creation (initial first), includes cancelled. |
| Register | `POST /debts/{debtId}/capital-movements` body `{movementType: "ADDITIONAL_DISBURSEMENT", amount, movementDate?, datePrecision?, cashEffect?, notes?, idempotencyKey}` -> `{movement, debt}` | Only `INTEREST_ONLY` and ACTIVE debts (`DEBT_NOT_INTEREST_ONLY`, `CAPITAL_MOVEMENT_DEBT_PAID`, `CAPITAL_MOVEMENT_DEBT_CANCELLED`). `idempotencyKey` is REQUIRED (section 10). Under the debt pessimistic lock. `totalAmount += amount` and `remainingAmount += amount` (and `scheduledTotalAmount`) in the same transaction. Audit event `DEBT_CAPITAL_MOVEMENT_REGISTERED` in the same transaction. |
| Cancel | `POST /debts/{debtId}/capital-movements/{movementId}/cancel` (204) | Only `ADDITIONAL_DISBURSEMENT`. Allowed only if `remainingAmount >= amount` (equivalently `total - amount >= capital amortized`) (`CAPITAL_MOVEMENT_CANCEL_EXCEEDS_REMAINING_BALANCE`). `total -= amount`, `remaining -= amount`, movement `CANCELLED`. If the pending capital becomes 0 the debt becomes `PAID`. The initial principal is never cancellable (`CAPITAL_MOVEMENT_INITIAL_NOT_CANCELLABLE`). Audit `DEBT_CAPITAL_MOVEMENT_CANCELLED`. |

Authorization: the same as registering payments (active member of an active account for writes; active member for reads). There is no direct edit of `total_amount`.

### Phase 1 limitation: no cash effect
Only `cashEffect = NONE` is accepted. `CASH_INFLOW` is rejected with `422 CAPITAL_MOVEMENT_CASH_INFLOW_NOT_SUPPORTED`; no income is ever generated. The database is stricter on purpose: V29 has `CHECK (cash_effect = 'NONE')`, so even a direct insert of `CASH_INFLOW` is refused (no dormant half-validated path). EF-09 will widen that CHECK (adding the date/precision requirements) together with full cash-inflow support. Until then, a real cash inflow is an income registered by the user if they wish.

### Invariants (`capital.consistent`)
- `totalDisbursed = Σ ACTIVE movements = totalAmount`.
- `pendingCapital = totalAmount - Σ capital of ACTIVE payments = remainingAmount`.
`consistent` is true only when both hold. Payments keep every existing rule; reverting a capital payment stays limited by `totalAmount` (which already includes the disbursements).

## 4. Interest figures (informative; never generate movements)
Everything is `BigDecimal`, COP scale 2, `HALF_UP`; rates are fractions with 6 decimals.
- `expectedInterestPerPeriod = remainingAmount x periodicInterestRate` (50.000.000 -> 500.000; 45M -> 450.000; 40M -> 400.000; 30M -> 300.000; 0 -> 0). It always uses the **current** balance: no daily proration, no arrears, no capitalization.
- `nominalAnnualRate = periodicInterestRate x 12` (0.12 for 1 %).
- `effectiveAnnualRate = (1 + periodicInterestRate)^12 - 1` (0.126825 for 1 %).
- `interestPaidTotal`, `interestPaymentsCount`, `lastInterestPaymentDate`: from ACTIVE payments only (count = payments with interest > 0).
- The interest of a payment is **not** compared against the expected one.

`DebtResponse` (additive) exposes `repaymentMode`, `periodicInterestRate`, `interestPeriod`, `originatedOn`, and the blocks `interest` and `capital` (both `null` for `STANDARD`). In listings the blocks are computed with **one grouped query per page** (no N+1).

## 5. Projection
`GET /api/v1/accounts/{accountId}/debts/{debtId}/interest-projection?extraCapital=` (read-only, `INTEREST_ONLY` only):
`{currentBalance, periodicInterestRate, expectedInterest, extraCapital?, balanceAfter?, expectedInterestAfter?, monthlySaving?}`.
Example: 50.000.000, extra 10.000.000 -> balance 40.000.000, interest 400.000, monthly saving 100.000. `extraCapital <= 0` or greater than the balance -> `422 INTEREST_PROJECTION_EXTRA_CAPITAL_INVALID`. It does not project a settlement date or remaining installments, and it writes nothing.

## 6. Payments
No rule changes (`INSTALLMENT` with capital 0 = interest only; `CAPITAL_PAYMENT` = extra capital; combined payments; full settlement; interest after `PAID` rejected with `DEBT_ALREADY_PAID`; cancel/revert; EF-02 cash flow treatment; EF-03 reconciliation). New derived response field `paymentKind` on every payment: `INTEREST_ONLY` (capital 0), `CAPITAL_ONLY` (interest 0), `MIXED`.

Historical interest already registered as expenses is incorporated with the EF-03 flow (`createExpense=false` + `reconcileExpense`, `PAYMENT_ONLY`): 0 new expenses, cash identical, budget execution identical. If the expense belongs to another participant than the debt, the preview requires the `PARTICIPANT` acknowledgement; the expense participant can be corrected beforehand with the regular edit (see section 8).

## 7. Compatibility
- Existing debts get `repayment_mode = 'STANDARD'` and null rate/period/originatedOn (no change, no backfill of movements).
- Mortgages, payroll loans, installment purchases (EF-04), EF-02, EF-03, Excel payment import and debt analytics are untouched.
- Code from before V28/V29 keeps working on the new schema (the new column has a default; the new table is ignored).

## 8. Correcting the participant of an expense (rehearsal finding)
`PUT /expenses/{id}` (expense edit use case) accepts a new `participantId` and keeps amount, date, category and payment method as long as they are re-sent unchanged. Restrictions: the actor must be the owner of the expense or `ACCOUNT_ADMIN` (`EXPENSE_UPDATE_NOT_ALLOWED`); assigning it to **another** participant requires `ACCOUNT_ADMIN` (`ASSIGNED_PARTICIPANT_NOT_ALLOWED`); the expense must be ACTIVE, SIMPLE, not generated from a debt payment and (financial data) not reconciled. Effect: totals (cash, conceptual, monthly) do not change; only the budget execution by category+participant moves from the old participant to the new one in the expense month.

## 9. Tables and migrations
- `V28__debt_interest_only_mode.sql`: `repayment_mode`, `periodic_interest_rate NUMERIC(9,6)`, `interest_period`, `originated_on`, with the CHECK constraints (valid mode; rate NULL or `0 < rate <= 1`; period NULL or `MONTHLY`; `INTEREST_ONLY` requires MANUAL, no installments, rate and period).
- `V29__debt_capital_movements.sql`: `debt_capital_movements` (composite FK to `debts(account_id, id)` `ON DELETE RESTRICT`, CHECKs, partial unique index for the initial principal, index `(account_id, debt_id, status)`).
- V29 also carries `debt_capital_movements.idempotency_key VARCHAR(100) NULL` (CHECK 8-100 chars; the API requires it for every additional disbursement, the column is nullable only because the INITIAL_PRINCIPAL is generated internally in the debt-creation transaction and has no client retry to protect) and the partial unique index `uq_debt_capital_movements_idempotency_key (account_id, debt_id, idempotency_key) WHERE idempotency_key IS NOT NULL`.
- V28/V29 have not been published nor applied in production, so they were corrected in place (default renamed to `STANDARD`; idempotency added). V1-V27 are untouched (checksums verified on a restored production copy).
- Rollback: see section 13. The previous version starts on V29 but is NOT blindly safe once INTEREST_ONLY debts exist.

## 10. Idempotent registration of disbursements (mandatory key)
`POST /debts/{debtId}/capital-movements` REQUIRES `idempotencyKey` (string, 8-100 chars after trimming). The frontend sends one UUID per user intent and reuses it on retries.
- **Key missing, `null`, blank or out of range -> `HTTP 400`, `code = "VALIDATION_ERROR"`, `details[].field = "idempotencyKey"`** (the same shape as any other invalid field, e.g. `amount`). It is rejected by bean validation before the use case runs: no movement, no debt change and no audit event are written. The use case repeats the check as defence in depth (`CAPITAL_MOVEMENT_IDEMPOTENCY_KEY_REQUIRED`, only reachable by programmatic callers).
- Same key + same content (type, amount, date, precision, cash effect, notes) on the same debt -> **200** with the EXISTING movement and the CURRENT debt. Nothing is created and no second audit event is written. The replay is checked before the debt state, so it still answers after the debt changed (payment, even if it is now PAID or CANCELLED; the movement is returned with its current status). This covers the lost-response case: the first request committed, the client did not see the answer, the retry returns the same movement.
- Same key + different content -> **409** `CAPITAL_MOVEMENT_IDEMPOTENCY_CONFLICT`, nothing written.
- A first request that failed and rolled back (for example a failing audit insert) leaves nothing behind, so a retry with the same key creates the movement exactly once.
- Same key on another debt (or account) is independent. The response DTO of a movement exposes `idempotencyKey`.
- The **initial principal** generated with the debt keeps `idempotency_key = NULL` (the column stays nullable): it is created internally in the same transaction as the debt, there is no client request to retry for it (a retry of the debt creation is a different feature), and it is protected by the partial unique index "one ACTIVE initial per debt".
- Concurrency: the lookup runs under the debt row lock, so simultaneous requests with the same key are serialized: one creates (201), the others replay (200). The unique partial index is the last line of defence. Verified with 8 real threads on the same key (one movement, one audit event, correct total) and with 8 distinct keys (all apply) in `DebtCapitalMovementIdempotencyIT`, plus the 10-round race in `DebtInterestOnlyConsistencyIT`.
- Behaviour change: before this revision the key was optional and two keyless identical requests created two movements. EF-05 is not deployed, so no client depends on that.

## 11. Invariants (INTEREST_ONLY debts), lock order and atomicity
Invariants, asserted from SQL in tests (`DebtInterestOnlyConsistencyIT`, `DebtInterestOnlyConcurrencyIT`):
1. total disbursed = sum of ACTIVE movements = `total_amount`;
2. pending = total disbursed - amortized capital (sum of `capital_amount` of ACTIVE payments) = `remaining_amount`;
3. interest never amortizes capital (an interest-only payment leaves the balance and `capital.capitalAmortized` untouched);
4. CANCELLED movements never add.
Creating the debt does not duplicate the capital: `total_amount` = initial principal and there is exactly one ACTIVE `INITIAL_PRINCIPAL` (sum = total).
Before any write, `InterestOnlyConsistencyGuard` re-checks 1 and 2 under the lock (register/cancel movement, register/update/cancel payment, cancel debt); a violation is rejected without writing with `DEBT_CAPITAL_INCONSISTENT`. (The EF-03 reconciliation use case is untouched.)

**Atomicity:** movement + `total_amount`/`remaining_amount` + audit event are written in ONE transaction; a failing audit rolls back registration AND cancellation (tested for both).

**Lock order (all operations):** 1) the debt row with `findByAccountIdAndIdForUpdate` (`SELECT ... FOR UPDATE`), 2) then movements / payments / expenses. Applies to: register payment, update/cancel payment, reclassify cash flow treatment, register capital movement, cancel capital movement, cancel debt and EF-03 reconciliation. Expense rows are locked only after the debt row, so no cycle exists.

Concurrency results (real threads, PostgreSQL 17 Testcontainers, 25 rounds per pair, fresh debt per round; any deadlock would fail the test):
| Pair | Outcomes observed | Result |
|---|---|---|
| disbursement + disbursement | 25/25 both OK; total always 30M + both | no deadlock, invariants intact |
| disbursement 10M + capital payment 30M of 30M | 12x both OK (remaining 10M, total 40M); 13x disbursement rejected `CAPITAL_MOVEMENT_DEBT_PAID` (debt PAID) | no deadlock, invariants intact |
| cancel 20M disbursement + capital payment 40M on 50M | exactly one rejected every round: 13x payment `DEBT_PAYMENT_EXCEEDS_REMAINING_BALANCE` (cancel first), 12x cancel `CAPITAL_MOVEMENT_CANCEL_EXCEEDS_REMAINING_BALANCE` (payment first) | no deadlock, invariants intact |
| disbursement + debt cancellation (no payments) | 14x both OK (disbursement first); 11x disbursement rejected `CAPITAL_MOVEMENT_DEBT_CANCELLED`; final state always CANCELLED | no deadlock, invariants intact |
Plus the same-key idempotency race (10 rounds, one movement each).

## 12. Cancelling an INTEREST_ONLY debt
`PATCH /debts/{id}/cancel` on an INTEREST_ONLY debt with ACTIVE payments -> 422 `DEBT_INTEREST_ONLY_CANCEL_WITH_ACTIVE_PAYMENTS` (cancel the payments first). Reason: an open loan with a payment history (paid interest, possibly reconciled with expenses) must not be cancelled silently: it would hide that history, and the previous application version could not tell the difference (traceability and rollback compatibility). A debt without ACTIVE payments can be cancelled (its initial movement stays ACTIVE, so invariant 1 still holds). `STANDARD` debts keep their historical behaviour. The reconciliation block (`DEBT_RECONCILED_CANCEL_NOT_ALLOWED`) still applies.

## 13. Compatibility and rollback with the previous backend (empirical)
Script `EF-05/compat_rollback.py`, result `EF-05/compat_rollback_resultado.txt`: a restored copy of the production backup (15 historical debts), V28/V29 applied by the new backend, then the PREVIOUS image (`easy-finance-backend-app:latest`, main 8d36164) run as a separate container on the V29 schema. Synthetic user, copy only.
- Migration V27->V29: the 15 historical debts are identical in all original columns, all `STANDARD` with null rate/period/originatedOn; no movements (no backfill); checksums of V1-V27 unchanged.
- **Case A (V29, no INTEREST_ONLY debts, no movements):** the previous backend starts and works: list/read debts, create manual debt, register installment and capital payments, cancel a payment, cancel debts (with payments -> its historical 422 rule; without -> 204), create an installment purchase and EF-03 reconciliation. Every new row is `STANDARD`; the movements table stays empty. **Safe.**
- **Case B (INTEREST_ONLY debt with 30M + 20M and payments):** the previous backend can read, register interest payments and capital payments, cancel payments and reconcile (EF-03). Measured in SQL: `total_amount` is untouched, `remaining_amount` keeps = total - amortized, total = sum of ACTIVE movements, movements are not deleted or modified, no 5xx. **But:** (1) it does not expose `repaymentMode`/`interest`/`capital` (the new frontend loses context); (2) it cannot register or cancel disbursements (`POST capital-movements` answers 500, nothing written); (3) it **allows cancelling an INTEREST_ONLY debt with ACTIVE payments** (rule 12 omitted: the debt was left CANCELLED with its payment history and an ACTIVE movement); (4) it knows nothing about the idempotency key.
- After going back to the new backend, the debts read consistent and disbursements work again.
- **Recommendation:** rollback of the code is safe in Case A. In Case B prefer **correcting forward** (fix and redeploy the new backend); if the previous backend must run, block writes on INTEREST_ONLY debts (or keep it read-only) and re-verify `capital.consistent` and cancelled-with-payments debts after returning. Never edit `flyway_schema_history` and never drop V28/V29 columns by hand.

## 14. Performance (no N+1)
Measured with a `java.lang.reflect.Proxy` DataSource counter in `DebtInterestOnlyConsistencyIT` (no extra dependency), counting executed statements of the debt list (page size 50, mixed STANDARD + INTEREST_ONLY debts with payments and movements):
| Debts in the list | 2 | 10 | 30 |
|---|---|---|---|
| SQL statements | 5 | 5 | 5 |
The 5 = 1 test-only current-user lookup + account + membership + one debts page + ONE grouped query for the interest/capital facts. Detail (`GET /debts/{id}`): 5 for INTEREST_ONLY and 4 for STANDARD (same breakdown). The count does not grow with the number of debts.

## 15. Interest semantics (tested)
`expectedInterestPerPeriod` always uses the CURRENT pending balance and is recalculated after a disbursement, a capital payment and the reversal of a capital payment (50M -> 500.000; after 10M capital 400.000; after cancelling that payment 500.000 again). Reading (get, list, projection) never generates accruals, expenses, incomes, payments or movements: row counts and the cash/analytics signature are identical before and after. It neither validates nor invalidates historical payments: a 300.000 interest payment with a 50M balance is accepted with no warning and counts in `interestPaidTotal`.

## 16. Debt balances in analytics are CURRENT, not historical
Diagnosis (read from `JpaAnalyticsQueryAdapter`, pinned by `DebtBalancePointInTimeIT`). Every balance or state figure below reads the CURRENT row of `debts` at the moment of the request (the response `generatedAt`, or the request time for `debt-summary`, which has no `generatedAt`). None of them is the balance at the close of the queried period, and the application does not reconstruct it:

| Endpoint | Field | Source | Meaning |
|---|---|---|---|
| `GET /analytics/monthly-summary` | `totalDebtRemaining` | `SUM(debts.remaining_amount)` of debts `ACTIVE` now | CURRENT, independent of the queried month |
| | `activeDebtsCount`, `paidDebtsCount` | `COUNT(*)` of debts with `state` ACTIVE / PAID now | CURRENT state |
| | `totalDebtPaidInMonth` | ACTIVE payments with `payment_date` in the month (not cancelled debts) | period-based (historical) |
| `GET /analytics/debt-summary` | `activeDebtsCount`, `paidDebtsCount`, `cancelledDebtsCount`, `totalRemainingBalance`, `totalDebtAmount` | current `debts` rows | CURRENT |
| | `totalPaidAmount` | all ACTIVE payments, all dates | cumulative |
| `GET /analytics/debt-analytics` | `summary.remainingAmount`, `debts[].remainingAmount`, `debts[].state`, `summary.active/paid/cancelledDebtsCount`, `originalAmount` (current `total_amount`, includes later disbursements) | `debts` rows selected by state/participant and (for CANCELLED) by payments in range | CURRENT; the `from`/`to` range only filters which payments are summed and which cancelled debts are included |
| | `capitalPaid`, `interestPaid`, `totalPaid`, `periods[]` | ACTIVE payments with `payment_date` in `from..to` | period-based (historical) |

No endpoint returns a historical (close-of-period) balance. Querying a past month after the balance changed returns today's balance. Other readers of `debts.remaining_amount` (the debt list/detail, the `debts` export and the EF-04 installment financial state) are current by nature. OpenAPI descriptions of `totalDebtRemaining`, `activeDebtsCount`, `paidDebtsCount`, `remainingAmount` state this. No analytics rule was changed.

## 17. Audit counts of the rehearsal (EF-05 + COR-02)
Creating an INTEREST_ONLY debt writes one `DEBT_CAPITAL_MOVEMENT_REGISTERED` event for the INITIAL_PRINCIPAL (tested: `DebtInterestOnlyIT`, count = 1 after creating the debt), and each additional disbursement writes another. In the rehearsal on the production copy:

| Event | Count | Origin |
|---|---|---|
| `DEBT_PAYMENT_EXPENSE_RECONCILED` | 10 | already existing (mortgage, COR-01) |
| `DEBT_PAYMENT_EXPENSE_RECONCILED` | 15 | new, interest reconciliation of the INTEREST_ONLY debt |
| **Total reconciliation events** | **25** | |
| `DEBT_CAPITAL_MOVEMENT_REGISTERED` | 2 | the initial principal + the additional disbursement |
| **Total audit events after COR-02** | **27** | 25 + 2, assuming no other audited operation ran |

Do not confuse the audit total (27) with the reconciliation total (25): they differ by the 2 capital-movement events.
