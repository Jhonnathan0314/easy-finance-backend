# Enums

Use these exact string values.

## Global Roles

- `USER`
- `SUPER_ADMIN`

## Account Roles

- `ACCOUNT_ADMIN`
- `ACCOUNT_MEMBER`

## Account Status

- `ACTIVE`
- `INACTIVE`
- `ARCHIVED`

## Account Participant Status

- `ACTIVE`
- `INACTIVE`

## Catalog Status

- `ACTIVE`
- `INACTIVE`

## Category Type

- `EXPENSE`
- `INCOME`

## Payment Method Type

- `CASH`
- `BANK_ACCOUNT`
- `CREDIT_CARD`
- `DEBIT_CARD`
- `DIGITAL_WALLET`
- `OTHER`

## Expense Payment State

- `PENDING`
- `PARTIAL`
- `PAID`

## Expense Status

- `ACTIVE`
- `CANCELLED`

## Expense Type

- `SIMPLE`
- `INSTALLMENT`

## Expense Source Type

- `MANUAL`
- `IMPORT`
- `DEBT_PAYMENT`

## Debt State

- `ACTIVE`
- `PAID`
- `CANCELLED`

## Debt Source Type

- `MANUAL`
- `INSTALLMENT_EXPENSE`

## Debt Payment Type

- `INSTALLMENT`
- `CAPITAL_PAYMENT`

## Debt Payment Status

- `ACTIVE`
- `CANCELLED`

## Budget Status

- `ACTIVE`
- `CLOSED`
- `ARCHIVED`

## SubBudget Status

- `ACTIVE`
- `INACTIVE`

## SubBudget Source Type

- `MANUAL`
- `DEBT_DERIVED`

## BudgetImpact Status

- `ACTIVE`
- `PAID`
- `CANCELLED`

## BudgetImpact Source Type

- `DEBT_INSTALLMENT`

## Income Status

- `ACTIVE`
- `CANCELLED`

## Expense Import Batch Status

- `PREVIEW`
- `CONFIRMED`
- `CANCELLED`

## Import Row Error Codes

- `REQUIRED`
- `INVALID_DATE`
- `INVALID_AMOUNT`
- `CATEGORY_NOT_FOUND`
- `CATEGORY_INACTIVE`
- `CATEGORY_INVALID_TYPE`
- `PAYMENT_METHOD_NOT_FOUND`
- `PAYMENT_METHOD_INACTIVE`
- `INVALID_PAYMENT_STATE`
- `IMPORT_DEBT_PAYMENT_DEBT_REQUIRED`
- `IMPORT_DEBT_PAYMENT_TYPE_REQUIRED`
- `IMPORT_DEBT_PAYMENT_FIELDS_NOT_ALLOWED`
- `IMPORT_DEBT_NOT_FOUND`
- `IMPORT_DEBT_NOT_ACTIVE`
- `IMPORT_DEBT_PAYMENT_EXCEEDS_REMAINING_BALANCE`
- `IMPORT_DEBT_PAYMENT_TYPE_INVALID`
- `IMPORT_DEBT_PAYMENT_FLAG_INVALID`

## InstallmentFinancialState (EF-04, derived, read-only)
`PENDING`, `PARTIALLY_PAID`, `SETTLED`, `NO_ACTIVE_OBLIGATION`, `REQUIRES_REVIEW`. Returned as `ExpenseResponse.financialState` (null for SIMPLE) and accepted
(repeatable) as `GET /expenses?financialState=`. It is different from `paymentState` (registered, always PENDING for installment purchases), `status` (record) and
the debt `state`. See `docs/domain/installment-financial-state.md` for the rules.

## Debt Repayment Mode (EF-05)

- `STANDARD` (default)
- `INTEREST_ONLY`

## Debt Interest Period (EF-05)

- `MONTHLY`

## Debt Payment Kind (EF-05, derived in responses)

- `INTEREST_ONLY` (capital 0)
- `CAPITAL_ONLY` (interest 0)
- `MIXED`

## Capital Movement (EF-05)

- Type: `INITIAL_PRINCIPAL`, `ADDITIONAL_DISBURSEMENT`
- Status: `ACTIVE`, `CANCELLED`
- Date precision: `EXACT`, `APPROXIMATE`, `UNKNOWN`
- Cash effect: `NONE` (only value accepted today), `CASH_INFLOW` (rejected: `CAPITAL_MOVEMENT_CASH_INFLOW_NOT_SUPPORTED`)
