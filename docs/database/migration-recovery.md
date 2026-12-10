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
