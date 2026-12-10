# Pending independent requirements (registered at EF-02 closure)

Each item is its own requirement; none was started inside EF-02.

1. **Test and CI stabilization — next requirement, before any new financial feature.** The CI (`mvn -B clean verify -Pci`) was already red
   before EF-02. Known causes (identical on the base branch): schema ITs (`DebtsSchemaIT`, `BudgetsSchemaIT`, `ExpensesSchemaIT`,
   `ExpenseImportConfirmationTransactionIT`, `ExpenseImportsSchemaIT`) with fixtures that insert dates as text and omit
   `capital_amount`; `AnalyticsControllerSecurityTest` missing the `GetDebtAnalyticsPort` bean; `InstallmentExpenseBudgetHappyPathIT`
   (expected 300000, was 250000); `ApachePoiBudgetImportTemplateGeneratorTest` ("Participante" vs "Estado"); two `sub_budgets` fixture
   problems in `AnalyticsQueryAdapterIT` (`budgetSummary…` expects 5 sub-budgets but gets 4, and a `chk_sub_budgets_source_debt_identity`
   violation). Frontend: `AnalyticsStore` spy lacks `getDebtAnalytics`; `CreditCardClosingApiService`, `BudgetsPage` participant filter,
   `DashboardPage` custom period and `errorInterceptor` (flaky async) specs. Also: Testcontainers 1.21.3 vs Docker Engine 29 API version.
   Per-test comparison: see EF-02 comparison report.
2. **Full OpenAPI regeneration.** `frontend-context/api/openapi.json` is hand-maintained and stale (payment request still uses `amount`
   instead of `capitalAmount`/`interestAmount`, no `debt-analytics`, no PUT/DELETE payment). EF-02 only added its own fields and the PATCH.
3. **Functional audit for other modules.** EF-02 introduced `AuditEventPort`/`JdbcAuditEventAdapter` and a single event
   (`DEBT_PAYMENT_CASHFLOW_TREATMENT_CHANGED`); no general framework, no read API/UI.
4. **General idempotency of financial operations.**
5. **Mortgage reconciliation** (duplicate/legacy mortgage payments and expenses).
6. **Derived financial state of installment purchases** (purchases left PENDING after the debt is paid).
7. **Historical libranza payments** are intentionally still `CASH_OUTFLOW`. Reclassifying them is a later user operation through the
   audited PATCH endpoint, after checking payslips; production ids must never be hardcoded in code or migrations.
