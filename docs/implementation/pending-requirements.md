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

## Registered by EF-12 (assets and total net worth)
- Backend delivered: module `assets` (V50-V51), views V52, `networth` package (`/analytics/net-worth`, `/analytics/net-worth/changes`), EF-09 readers on `v_financial_events_v3` with additive fields. Frontend EF-12 is implemented and its DTOs are reconciled with the backend envelopes (`{asset,replayed}`); production deploy remains pending review/authorization. COR-05 (opening balances) is a prerequisite for `totalNetWorth` to be non-null in production; `netWorthExcludingLiquidity` is the explicitly named alternative meanwhile.
- Read of assets = every active member (individual assets of another participant are visible, not writable); writes = administrator or the owner of an individual asset.
- History is frozen behind an active disposal: valuations / ownership versions dated on or before the latest ACTIVE disposal date cannot be created, cancelled or replaced (409 `ASSET_HAS_ACTIVE_DISPOSAL`); a disposal date must be strictly after the latest ACTIVE ownership version (422 `DISPOSAL_DATE_CONFLICT`). Cancel the disposal first.
- An asset can only be archived when it has no attributable value (not recognized or disposed). Archived assets keep their history in the net worth math.
- Position (`financial-position`): `components.otherAssets` / `totalNetWorth` are filled ONLY when at least one asset is recognized at the date (otherwise null as before, with `NON_FINANCIAL_ASSETS_NOT_INCLUDED_EF12`); `otherLiabilities` stays null (liabilities are not modeled, `/net-worth` reports 0 with `otherLiabilitiesBasis`).
- Sale proceeds are dated on the income date in the flows (not on the disposal date).
- Possible follow-up: per-owner participant filter of `net-worth/changes` (the `participantId` filter of EF-09 flows is not exposed there), valuation history per owner, and asset-level amortization / depreciation (out of scope by design: the value is declared).
- EF-12 verification (2026-12-12): focused backend suite 48/48 green, including V50–V52 isolated Postgres/Testcontainers, asset/net-worth flow, concurrency, security/idempotency and OpenAPI contract; frontend focused suite 127/127 green. Production data and COR-05/COR-06 were not touched.
- EF-12 publication (2026-12-12): backend commit `10f2ce1` in draft PR [#12](https://github.com/Jhonnathan0314/easy-finance-backend/pull/12), frontend commit `7cf6c14` in draft PR [#12](https://github.com/Jhonnathan0314/easy-finance-frontend/pull/12), cross-linked. CI green: backend `Maven verify with Testcontainers` (4m39s), frontend `Unit tests (Chrome Headless) and production build` (57s). No merge or deployment authorized.
