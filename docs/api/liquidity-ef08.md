# EF-08 — Balances, transfers and bank reconciliation

Base path `/api/v1/accounts/{accountId}`. Reads: any active member. Writes: `ACCOUNT_ADMIN`, except transfers (a MEMBER may transfer only between financial accounts they own). Non-member: 404 `ACCOUNT_NOT_FOUND`. Archived account: writes 403 `ACCOUNT_NOT_ACTIVE`, reads allowed.

## Endpoints (19)
| Method | Path | Notes |
|---|---|---|
| GET/POST | `/financial-accounts` | list / create (`name`, `kind`, `ownerParticipantId?`) |
| GET/PATCH | `/financial-accounts/{id}` | read / rename, owner, archive |
| PUT | `/financial-accounts/{id}/opening-balance` | `balanceDate`, `amount`, `idempotencyKey`; replay 200 `replayed=true` |
| GET | `/financial-accounts/{id}/balance?asOf=` | computed balance, `completeness`, `structuralWarnings[]`, `dataWarnings[]`, `unassigned{count,amount}` |
| GET | `/financial-accounts/{id}/movements` | ledger (paged) |
| PUT | `/payment-methods/{pmId}/financial-account` | link (`financialAccountId`, `effectiveFrom?` default today; earlier date audited as backdated) ; `null` unlinks |
| GET | `/payment-methods/{pmId}/financial-account/history` | link history |
| GET | `/liquidity?asOf=` or period | liquid total, liability total, net position; FAMILY/INDIVIDUAL |
| GET | `/liquidity/data-quality` | unassigned, unlinked methods, incomes without destination, possible withdrawals |
| GET/POST | `/transfers` | create: `fromFinancialAccountId`, `toFinancialAccountId`, `amount`, `transferDate`, `idempotencyKey` |
| POST | `/transfers/{id}/cancel` | `reason` |
| POST | `/financial-accounts/{id}/reconciliations/preview` | `asOfDate`, `declaredBalance` -> `planHash` |
| GET/POST | `/financial-accounts/{id}/reconciliations` | create needs `planHash` + `idempotencyKey`; stale preview -> 409 `RECONCILIATION_PREVIEW_STALE` |
| POST | `.../reconciliations/{rid}/explain` / `/cancel` | `causeCode` (incl. `PENDING_EF09`, `UNREGISTERED_MOVEMENT`, `DATA_ERROR`), note |

Income create/update accept an optional `financialAccountId` (`INCOME_DESTINATION_BEFORE_OPENING` when the date is not after the opening). A MEMBER may only use financial accounts it owns; a foreign or shared (no owner) account gives 403 `INCOME_DESTINATION_NOT_ALLOWED` with nothing written or audited (create, and update when the destination is sent). ADMIN may use any. Without `financialAccountId` the legacy behavior is unchanged.

## Rules
- `GET /financial-accounts/{id}/movements` of an account without an opening balance returns 422 `FINANCIAL_ACCOUNT_NOT_INITIALIZED`. This is intentional (contract decision), not a defect.
- Opening balance is at the close of `balance_date`; only movements with `date > balance_date` count. Transfers never precede the opening.
- Warnings: structural (`completeness=PARTIAL_EF09_PENDING`, `BALANCE_PARTIAL_EF09_PENDING`) vs data (`UNASSIGNED_MOVEMENTS`). Reconciliation stores both separately plus `unassignedAmount` and `differenceAfterUnassigned`. No automatic adjustments.
- No double counting: installment purchases are not card liabilities; their `DEBT_PAYMENT`s count once (liquidity outflow, or card charge if the reconciled expense medium is a card); generated `DEBT_PAYMENT` expenses are excluded; EF-03 reconciled expenses count net.
- Idempotency: same key + same body -> 200 replay, no write/audit; other body -> 409 `IDEMPOTENCY_KEY_REUSED`.
- Audit events: `FINANCIAL_ACCOUNT_*`, `OPENING_BALANCE_*`, `ACCOUNT_TRANSFER_*`, `BALANCE_RECONCILIATION_*`, `PAYMENT_METHOD_ACCOUNT_LINK_*`.

## Lock order
Account row `FOR SHARE` (`AccountWriteLock.lockShared`) -> idempotency advisory lock -> `financial_accounts` rows `FOR UPDATE` ascending id; payment method row `FOR NO KEY UPDATE` for links. No budget locks are taken, so it is compatible with the COR-04B adaptation (`FOR NO KEY UPDATE` on the account row).

## EF-09 clarification: net position (additive)
`GET /liquidity` now also returns `liquidNetPosition` (= `liquidTotal - liabilityTotal`). `financialNetPosition` keeps its EF-08 value and is **deprecated**: it is only liquidity minus card liabilities, not the financial net worth of `/analytics/financial-position` (which adds receivables and subtracts debts; see `reconciliationToLiquidity` in `financial-flows-ef09.md`).
