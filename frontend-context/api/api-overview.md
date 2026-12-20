# API Overview

Base URL local: `http://localhost:8080`

All protected requests use:

```http
Authorization: Bearer <accessToken>
```

## Auth

| Method | Path | Auth | Purpose |
|---|---|---:|---|
| POST | `/api/v1/auth/register` | No | Register user and participant, returns JWT and sets an httpOnly refresh cookie. |
| POST | `/api/v1/auth/login` | No | Login and return JWT, sets an httpOnly refresh cookie. |
| GET | `/api/v1/auth/me` | Yes | Get current authenticated user. |
| PUT | `/api/v1/auth/me` | Yes | Update own `fullName`. Also updates `Participant.displayName` to the same value. |
| POST | `/api/v1/auth/refresh` | No (cookie) | Rotates the refresh cookie and returns a new access token. Call with `withCredentials: true`. |
| POST | `/api/v1/auth/logout` | No (cookie) | Revokes the refresh token and clears the cookie. Call with `withCredentials: true`. |

## Accounts

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/v1/accounts` | Create account; creator becomes `ACCOUNT_ADMIN`. |
| GET | `/api/v1/accounts` | List accounts where current participant is active member. |
| GET | `/api/v1/accounts/{accountId}` | Get account detail. |
| PUT | `/api/v1/accounts/{accountId}` | Update account; admin only. |
| PATCH | `/api/v1/accounts/{accountId}/archive` | Archive account; admin only. |

## Members

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/v1/accounts/{accountId}/members` | List members. |
| POST | `/api/v1/accounts/{accountId}/members` | Add/reactivate member by email; admin only. |
| PATCH | `/api/v1/accounts/{accountId}/members/{participantId}/role` | Change member role; admin only. |
| DELETE | `/api/v1/accounts/{accountId}/members/{participantId}` | Soft-remove member; admin only. |

## Categories

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/v1/accounts/{accountId}/categories` | Create category; admin only. |
| GET | `/api/v1/accounts/{accountId}/categories` | List categories. Query: `search`, `type`, `status`, `page`, `size`, `sort`. |
| GET | `/api/v1/accounts/{accountId}/categories/{categoryId}` | Get category. |
| PUT | `/api/v1/accounts/{accountId}/categories/{categoryId}` | Update category; admin only. Type changes are rejected by business rule. |
| DELETE | `/api/v1/accounts/{accountId}/categories/{categoryId}` | Deactivate category; admin only. |

## Payment Methods

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/v1/accounts/{accountId}/payment-methods` | Create payment method; admin only. |
| GET | `/api/v1/accounts/{accountId}/payment-methods` | List payment methods. Query: `search`, `type`, `status`, `page`, `size`, `sort`. |
| GET | `/api/v1/accounts/{accountId}/payment-methods/{paymentMethodId}` | Get payment method. |
| PUT | `/api/v1/accounts/{accountId}/payment-methods/{paymentMethodId}` | Update payment method; admin only. Type changes are rejected. |
| DELETE | `/api/v1/accounts/{accountId}/payment-methods/{paymentMethodId}` | Deactivate payment method; admin only. |

## Expenses

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/v1/accounts/{accountId}/expenses` | Create simple expense. |
| POST | `/api/v1/accounts/{accountId}/expenses/installments` | Create installment expense, derived debt, and budget impacts. |
| GET | `/api/v1/accounts/{accountId}/expenses` | List expenses. Query: `from`, `to`, `categoryId`, `paymentMethodId`, `participantId`, `paymentState` (registered state), `financialState` (EF-04, repeatable; derived state of installment purchases, applied before paginating), `includeCancelled` (optional boolean, default false: with no `status`, lists ACTIVE and CANCELLED; explicit `status` wins), `status`, `expenseType`, `search`, `page`, `size`, `sort`. Responses add `financialState` and `installmentDebt` (null for SIMPLE). |
| GET | `/api/v1/accounts/{accountId}/expenses/{expenseId}` | Get expense. |
| PUT | `/api/v1/accounts/{accountId}/expenses/{expenseId}` | Update simple active expense if owner or admin. |
| PATCH | `/api/v1/accounts/{accountId}/expenses/{expenseId}/cancel` | Cancel simple active expense if owner or admin. |
| POST | `/api/v1/accounts/{accountId}/expenses/{expenseId}/duplicate` | Duplicate simple active expense if owner or admin. Body: `expenseDate` required, optional `amount`, `description`, `paymentState`. |

## Debts

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/v1/accounts/{accountId}/debts` | Create manual debt. |
| GET | `/api/v1/accounts/{accountId}/debts` | List debts. Query: `state`, `sourceType`, `participantId`, `from`, `to`, `page`, `size`, `sort`. |
| GET | `/api/v1/accounts/{accountId}/debts/{debtId}` | Get debt. |
| PATCH | `/api/v1/accounts/{accountId}/debts/{debtId}/cancel` | Cancel manual debt if owner or admin. Derived debt cancellation is blocked in this MVP. |
| POST | `/api/v1/accounts/{accountId}/debts` (EF-05 fields) | Optional `repaymentMode` (`STANDARD` default, or `INTEREST_ONLY`), `periodicInterestRate` (fraction, 1 % = `0.01`), `interestPeriod` (`MONTHLY`), `originatedOn`, `initialPrincipalDate`, `initialPrincipalDatePrecision`. `INTEREST_ONLY`: no installments, rate required, `totalAmount` = initial principal (creates the `INITIAL_PRINCIPAL` movement, no expense/income/cash). `startDate` is the operational start of the history, not the disbursement date. `DebtResponse` adds `repaymentMode`, `periodicInterestRate`, `interestPeriod`, `originatedOn`, `interest` and `capital` (both null for `STANDARD`). |
| GET | `/api/v1/accounts/{accountId}/debts/{debtId}/interest-projection` | EF-05, read-only, `INTEREST_ONLY` only. Query: `extraCapital` (optional, > 0 and <= balance). Returns `currentBalance`, `periodicInterestRate`, `expectedInterest` and, with `extraCapital`, `extraCapital`, `balanceAfter`, `expectedInterestAfter`, `monthlySaving`. |
| GET | `/api/v1/accounts/{accountId}/debts/{debtId}/capital-movements` | EF-05. List capital movements (initial principal first, includes cancelled). |
| POST | `/api/v1/accounts/{accountId}/debts/{debtId}/capital-movements` | EF-05. Register an `ADDITIONAL_DISBURSEMENT` (`amount`, `movementDate?`, `datePrecision?` default `UNKNOWN`, `cashEffect?` only `NONE`, `notes?`, `idempotencyKey` REQUIRED, 8-100 chars; missing/blank -> `400 VALIDATION_ERROR` with `details[].field = "idempotencyKey"`). `INTEREST_ONLY` + ACTIVE debts only. Responds `201 {movement, debt}`; an idempotent retry (same key and content on the same debt) responds `200` with the existing movement and the current debt, a reused key with different content `409 CAPITAL_MOVEMENT_IDEMPOTENCY_CONFLICT`; total and remaining grow by the amount; no income/expense/cash is created. |
| POST | `/api/v1/accounts/{accountId}/debts/{debtId}/capital-movements/{movementId}/cancel` | EF-05. Cancel an additional disbursement (204) only while `remainingAmount >= amount`. The initial principal cannot be cancelled. |

## Debt Payments

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/v1/accounts/{accountId}/debts/{debtId}/payments` | Register payment (`capitalAmount` + optional `interestAmount`) and update debt/budget impacts. Responses add the derived `paymentKind` (`INTEREST_ONLY` capital 0, `CAPITAL_ONLY` interest 0, `MIXED`). Only `capitalAmount` reduces the debt remaining balance; `interestAmount` is recorded for reporting only and defaults to `0`. Optional `createExpense=true` creates a conceptual expense (amount = `capitalAmount + interestAmount`) with `sourceType=DEBT_PAYMENT`. |
| GET | `/api/v1/accounts/{accountId}/debts/{debtId}/payments` | List payments. Query: `from`, `to`, `paymentType`, `status`, `page`, `size`, `sort`. |
| GET | `/api/v1/accounts/{accountId}/debts/{debtId}/payments/{paymentId}` | Get payment detail. |

## Budgets

| Method | Path | Purpose |
|---|---|---|
| PUT | `/api/v1/accounts/{accountId}/budgets/{year}/{month}` | Create/update monthly budget; admin only. |
| GET | `/api/v1/accounts/{accountId}/budgets/{year}/{month}` | Get budget detail with sub-budgets and impacts. Manual sub-budget `spentAmount` is calculated from active simple expenses in the month/category. |
| POST | `/api/v1/accounts/{accountId}/budgets/{sourceYear}/{sourceMonth}/duplicate` | Duplicate a monthly budget into a target period; admin only. |
| POST | `/api/v1/accounts/{accountId}/budgets/annual` | Create all 12 monthly budgets for a year directly from the request body (`CreateAnnualBudgetRequest`); admin only. Different from the Excel-based `/imports/budgets/annual`. |
| GET | `/api/v1/accounts/{accountId}/budgets` | List budgets. Query: `year`, `status`, `sort`, `page`, `size`. |
| POST | `/api/v1/accounts/{accountId}/budgets/{budgetId}/sub-budgets` | Create manual sub-budget; admin only. |
| PUT | `/api/v1/accounts/{accountId}/budgets/{budgetId}/sub-budgets/{subBudgetId}` | Update manual sub-budget; admin only. |
| DELETE | `/api/v1/accounts/{accountId}/budgets/{budgetId}/sub-budgets/{subBudgetId}` | Deactivate manual sub-budget; admin only. |

## Income

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/v1/accounts/{accountId}/incomes` | Create income. |
| GET | `/api/v1/accounts/{accountId}/incomes` | List incomes. Query: `year`, `month`, `from`, `to`, `categoryId`, `participantId`, `status`, `search`, `page`, `size`, `sort`. |
| GET | `/api/v1/accounts/{accountId}/incomes/{incomeId}` | Get income. |
| PUT | `/api/v1/accounts/{accountId}/incomes/{incomeId}` | Update active income if owner or admin. |
| PATCH | `/api/v1/accounts/{accountId}/incomes/{incomeId}/cancel` | Cancel active income if owner or admin. |
| POST | `/api/v1/accounts/{accountId}/incomes/{incomeId}/duplicate` | Duplicate active income to another date if owner or admin. Body: `incomeDate` required, optional `amount`, optional `description`. |

## Analytics

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/v1/accounts/{accountId}/analytics/monthly-summary?year=&month=` | Monthly financial summary. |
| GET | `/api/v1/accounts/{accountId}/analytics/cashflow-summary?from=&to=` | Cashflow totals. Query: `participantId`, `categoryId`, `paymentMethodId`, `incomeBasis` (`ASSIGNED` default = income of the effective financial period; `RECEIVED` = by received date). Returns `incomeBasis`, `receivedIncome`, `assignedIncome`, `netReceivedCashflow`; `totalIncome`/`netCashflow` follow the basis; expenses and debt payments are always by their own date. |
| GET | `/api/v1/accounts/{accountId}/analytics/expense-summary?from=&to=` | Conceptual expense/purchase totals. Query: `categoryId`, `paymentMethodId`, `participantId`, `status`, `paymentState`, `expenseType`. |
| GET | `/api/v1/accounts/{accountId}/analytics/cashflow?from=&to=&groupBy=` | Real-money cashflow series grouped by `DAY`, `WEEK`, or `MONTH`. Query: `participantId`. |
| GET | `/api/v1/accounts/{accountId}/analytics/expenses-by-category?from=&to=` | Expense category breakdown. Query: `categoryId`, `paymentMethodId`, `participantId`, `status`, `paymentState`, `expenseType`. |
| GET | `/api/v1/accounts/{accountId}/analytics/expenses-by-payment-method?from=&to=` | Expense payment-method breakdown. Query: `categoryId`, `paymentMethodId`, `participantId`, `status`, `paymentState`, `expenseType`. |
| GET | `/api/v1/accounts/{accountId}/analytics/expenses-by-payment-method-type?from=&to=` | Expense payment-method type breakdown. Query: `categoryId`, `participantId`, `status`, `paymentState`, `expenseType`. |
| GET | `/api/v1/accounts/{accountId}/analytics/incomes-by-category?from=&to=` | Income category breakdown. Query: `categoryId`, `participantId`, `status`. |
| GET | `/api/v1/accounts/{accountId}/analytics/debt-summary` | Debt totals and counts. |
| GET | `/api/v1/accounts/{accountId}/analytics/budget-summary?year=&month=` | Monthly budget summary combining manual sub-budgets, dynamic manual expense execution, and debt impacts. |
| GET | `/api/v1/accounts/{accountId}/analytics/budget-vs-expenses-by-category?year=&month=` | Monthly comparison of active manual sub-budget planned amounts vs active conceptual expenses by category. |

## Expense Imports

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/v1/accounts/{accountId}/imports/expenses/template` | Download account-scoped `.xlsx` template with valid categories, payment methods, payment states, participants, and active debt options for preview. |
| POST | `/api/v1/accounts/{accountId}/imports/expenses/preview` | Multipart `.xlsx` preview; field name `file`. |
| POST | `/api/v1/accounts/{accountId}/imports/expenses/{batchId}/confirm` | Confirm valid rows, create expenses, and register debt payments for rows marked as debt payments. |
| GET | `/api/v1/accounts/{accountId}/imports/expenses/{batchId}` | Get import batch and row errors. |

## Income Imports

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/v1/accounts/{accountId}/imports/incomes/template` | Download direct import `.xlsx` template with active `INCOME` categories and participants. |
| POST | `/api/v1/accounts/{accountId}/imports/incomes/preview` | Multipart `.xlsx` preview; validates without creating and returns parsed row data plus errors. |
| POST | `/api/v1/accounts/{accountId}/imports/incomes` | Direct multipart `.xlsx` import; validates all rows then creates all incomes in one transaction. |

## Category Imports

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/v1/accounts/{accountId}/imports/categories/template` | Download direct import `.xlsx` template with `Nombre`, `Tipo` (`Gasto`/`Ingreso`), and optional `Descripcion`. |
| POST | `/api/v1/accounts/{accountId}/imports/categories/preview` | Multipart `.xlsx` preview; validates without creating and returns parsed row data plus errors. |
| POST | `/api/v1/accounts/{accountId}/imports/categories` | Direct multipart `.xlsx` import; admin-only, validates all rows then creates all categories in one transaction. |

## Payment Method Imports

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/v1/accounts/{accountId}/imports/payment-methods/template` | Download direct import `.xlsx` template with `Nombre`, `Tipo`, and optional `Descripcion` for payment methods. |
| POST | `/api/v1/accounts/{accountId}/imports/payment-methods/preview` | Multipart `.xlsx` preview; validates without creating and returns parsed row data plus errors. |
| POST | `/api/v1/accounts/{accountId}/imports/payment-methods` | Direct multipart `.xlsx` import; admin-only, validates all rows then creates all payment methods in one transaction. |

## Annual Budget Imports

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/v1/accounts/{accountId}/imports/budgets/annual/template` | Download direct annual budget `.xlsx` template with monthly base/override and optional participant scope support. |
| POST | `/api/v1/accounts/{accountId}/imports/budgets/annual/preview` | Multipart `.xlsx` preview; validates without creating and returns parsed row data, `categoryId`, `participantId`, `participantLabel`, `appliedMonths` and errors. |
| POST | `/api/v1/accounts/{accountId}/imports/budgets/annual` | Direct multipart `.xlsx` import; admin-only, validates all rows then creates 12 monthly budgets in one transaction. |

## Debt Imports

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/v1/accounts/{accountId}/imports/debts/template` | Download direct manual-debt `.xlsx` template with an optional participant dropdown. |
| POST | `/api/v1/accounts/{accountId}/imports/debts/preview` | Multipart `.xlsx` preview; validates without creating and returns parsed row data, `participantId`, `participantLabel` and errors. |
| POST | `/api/v1/accounts/{accountId}/imports/debts` | Direct multipart `.xlsx` import; `ACCOUNT_MEMBER` or `ACCOUNT_ADMIN` (same authorization as `POST /debts`), validates all rows then creates every manual debt in one transaction. Optional `SaldoPendiente` column lets an imported debt start at a partially-paid balance instead of the full capital - useful when migrating a debt from another tool. |

Debt payment registration accepts optional `createExpense`, `categoryId`, `paymentMethodId`, and `expenseDescription`. When `createExpense=true`, backend creates a conceptual expense with `sourceType=DEBT_PAYMENT`; cashflow still counts only the debt payment outflow.
