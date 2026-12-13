# EF-11 — Credit cards API

Base `/api/v1/accounts/{accountId}`. Errors `{code,message}`. Read: active members. Write: ADMIN or the owner of that card (403 `CARD_ACCOUNT_NOT_ALLOWED`); archived account read-only; non-card financial account 422 `CARD_ACCOUNT_INVALID`. POST: 201 created, 200 replay (`replayed=true`), 409 `IDEMPOTENCY_KEY_REUSED` for different content. Rejections write and audit nothing.

Every figure carries `basis` (CALCULATED | DECLARED | ESTIMATED); `paymentApplication = ESTIMATED_FIFO`; interest and mora are never calculated; without declared terms dates are `NOT_ESTIMABLE`. `cardLiabilityBasis = ALL_CARD_CHARGES` (also on EF-08 balance/liquidity and EF-09 position).

| Endpoint | Purpose |
|---|---|
| `POST/GET /card-accounts/{faId}/terms`, `GET .../terms/history` | declared terms, new version closes the previous |
| `GET/PUT /card-accounts/{faId}/opening-composition` | declaredTotal = installmentCapital + revolvingBalance |
| `GET /card-accounts/{faId}/summary?asOf` | limit / used{components} / available, nextCut, nextDue, billed, unbilled, status, overdueKind, warnings |
| `GET /cards/overview`, `GET /cards/obligations?from&to&asOf` | all cards / payment obligations (EF-18 read contract) |
| `GET /card-accounts/{faId}/billing-periods` | periods: totalDue, paymentsApplied, pending, minimumKnown, overdueKind |
| `POST/GET /card-accounts/{faId}/statements`, `GET .../{id}`, `POST .../{id}/cancel`, `POST .../{id}/replace` | declared statements (immutable) |
| `GET .../statements/{id}/comparison`, `POST/GET .../statements/{id}/reconciliations` | declared vs calculated; reconciliation never writes anything else; `stale` flag |
| `POST/GET /card-accounts/{faId}/movements`, `GET .../{id}`, `POST .../{id}/cancel` | bank charges / credits |

Errors (422 unless noted): CARD_TERMS_INVALID, CARD_TERMS_OVERLAP, CARD_OPENING_COMPOSITION_INVALID, STATEMENT_DATE_INVALID, STATEMENT_AMOUNT_INVALID, STATEMENT_PERIOD_OVERLAP, STATEMENT_REASON_REQUIRED, STATEMENT_NOT_RECONCILABLE, RECONCILIATION_CAUSE_INVALID, CARD_MOVEMENT_INVALID, CARD_MOVEMENT_BEFORE_OPENING, CARD_MOVEMENT_REFUND_REQUIRES_EXPENSE, CARD_REVERSAL_KIND_REQUIRED, CARD_EXPENSE_INVALID, CARD_REFUND_BEFORE_EXPENSE, ACCOUNT_NOT_INITIALIZED; 409: CARD_REFUND_EXCEEDS_EXPENSE, CARD_CLASSIFICATION_EXCEEDS_EXPENSE, STATEMENT_NOT_ACTIVE, RECORD_REFERENCED_BY_CARD, TRANSFER_REFERENCED_BY_FUND.
Warnings: CARD_TERMS_MISSING, CARD_OPENING_COMPOSITION_MISSING, CARD_OPENING_MISMATCH, INSTALLMENT_CAPITAL_EXCEEDS_DECLARED_TOTAL, INACTIVE_CARD_WITH_BALANCE, STATEMENT_COMPONENTS_INCONSISTENT, STATEMENT_BEFORE_OPENING, OVER_LIMIT, TRANSITION/SHORT/LONG_BILLING_PERIOD, CUT_DATE_DIFFERS_FROM_RULE, UNCLASSIFIED_CARD_CREDIT, CARD_CHARGE_CLASSIFICATION_PENDING, CLOSING_OVERLAPS_STATEMENT (credit-card-closing `warnings`).

EF-10 additive: `PATCH /funds/{id}` accepts `cardFinancialAccountId` / `clearCardFinancialAccount` (422 FUND_CARD_ACCOUNT_INVALID, 409 FUND_CARD_ACCOUNT_REFERENCED); WITHDRAWAL accepts `cardPaymentTransferId` (ACTIVE LIABILITY_PAYMENT into the fund's card, accumulated <= transfer amount; 422 FUND_CARD_ACCOUNT_REQUIRED / FUND_TRANSFER_DESTINATION_MISMATCH / FUND_REFERENCE_EXCEEDS_RECORD); cancelling that transfer: 409 TRANSFER_REFERENCED_BY_FUND.

## Obligations feed for EF-10
`GET /funds/availability` (`cardObligations`, `freeAfterCardDue`) and `FundView.cardPaymentReserve` read the same obligation model as `GET /cards/obligations`. `/cards/obligations` also lists the amount billed before the first modelled period (opening balance not yet paid under FIFO) as an obligation with `periodIndex=-1`, `status=BILLED`, `due{date:null,basis:NOT_ESTIMABLE}`; it is only emitted when billing periods exist (nothing is invented without declared terms).

## Payment method link protection
`PUT /payment-methods/{id}/financial-account` (create / re-link / remove) answers 409 `PAYMENT_METHOD_LINK_REFERENCED_BY_CARD` (`details`: `cardFinancialAccountIds`, `expenses`, `installmentDebts`, `cardMovements`, `statements`, `openingCompositions`, all counts/ids) when the change would reassign installment debts (capital would count on two cards), statements, the opening composition or card movements tied to the method's expenses. If nothing historical is affected (or the method has no card data) it behaves exactly as in EF-08.

## Concurrency
Registering / replacing statements locks the card financial account row FOR UPDATE (account FOR SHARE -> idempotency key -> card -> statement) before validating the overlap: of N concurrent overlapping statements exactly one wins, the others get 422 `STATEMENT_PERIOD_OVERLAP`; the DB trigger is only a backstop.
