# CICLOS-01 F2 — Restauración exacta desde la auditoría

Procedimiento operativo para deshacer **exactamente** un `applyUniform` (estado previo byte a byte de presupuestos, impactos y subplanes derivados). **No es un endpoint**: es un script SQL versionado (`restore_period_config_from_audit.sql`) que usa solo el evento `ACCOUNT_PERIOD_CONFIG_APPLIED`, que `applyUniform` escribe en la misma transacción.

## Cuándo usarlo
| Necesidad | Herramienta |
|---|---|
| Corregir un día mal elegido | Aplicar otro día con `PUT /period-config` (vista previa → `previewHash`). Es la vía normal. |
| Volver al estado exacto anterior (forense, fallo grave) | Este procedimiento. |
| Daño más amplio | Restaurar el respaldo (con exportación previa de las asignaciones de ingresos). |

## Qué contiene el evento (`metadata_json`, `previous_state_json`)
`impacts[]` (`impactId`, `fromBudgetId`, `fromLabel`, `toBudgetId`, `toLabel`) **en el orden de aplicación**; `budgets[]` (`budgetId`, `fromType/fromStart/fromEnd`, `toType/toStart/toEnd`) en el orden de aplicación; `createdBudgetIds[]`; contadores (`cycleOccurrencesRemoved`, `staleBudgetAlertsRemoved`); `previewHash`; y en `previous_state_json.validities[]` las vigencias archivadas (`cycleStartDay`, `effectiveYear`, `effectiveMonth`).

## Pasos
1. **Ventana de mantenimiento** (sin escritores en la cuenta) y **respaldo** previo: `pg_dump -Fc` + SHA-256.
2. Identificar el evento: `SELECT id, created_at FROM audit_events WHERE account_id = <cuenta> AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED' ORDER BY id DESC;` (solo se puede deshacer el **último**; el script se niega si hay uno posterior).
3. Ejecutar en **una transacción**:
   `psql -v ON_ERROR_STOP=1 -1 -c "SELECT set_config('restore.event_id', '<ID>', true)" -f docs/ciclos-01/restore_period_config_from_audit.sql`
4. Verificar: ventanas de presupuestos y ubicación de impactos iguales a las previas (hashes de la línea base del despliegue), `account_period_configs` con las vigencias archivadas, y `GET /period-config`.

## Garantías y límites
- Orden de bloqueo idéntico al de la operación (cuenta `FOR NO KEY UPDATE`, presupuestos por id, advisory del trigger). Los pasos se deshacen en **orden inverso** al de aplicación; como el orden de ida satisfacía las restricciones no diferibles (solape de presupuestos, unicidad por deuda/etiqueta), cada paso intermedio de vuelta también.
- El script aborta (y la transacción revierte) si: el evento no existe, hay un `applyUniform` posterior, o un presupuesto creado por la operación ya no está vacío.
- **No restaura** lo regenerable: las ocurrencias futuras no confirmadas de recurrencias `CYCLE` y las alertas de presupuesto con ventana obsoleta que la operación eliminó (D-G). El refresco normal de alertas las genera de nuevo con las ventanas restauradas.
- Las asignaciones explícitas de ingresos nunca se tocan (ni en la operación ni aquí).

## Reproducibilidad
La prueba `UniformCycleFlowIT.theAuditEventAloneRestoresTheExactPreviousState` ejecuta **este mismo script** tras un `applyUniform` (con presupuesto creado y vigencia pendiente archivada) y exige que el estado vuelva a ser idéntico. Ensayo con datos reales en copia aislada del respaldo de producción: `CICLOS-01/F2/restauracion_exacta_resultado.txt`.
