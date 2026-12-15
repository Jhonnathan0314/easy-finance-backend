# CICLOS-01 F2 — Restauración exacta desde la auditoría

Procedimiento operativo para deshacer **exactamente** un `applyUniform` (estado previo byte a byte de presupuestos, impactos y subplanes derivados). **No es un endpoint**: es un script SQL versionado (`restore_period_config_from_audit.sql`) que usa solo el evento `ACCOUNT_PERIOD_CONFIG_APPLIED`, que `applyUniform` escribe en la misma transacción.

## Cuándo usarlo
| Necesidad | Herramienta |
|---|---|
| Corregir un día mal elegido | Aplicar otro día con `PUT /period-config` (vista previa → `previewHash`). Es la vía normal. |
| Volver al estado exacto anterior (forense, fallo grave) | Este procedimiento. |
| Daño más amplio | Restaurar el respaldo (con exportación previa de las asignaciones de ingresos). |

## Qué contiene el evento (`metadata_json`, `previous_state_json`)
`postCounts` (nº de presupuestos, impactos y subplanes tras la operación); `impacts[]` (`impactId`, `fromBudgetId`, `fromLabel`, `toBudgetId`, `toLabel`) **en el orden de aplicación**; `budgets[]` (`budgetId`, `fromType/fromStart/fromEnd`, `toType/toStart/toEnd`) en el orden de aplicación; `createdBudgetIds[]`; contadores (`cycleOccurrencesRemoved`, `staleBudgetAlertsRemoved`); `previewHash`; y en `previous_state_json.validities[]` las vigencias archivadas (`cycleStartDay`, `effectiveYear`, `effectiveMonth`).

## Pasos
1. **Ventana de mantenimiento** (sin escritores en la cuenta) y **respaldo** previo: `pg_dump -Fc` + SHA-256.
2. Identificar el evento: `SELECT id, created_at FROM audit_events WHERE account_id = <cuenta> AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED' ORDER BY id DESC;` (solo se puede deshacer el **último**; el script se niega si hay uno posterior).
3. Ejecutar en **una transacción**:
   `psql -v ON_ERROR_STOP=1 -1 -c "SELECT set_config('restore.event_id', '<ID>', true)" -f docs/ciclos-01/restore_period_config_from_audit.sql`
4. Verificar: ventanas de presupuestos y ubicación de impactos iguales a las previas (hashes de la línea base del despliegue), `account_period_configs` con las vigencias archivadas, y `GET /period-config`.

## Garantías y límites
- Orden de bloqueo idéntico al de la operación (cuenta `FOR NO KEY UPDATE`, presupuestos por id, advisory del trigger). Los pasos se deshacen en **orden inverso** al de aplicación; como el orden de ida satisfacía las restricciones no diferibles (solape de presupuestos, unicidad por deuda/etiqueta), cada paso intermedio de vuelta también.
- **Comprobaciones bajo bloqueo, antes de escribir** (si alguna falla, el script aborta y la transacción revierte sin cambios; nunca sobrescribe cambios posteriores):
  1. el evento existe y no hay un `applyUniform` posterior en la cuenta;
  2. el número de presupuestos, impactos y subplanes es el registrado en `postCounts` (nadie creó ni borró filas);
  3. la vigencia actual es exactamente la que escribió la operación;
  4. cada presupuesto movido conserva la ventana que dejó la operación;
  5. cada impacto movido (y su subplan derivado) sigue en el presupuesto y la etiqueta que dejó la operación;
  6. los presupuestos creados por la operación siguen vacíos.
  Cambios legítimos posteriores que no tocan lo movido (nuevos gastos, importes de planes manuales, pagos) no bloquean ni se pisan: el script solo reubica lo que movió la operación. Ante cualquier aborto, revisar a mano qué cambió antes de decidir (p. ej. aplicar otro día con `PUT`).
- **No restaura** lo regenerable: las ocurrencias futuras no confirmadas de recurrencias `CYCLE` y las alertas de presupuesto con ventana obsoleta que la operación eliminó (D-G). Las alertas que una persona pospuso, descartó o resolvió **no se eliminan nunca** (ni su ocurrencia), así que no hay nada que restaurar de ellas. El refresco normal de alertas las genera de nuevo con las ventanas restauradas.
- Las asignaciones explícitas de ingresos nunca se tocan (ni en la operación ni aquí).

## Reproducibilidad
La prueba `UniformCycleFlowIT.theAuditEventAloneRestoresTheExactPreviousState` ejecuta **este mismo script** tras un `applyUniform` (con presupuesto creado y vigencia pendiente archivada) y exige que el estado vuelva a ser idéntico. Ensayo con datos reales en copia aislada del respaldo de producción: `CICLOS-01/F2/restauracion_exacta_resultado.txt`.
