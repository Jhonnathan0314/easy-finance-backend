# Request Examples

## Register

```json
{
  "email": "user@example.com",
  "password": "Password123!",
  "fullName": "Demo User"
}
```

## Login

```json
{
  "email": "user@example.com",
  "password": "Password123!"
}
```

## Create Account

```json
{
  "name": "Personal",
  "description": "Main personal finance account"
}
```

## Create Category

```json
{
  "name": "Food",
  "description": "Meals and groceries",
  "type": "EXPENSE"
}
```

## Create Payment Method

```json
{
  "name": "Cash",
  "description": "Cash wallet",
  "type": "CASH"
}
```

## Create Expense

```json
{
  "categoryId": 10,
  "participantId": 1,
  "paymentMethodId": 20,
  "description": "Lunch",
  "amount": 45000.00,
  "expenseDate": "2026-05-12",
  "paymentState": "PAID"
}
```

## Create Installment Expense

```json
{
  "categoryId": 10,
  "participantId": 1,
  "paymentMethodId": 20,
  "description": "Cash advance",
  "totalAmount": 1000000.00,
  "expenseDate": "2026-05-12",
  "installmentCount": 12,
  "installmentAmount": 100000.00,
  "firstInstallmentDate": "2026-06-01",
  "debtName": "Cash advance installments",
  "notes": "Installments include financing costs"
}
```

## Create Manual Debt

```json
{
  "name": "Family loan",
  "participantId": 1,
  "description": "Short-term loan",
  "totalAmount": 900000.00,
  "installmentCount": 3,
  "installmentAmount": 300000.00,
  "startDate": "2026-05-15",
  "dueDate": "2026-08-15",
  "notes": "Pay monthly"
}
```

## Register Debt Payment

```json
{
  "paymentType": "INSTALLMENT",
  "amount": 100000.00,
  "paymentDate": "2026-06-05",
  "notes": "First payment"
}
```

## Register Debt Payment With Associated Expense

```json
{
  "paymentType": "INSTALLMENT",
  "amount": 100000.00,
  "paymentDate": "2026-06-05",
  "notes": "First payment",
  "createExpense": true,
  "categoryId": 10,
  "paymentMethodId": 20,
  "expenseDescription": "Debt payment"
}
```

## Upsert Budget

```json
{
  "name": "June 2026 budget",
  "status": "ACTIVE"
}
```

## Create SubBudget

```json
{
  "categoryId": 10,
  "participantId": 1,
  "name": "Food cap",
  "plannedAmount": 800000.00
}
```

## Create Income

```json
{
  "categoryId": 11,
  "participantId": 1,
  "description": "Monthly salary",
  "amount": 5000000.00,
  "incomeDate": "2026-05-30"
}
```

## Preview Expense Import

Multipart form-data:

- key: `file`
- value: `.xlsx` file

Headers expected in first sheet:

```text
Fecha | Descripción | Monto | Categoría | MedioPago | EstadoPago | AplicaPagoDeuda | Deuda | TipoPagoDeuda | NotasPagoDeuda | Participante
```

Older files without the debt-payment columns remain accepted. In the current template, `AplicaPagoDeuda`
supports `SI`/`NO`, `Deuda` is selected from active account debts, and `TipoPagoDeuda` supports
`INSTALLMENT`/`CAPITAL_PAYMENT`; preview validates these fields, and confirm creates simple
expenses and registers debt payments for rows with `AplicaPagoDeuda = SI`.

## Create INTEREST_ONLY debt and register a disbursement (EF-05)

```json
POST /api/v1/accounts/1/debts
{ "name": "Préstamo sintético", "totalAmount": 30000000, "startDate": "2024-11-23", "repaymentMode": "INTEREST_ONLY",
  "periodicInterestRate": 0.01, "interestPeriod": "MONTHLY", "initialPrincipalDatePrecision": "UNKNOWN" }

POST /api/v1/accounts/1/debts/7/capital-movements
{ "movementType": "ADDITIONAL_DISBURSEMENT", "amount": 20000000, "movementDate": "2025-12-01", "datePrecision": "APPROXIMATE", "notes": "diciembre 2025",
  "idempotencyKey": "6f1c2b9e-3c1d-4a53-9a0e-7d2f1b8c4e11" }   // REQUIRED (8-100 chars; without it: 400 VALIDATION_ERROR on idempotencyKey). One UUID per user intent; reuse the same key when retrying
```
