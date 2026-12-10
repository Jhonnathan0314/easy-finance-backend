# Business Rules

## Users and Participants

- Every `User` must have exactly one `Participant`.
- A `User` is the authentication identity.
- A `Participant` is the financial actor inside accounts.
- A participant can belong to one or many accounts.
- A user without an active participant cannot perform financial operations.

## Accounts

- Every financial record must belong to exactly one account.
- An account must have at least one active participant.
- A participant can operate only inside accounts where they have active membership.
- Financial operations must validate account membership before reading or writing account-scoped data.

## Roles

Global roles:

- `SUPER_ADMIN`
- `USER`

Account roles:

- `ACCOUNT_ADMIN`
- `ACCOUNT_MEMBER`

Rules:

- Global roles provide technical system authorization.
- Account roles provide functional authorization.
- Financial operations are authorized primarily through account roles.
- `ACCOUNT_ADMIN` can manage account configuration and sensitive account data.
- `ACCOUNT_MEMBER` can register operational financial movements when permitted.

## Categories

- Categories belong to an account.
- Categories are not global.
- Category names must be unique within an account.
- Active uniqueness is enforced by `(accountId, type, normalizedName)` for `ACTIVE` records.
- An existing `INACTIVE` category with the same name/type does not block creating a new `ACTIVE` category.
- Categories can classify expenses, sub-budgets, and reports.
- A category cannot be used across accounts.
- Category Excel import is direct (no persisted preview batch):
  - requires `ACCOUNT_ADMIN` on an active account,
  - supports `/preview`, which validates and returns parsed row data without creating categories,
  - validates all rows first,
  - creates all categories only if all rows are valid,
  - creates standard `ACTIVE` categories and preserves optional `description`.

## Payment Methods

- Payment methods belong to an account.
- Active uniqueness is enforced by `(accountId, normalizedName)` for `ACTIVE` records.
- An existing `INACTIVE` payment method with the same name does not block creating a new `ACTIVE` payment method.
- A payment method can have a responsible participant.
- Payment methods can be used by expenses and debts.
- Payment method responsible participant must belong to the same account.
- Supported MVP types:
  - `CASH`
  - `BANK_ACCOUNT`
  - `CREDIT_CARD`
  - `DEBIT_CARD`
  - `DIGITAL_WALLET`
  - `OTHER`
- Payment-method Excel import is direct (no persisted preview batch):
  - requires `ACCOUNT_ADMIN` on an active account,
  - supports `/preview`, which validates and returns parsed row data without creating payment methods,
  - validates all rows first,
  - creates all payment methods only if all rows are valid,
  - creates standard `ACTIVE` payment methods and preserves optional `description`.

## Expenses

- Every expense belongs to one account.
- Expense category must belong to the same account.
- Expense payment method must belong to the same account.
- Expense responsible participant must belong to the same account.
- Expense create/update can receive an optional `participantId`.
- When `participantId` is omitted on create, the authenticated participant is used.
- When `participantId` is omitted on update, the existing expense participant is preserved.
- `ACCOUNT_ADMIN` can assign any active participant in the account; regular members can only assign themselves.
- Expense amount must be greater than zero.
- Currency is COP in the MVP.
- Expense payment state is simple/manual:
  - `PENDING`
  - `PARTIAL`
  - `PAID`
- A partially paid expense does not require a payment table in the MVP.

## Simple Expenses

- A simple expense does not generate debt.
- It impacts reports and budget comparisons.
- It can be manually marked as pending, partial, or paid.
- Simple expenses have a `sourceType`:
  - `MANUAL`: created through the normal expense API.
  - `IMPORT`: created through Excel import.
  - `DEBT_PAYMENT`: conceptual expense associated with a debt payment.
- Cashflow excludes `DEBT_PAYMENT` expenses because the debt payment already represents the real money outflow.
- Expense Excel import preview can resolve an optional row-level `Participante`.
- If an imported expense row omits `Participante`, the authenticated preview participant is used.
- Imported expense participant assignment follows the same rule as manual expenses: `ACCOUNT_ADMIN` can assign any active account participant, and regular members can only assign themselves.

## Installment Expenses

- An installment expense must generate exactly one derived debt.
- The user does not manually create the derived debt.
- Expense and derived debt must be created in the same transaction.
- The derived debt inherits the assigned participant from the installment expense.
- If debt creation fails, the expense must not be persisted.
- `totalAmount` is the original purchase or advance amount.
- `installmentAmount * installmentCount` is the financed debt total to pay.
- The financed debt total can be equal to or greater than `totalAmount`; a greater value represents implicit interest, insurance, or financing costs.
- The financed debt total cannot be lower than `totalAmount`.
- Installment expense must include:
  - total amount
  - number of installments
  - installment amount
  - payment method
  - responsible participant
  - start date

## Debts

- Debts can be manual or derived from installment expenses.
- A debt belongs to one account.
- A debt has one responsible participant.
- Manual debt creation can receive an optional `participantId`.
- When `participantId` is omitted, the authenticated participant is used.
- `ACCOUNT_ADMIN` can assign any active participant in the account; regular members can only assign themselves.
- Debts derived from installment expenses inherit the participant assigned to the origin expense.
- A debt has one payment method.
- A debt amount must be greater than zero.
- Installments must be greater than zero.
- Installment amount must be greater than zero.
- Interests are not calculated by the system.
- Interest or financing costs are assumed to be included in the installment amount.
- Debt response exposes:
  - `totalAmount`: principal/original debt amount.
  - `scheduledTotalAmount`: total programmed to pay (can include implicit financing costs).
  - `remainingBalance`: pending principal.
- `remainingBalance` is initialized with `totalAmount` (principal).
- Debt end date is calculated by adding calendar months to the start date according to the installment count.
- Debt states:
  - `ACTIVE`
  - `PAID`

## Debt Payments

- Formal payments apply only to debts.
- Debt payment types:
  - `INSTALLMENT`
  - `CAPITAL_PAYMENT`
- Every payment reduces debt remaining balance.
- Remaining balance cannot become negative.
- A paid debt cannot receive new payments.
- If remaining balance becomes zero, debt state becomes `PAID`.
- If remaining balance is greater than zero, debt state remains `ACTIVE`.
- Debt payments are a target for functional audit events once that capability is implemented (see "Audit" section below); this is not yet enforced by any code.
- Manual debt payment registration can optionally create an associated conceptual expense when the request explicitly sets `createExpense = true`.
- Associated debt-payment expenses are `SIMPLE`, `ACTIVE`, `PAID`, use `sourceType = DEBT_PAYMENT`, and keep a reference to the created debt payment.

## Budgets

- Budgets are monthly in the MVP.
- There must be at most one monthly budget per account and period.
- A monthly budget is identified by account, year, and month.
- Annual budget creation is an orchestration action that creates the 12 monthly budgets for a year; it does not create a new annual entity.
- Annual budget creation is all-or-nothing and fails if any month in the target year already exists for the account.
- Annual budget Excel import can create the 12 monthly budgets with base rows and month-specific overrides.
- Annual budget import supports optional `Participante` per sub-budget row. Blank participant creates a global manual sub-budget; a selected participant scopes the sub-budget to that participant.
- Annual budget import duplicate and override rules use `(categoryId, normalizedSubBudgetName, participantId)` so global and participant-scoped sub-budgets do not collide.
- If a debt-derived impact targets a missing monthly budget, the system creates that budget automatically.
- A budget groups sub-budgets and budget impacts.

## Sub-Budgets

- A sub-budget belongs to one monthly budget.
- A sub-budget can be user-defined or debt-derived.
- A debt-derived sub-budget must reference the originating debt.
- Sub-budget amount must be greater than or equal to zero.
- If a sub-budget references category or responsible participant, they must belong to the same account.
- Manual sub-budgets can receive an optional `participantId`.
- `participantId = null` means global execution by category, preserving the existing budget behavior.
- If `participantId` is present, manual sub-budget execution is calculated only from active simple expenses in the same month, category, and participant.
- Dynamic manual execution includes `MANUAL` and `IMPORT` expenses and excludes `DEBT_PAYMENT` expenses to avoid double counting.
- Debt-derived sub-budgets inherit the participant from the derived debt.

## Budget Impacts

- Budget impacts represent traceable financial effects on monthly budgets.
- Installment expense debts generate budget impacts for each installment month.
- Each impact must reference:
  - account
  - monthly budget
  - source type
  - amount
  - originating debt when debt-derived
  - originating expense when expense-derived
- Debt payment updates the paid amount/progress of the corresponding budget impact when applicable.

## Income

- Income belongs to one account.
- Income has one responsible participant.
- Income create/update can receive an optional `participantId`.
- When `participantId` is omitted on create, the authenticated participant is used.
- When `participantId` is omitted on update, the existing income participant is preserved.
- `ACCOUNT_ADMIN` can assign any active participant in the account; regular members can only assign themselves.
- Income amount must be greater than zero.
- Income is currently event-based: each income has a specific `incomeDate`.
- Income is included in reports and dashboard calculations.
- Income Excel import is direct (no persisted preview batch):
  - supports `/preview`, which validates and returns parsed row data plus resolved `categoryId`, `participantLabel`, and `participantId` without creating incomes,
  - validates all rows first,
  - creates all incomes only if all rows are valid,
  - resolves optional row-level `Participante` and falls back to the authenticated participant when blank or missing,
  - applies the same admin/member assignment rules as manual income,
  - stores normal rows in `incomes` with status `ACTIVE`.

## Audit

- Main financial entities require technical audit fields (implemented today):
  - `created_at`
  - `updated_at`
  - `created_by`
  - `updated_by`
- Functional audit events for critical operations are a planned capability, not yet implemented. No code
  currently emits functional audit events for: expense creation, derived debt creation, manual debt creation,
  debt payment registration, budget creation, budget impact creation/update, Excel import confirmation, or
  account role changes. See `docs/audit/audit-strategy.md` for the target design.

## Outside the MVP

Mutual debts are outside the MVP.

## Pending Decisions

- Exact deletion policy: physical delete, soft delete, or state-only archival.
- Whether manual debts should automatically generate budget impacts.
- Exact permissions for `ACCOUNT_MEMBER` on update operations.
- Full recurring income templates remain a future phase; current duplication is a UX helper for event-based incomes.

## Debt payment ↔ expense reconciliation (EF-03)
See `docs/domain/debt-payment-expense-reconciliation.md`: explicit, audited and reversible link; the original expense is the conceptual representative; cash counts the payment and, optionally, the excess.
