# COR-04B — Adaptación del rango de presupuestos existentes

Permite cambiar el snapshot (`period_type`, `period_start`, `period_end`) de los presupuestos ya creados para alinearlos con el **resolver operativo** de la cuenta (vigencias de `period-config` iniciadas + la pendiente). Los demás datos (subpresupuestos, impactos, gastos, ingresos, pagos, fechas) NO se tocan y no se generan planes nuevos. No hay SQL manual: una sola transacción, con confirmación por `planHash`.

Base: `/api/v1/accounts/{accountId}/budgets/period-adaptation`. Auth: Bearer JWT, **ADMIN activo de una cuenta ACTIVA** en ambos endpoints (MEMBER 403 `ACCOUNT_ADMIN_REQUIRED`; cuenta archivada 403 `ACCOUNT_NOT_ACTIVE`; no miembro / otra cuenta 404 `ACCOUNT_NOT_FOUND`; sin token o inválido 401). Errores `{timestamp,status,error,code,message,path,correlationId,details}`.

## GET `/preview` (solo lectura)

```json
{
  "accountId": 1, "businessDate": "2026-12-11",
  "configs": [{"cycleStartDay": 15, "effectiveYear": 2027, "effectiveMonth": 1}],
  "planHash": "<sha256 hex>",
  "items": [{
    "budgetId": 36, "year": 2026, "month": 12, "status": "ACTIVE",
    "currentPeriodType": "CALENDAR_MONTH", "currentStart": "2026-12-01", "currentEnd": "2026-12-31",
    "targetPeriodType": "FINANCIAL_CYCLE", "targetStart": "2026-12-01", "targetEnd": "2026-12-14", "transition": true,
    "action": "ADAPT",                       // ADAPT | NO_CHANGE | BLOCKED
    "blockers": [{"code": "...", "message": "..."}],
    "activeSubBudgets": 36, "plannedTotal": 9191575,
    "impactsByStatus": {"ACTIVE": 0, "PAID": 4, "CANCELLED": 0},
    "expensesCurrentRange": {"count": 0, "sum": 0}, "expensesTargetRange": {"count": 0, "sum": 0}
  }],
  "summary": {"adapt": 21, "noChange": 35, "blocked": 0}
}
```

Un ítem por presupuesto de la cuenta. `expenses*Range` = gastos `ACTIVE` de la cuenta fechados en el rango (informativo). `planHash` = SHA-256 de: cuenta, vigencias y, por cada ítem `ADAPT`, `(budgetId, updated_at, tipo/rango actual, tipo/rango objetivo)`. Cualquier PUT del presupuesto, cambio de vigencia o cambio de rango lo invalida; los ítems `NO_CHANGE` no participan.

## POST `/apply` — body `{"planHash": "..."}`

Una transacción: bloqueo de la cuenta (fila de la cuenta, filas de presupuestos y el advisory lock por cuenta de V34), recálculo del plan y:

| Caso | Respuesta |
|---|---|
| `planHash` == hash vigente, sin bloqueos, con ADAPT | **200** `{"status":"APPLIED","accountId","planHash","appliedAt","adaptedCount","adapted":[{"budgetId","year","month","from":{"type","start","end"},"to":{...}}]}` |
| `planHash` ya aplicado antes en la cuenta (replay, también concurrente) | **200** `{"status":"ALREADY_APPLIED", ...}` con el resumen guardado; no escribe ni audita |
| hash vigente pero sin nada que adaptar | **200** `{"status":"NOTHING_TO_ADAPT","adaptedCount":0}`; no escribe |
| hash distinto y no aplicado antes | **409** `BUDGET_ADAPTATION_PLAN_STALE` (pedir un nuevo preview). También ante deadlock/serialización recuperable |
| el plan tiene algún ítem BLOCKED | **422** `BUDGET_ADAPTATION_BLOCKED`; `details[]` = `{field:"budget 2026-12 (id 36)", message:"CODE: detalle"}`; no escribe nada (ni los ítems sin bloqueo) |
| `planHash` ausente | 400 `VALIDATION_ERROR` |
| el trigger anti-solape rechaza un UPDATE | 409 `BUDGET_PERIOD_OVERLAP` con rollback total |

## Reglas del plan

1. **Objetivo** = `resolver operativo(etiqueta)`; si tipo y rango coinciden con los actuales: `NO_CHANGE` (los presupuestos históricos anteriores a la transición caen aquí por sí solos).
2. **Período cerrado** — `BUDGET_PERIOD_CLOSED`: solo para ítems que cambian, si el rango actual terminó antes de la fecha de negocio (America/Bogota) o el rango objetivo termina antes de esa fecha.
3. **Impactos** (solo ítems que cambian; los `CANCELLED` se ignoran):
   - `BUDGET_IMPACT_PENDING`: el presupuesto tiene impactos `ACTIVE` (cuota pendiente cuya fecha podría cambiar de período).
   - `BUDGET_IMPACT_OUT_OF_RANGE`: el presupuesto tiene impactos `PAID` y la deuda tiene pagos `ACTIVE` (o gastos `ACTIVE` generados de esos pagos, `expenses.source_debt_payment_id`) fechados DENTRO del rango actual pero FUERA del rango objetivo. `budget_impacts.expense_id` es el gasto de ORIGEN de la deuda (fecha de compra), no un pago, por eso no se usa como criterio; no existe enlace impacto-pago individual (el pago se aplica a los impactos de la deuda por orden de período), así que se usan las fechas de los pagos de la deuda. Evidencia (copia del respaldo de producción 2026-12-11): diciembre 2026 tiene 4 impactos `PAID` de las deudas 6, 7, 13 y 14 con pagos el 2026-12-01 y 2026-12-03 ⇒ dentro de 12-01..12-14 ⇒ `ADAPT`.
4. **Solapes** — `BUDGET_PERIOD_OVERLAP`: el estado final de TODOS los presupuestos (adaptados en su objetivo, el resto como están) no debe solaparse; se marca el ítem que se movería.
5. **Orden** — `BUDGET_ADAPTATION_ORDER_UNSATISFIABLE`: el trigger V34 es por fila y no diferible; se elige, por fecha de inicio objetivo ascendente, un ítem cuyo objetivo no solape el estado vigente de los demás, y se repite. Cuenta 1: diciembre, 2027-01, 2027-02, … Hacia atrás (rangos que se desplazan más tarde) el orden resulta descendente. Si no hay orden posible (p. ej. intercambio), el ítem se bloquea.
6. El estado del presupuesto (`ACTIVE/CLOSED/ARCHIVED`) se conserva y no impide adaptar.

## Escritura y auditoría

- Solo `period_type`, `period_start`, `period_end`, `updated_at`, `updated_by` de `budgets` (UPDATE JDBC acotado). Registro en `budget_period_adaptations` (V35, `UNIQUE (account_id, plan_hash)`).
- Auditoría: `BUDGET_PERIOD_ADAPTED` por presupuesto (aggregate `BUDGET`, estado previo/nuevo con `periodType/periodStart/periodEnd/status`, metadatos `planHash`, `businessDate`, `year`, `month`) y `BUDGET_PERIOD_ADAPTATION_APPLIED` (aggregate `BUDGET_PERIOD_ADAPTATION`, `planHash`, `adaptedCount`, `businessDate`). El replay no audita.
- Concurrencia: el `PUT /budgets/{y}/{m}` escribe ahora solo las columnas que cambia (`@DynamicUpdate`), de modo que nunca revierte un rango adaptado; un PUT previo al apply invalida el hash (`updated_at`).

## Orden de bloqueos y carreras con impactos/pagos

Orden global de bloqueos para escritores de presupuestos/impactos/pagos de una cuenta: (1) fila de la cuenta, (2) filas de `budgets` por id, (3) advisory lock de V34, (4) el resto (deudas, impactos, pagos).
- `apply`: cuenta `FOR NO KEY UPDATE` -> presupuestos `FOR UPDATE` -> advisory lock; recién entonces recalcula el plan (impactos, pagos incluidos), es decir, la validación se hace bajo los locks, justo antes de escribir.
- Escritores de impactos y pagos toman primero la cuenta `FOR SHARE` (compartido entre ellos, no se serializan entre sí): `BudgetManagementUseCase.createImpactsForInstallmentDebt/applyDebtPaymentToImpacts/revertDebtPaymentFromImpacts/cancelActiveImpactsForDebt` y todo flujo que bloquea la fila de la deuda (`DebtRepositoryPort.findByAccountIdAndIdForUpdate`: registrar, ajustar, cancelar y reclasificar pagos, conciliación, movimientos de capital, cancelación de deuda). `FOR SHARE` es exclusivo respecto del `FOR NO KEY UPDATE` del apply: o el escritor termina antes (el apply ve su impacto/pago y bloquea o su hash queda obsoleto) o empieza después (usa los rangos nuevos).
- Un plan que pasa a tener un ítem BLOCKED cambia de hash (los BLOCKED no están en él): el apply responde 409 `BUDGET_ADAPTATION_PLAN_STALE` y un nuevo preview muestra el bloqueo.
- Deadlock/serialización recuperable (40P01/40001/55P03) durante el apply = 409 `BUDGET_ADAPTATION_PLAN_STALE`, sin escrituras.
- Residual: un escritor que ya hubiera tomado el advisory lock de V34 (alta de presupuesto) y después tome la cuenta `FOR SHARE` podría formar un ciclo con un apply; los flujos de impactos toman la cuenta antes de cualquier alta de presupuesto, y un ciclo lo resuelve Postgres abortando una transacción (el apply responde 409). Editar directamente la fecha de un gasto ya generado por un pago no toma estos locks.

## Interacción con `PUT /period-config`

Si la cuenta tiene adaptaciones aplicadas (`budget_period_adaptations`) un `PUT /period-config` se rechaza con **422 `PERIOD_CONFIG_CONFLICTS_WITH_ADAPTED_BUDGETS`** (`{code,message}`, sin escrituras ni auditoría) cuando, para algún presupuesto aún existente que figure en alguna adaptación aplicada, el resolver operativo de la configuración RESULTANTE (vigencias iniciadas + la solicitada; la pendiente anterior se descarta porque el PUT la reemplaza) daría un tipo o rango distinto del guardado. Cubre reemplazar o revertir la vigencia pendiente adaptada y cualquier vigencia que alcance una etiqueta adaptada; una vigencia posterior a todas las etiquetas adaptadas (una vez iniciada la vigente) sigue permitida. El PUT idéntico (mismo contenido) sigue devolviendo 200 antes de esta validación. Sin adaptaciones aplicadas el comportamiento de EF-07 no cambia. Para cambiar la configuración tras adaptar: no hay camino directo; se requiere un nuevo plan de adaptación contra una configuración nueva (fuera de este alcance: corrección hacia adelante, ver `COR-04/ROLLBACK_COR04B.md`).

## Uso previsto (cuenta 1)

1. `PUT /period-config {cycleStartDay:15, effectiveYear:2027, effectiveMonth:1}` (hasta el 2026-12-14).
2. `GET /preview`: esperado 1 `ADAPT` diciembre (1–31 → 1–14), 20 `ADAPT` (2027-01 = 12-15..01-14 … 2028-08 = 07-15..08-14) y 35 `NO_CHANGE`.
3. `POST /apply {planHash}` con el hash recibido. Rollback: corrección hacia adelante (nuevo plan), no hay deshacer.
