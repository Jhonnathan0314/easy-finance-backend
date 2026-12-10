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
