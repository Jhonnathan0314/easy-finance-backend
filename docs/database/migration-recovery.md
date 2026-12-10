# Migration and recovery strategy — V26 `debt_payments.cashflow_treatment` (EF-02)

## What V26 does
Adds `debt_payments.cashflow_treatment VARCHAR(30) NOT NULL DEFAULT 'CASH_OUTFLOW'` plus
`chk_debt_payments_cashflow_treatment`. Additive and non-destructive. Every pre-existing row becomes
`CASH_OUTFLOW`; nothing is reclassified automatically.

## Backup and restore
1. Before deploying, take a logical backup of the target database (`pg_dump -Fc`) and keep it until the release is validated.
   Record the output of `SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1`.
2. Rehearse on a restored copy of the backup (isolated container), never directly on production.
3. A full restore (new empty database + `pg_restore`) is the only supported way to go back to the pre-V26 *state*. It loses any
   data written after the backup, including payments registered with the new treatment, so it is a last resort.

## Backend/schema compatibility
| Backend | Schema without V26 | Schema with V26 |
|---|---|---|
| Pre-EF-02 | OK | OK. The column is ignored; Hibernate inserts omit it and the `DEFAULT` applies; reads do not select it. |
| EF-02 | Fails (Flyway applies V26 at startup; column required by the entity) | OK |

Consequence: deploy order is *schema and application together* (Flyway runs at application startup).

## Application rollback
Roll back the application image/version only. **Do not drop the column.** The pre-EF-02 backend works with the extra column.
Caveat while rolled back: payments registered with `ALREADY_WITHHELD` keep that value, but the old backend's analytics subtract
them again as cash outflow (the double deduction returns for those rows) and new payments are stored as `CASH_OUTFLOW`.

## Risk of dropping the column
Dropping `cashflow_treatment` irreversibly loses every `ALREADY_WITHHELD` classification (it cannot be re-derived: it is never
inferred from participant, bank, debt name or `createExpense`). If it must ever be removed, first export
`SELECT id, account_id, cashflow_treatment FROM debt_payments WHERE cashflow_treatment <> 'CASH_OUTFLOW'`.

## Corrections: forward migrations only
Never edit an applied migration, delete rows from `flyway_schema_history` or run ad-hoc DDL on production. If the model needs to
change (new treatment value, different default, constraint change), add `V27+` that alters the column/constraint. Removing the
feature, if ever required, is also a forward migration (`V27`) executed after exporting the classifications as above.
Flyway `repair` is only for checksum/failed-migration metadata and must be run deliberately, never as routine recovery.

# V27 `expenses` reconciliation columns (EF-03)
Additive; historical expenses stay unreconciled. Back up before applying V27 anywhere real (not authorized in this phase).

## Compatibility is not functional safety
A pre-V27 application *runs* against a V27 schema (it never mentions the new columns; verified in `V27ReconciliationMigrationIT`), but that does not make it safe once reconciliations exist.

### A. Rollback with NO current reconciliations (`SELECT count(*) FROM expenses WHERE reconciled_debt_payment_id IS NOT NULL` = 0)
The application can be rolled back while keeping V27 (the extra columns are ignored). The EF-02 caveats above still apply.

### B. Rollback WITH current reconciliations
The older application ignores the links: the duplicated analytics reappear (the reconciled expense and the generated expense both count again) and it can edit, cancel or duplicate reconciled records, silently breaking the economic equivalence. **Before running the older version, prevent writes** (maintenance mode / read-only access) until a safe recovery is defined. Prefer a **forward fix** (a corrected application version or a new migration). Do **not** restore the database automatically and do **not** drop V27 or its columns; unlinking is a deliberate, audited user action (`POST …/unlink`), never a recovery script.

No triggers or maintenance mechanisms were added for this; the strategy is documented and verified only.

## Corrections: forward migrations only
Never edit an applied migration, delete rows from `flyway_schema_history`, or run ad-hoc DDL on production. Flyway `repair` is only for checksum/failed-migration metadata.
