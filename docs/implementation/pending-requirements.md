# Pending independent requirements (registered at EF-02 closure)

Each item is its own requirement; none was started inside EF-02.

1. **Test and CI stabilization (TEC-01) — implemented and committed locally on `fix/tec-01-test-suite-stabilization`, pending push, review and a first remote CI run.** Backend and
   frontend suites are green locally with the CI commands; the frontend now has its own GitHub Actions workflow (not yet executed remotely).
   See `docs/testing/test-environment.md`.
2. **Full OpenAPI regeneration.** `frontend-context/api/openapi.json` is hand-maintained and stale (payment request still uses `amount`
   instead of `capitalAmount`/`interestAmount`, no `debt-analytics`, no PUT/DELETE payment). EF-02 only added its own fields and the PATCH.
3. **Functional audit for other modules.** EF-02 introduced `AuditEventPort`/`JdbcAuditEventAdapter` and a single event
   (`DEBT_PAYMENT_CASHFLOW_TREATMENT_CHANGED`); no general framework, no read API/UI.
4. **General idempotency of financial operations.**
5. **Mortgage reconciliation** (duplicate/legacy mortgage payments and expenses).
6. ~~**Derived financial state of installment purchases** (purchases left PENDING after the debt is paid).~~ Resolved by EF-04 (derived `financialState`, no persisted state, no migration); see `docs/domain/installment-financial-state.md`. `paymentState` of installment purchases stays PENDING by design.
7. **Historical libranza payments** are intentionally still `CASH_OUTFLOW`. Reclassifying them is a later user operation through the
   audited PATCH endpoint, after checking payslips; production ids must never be hardcoded in code or migrations.

## Independent pending items after EF-03 (not started)
- Budget execution of the March mortgage.
- Reconciliation of derived debts (with budget impacts).
- Historical participant/payment-method differences.
- Historical payroll-loan payments that may need reclassification (EF-02), not reclassified.
- No historical reconciliation is authorized (the old mortgage candidates stay unlinked).
- Technical debt: `easy-finance-frontend/docs/api/openapi.json` is an outdated copy (stale since EF-02), tracked independently.

## Technical debt registered by EF-09 (for EF-15, not fixed)
- **D8 - debt payments write no audit event** (pre-existing since the first debt phase; verified with `audit_events` after payments with and without payment method). Registering, editing and cancelling a debt payment (the money movement of a loan repayment) should emit functional audit events like capital movements, receivables and EF-08 operations; the EF-09 contract did not require it. Planned inside EF-15 (general audit and idempotency). Debt payments also still have no idempotency key.
- Debt/receivable permission rule: EF-09 only mirrors the EF-08 income rule (a MEMBER cannot move financial accounts it does not own). Expense-backed debt payments still follow the expense rules; unifying "who may touch whose financial account" across expenses/transfers/debts/receivables is a candidate for EF-15.

## Registered by EF-10 (funds)
- Privacy limit: for a viewer that is not ADMIN/owner the others' individual funds appear only as `individualReservedAggregate`; if a single foreign fund exists, its balance can be inferred from the aggregate (documented, accepted).
- A fund balance backstop trigger violation (unreachable through the API) would surface as a 500, not a mapped 422.
- Funds do not alter budgets (COR-04B), analytics or EF-09 flows; integrating reserves into budgets is not planned.
