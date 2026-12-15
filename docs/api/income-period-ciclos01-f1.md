# CICLOS-01 F1 — Período financiero asignado a ingresos

- `incomeDate` = fecha efectiva de recepción (nunca cambia al asignar).
- `financialPeriod {year, month, source: AUTO|EXPLICIT, windowStart, windowEnd}`; `suggestedPeriod {year, month}` = el que resultaría por fecha.
- Crear/editar: `financialPeriod: {mode:'AUTO'|'EXPLICIT', year?, month?}`. En PUT, ausente = sin cambios; `{mode:'AUTO'}` limpia.
- `PATCH /api/v1/accounts/{id}/incomes/{incomeId}/period` — asignación individual.
- `POST /api/v1/accounts/{id}/incomes/period-assignments {incomeIds (1..200), financialPeriod}` → `{updated,totalAmount,byPeriod[]}`; todo o nada, ordenado y bajo bloqueo de cuenta.
- Listado: `basis=ASSIGNED` (por defecto) | `RECEIVED`. Resumen mensual de analytics: `incomeBasis`; `netCashBalance` siempre por fecha recibida.
- Idempotencia: operaciones `ASSIGN_INCOME_PERIOD(S)`. Auditoría: `INCOME_PERIOD_ASSIGNED` / `INCOME_PERIOD_CLEARED`.
- Errores: `INCOME_PERIOD_INVALID`, `INCOME_PERIOD_BATCH_EMPTY`, `INCOME_PERIOD_BATCH_TOO_LARGE`, `INCOME_ALREADY_CANCELLED`, `INCOME_NOT_FOUND`, `INCOME_UPDATE_NOT_ALLOWED` (403).
- Importación: columnas opcionales «Anio periodo»/«Mes periodo» (ambas o ninguna); plantillas antiguas siguen funcionando. Exportación: mismas dos columnas.
- Migración V61 aditiva (2 columnas NULL, CHECK pareja/rangos, índice parcial). Históricos sin asignación = AUTO; no se infiere nada.
