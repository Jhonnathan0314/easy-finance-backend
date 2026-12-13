# EF-13 — Proyectos

Implementación sobre Flyway V53–V54. Base `/api/v1/accounts/{accountId}`.

| Método | Ruta | Función |
|---|---|---|
| POST/GET | `/projects` | Crear/listar proyectos; creación idempotente |
| GET | `/projects/{projectId}` | Detalle con resumen económico |
| POST | `/projects/{projectId}/stages` | Crear etapa opcional |
| POST | `/projects/{projectId}/budget-lines` | Agregar línea presupuestaria e historial inicial |
| POST | `/projects/{projectId}/budget-lines/{lineId}/revisions` | Modificar importe con revisión inmutable |
| POST | `/projects/{projectId}/expense-allocations` | Asignar parcialmente un gasto existente |
| POST | `/projects/{projectId}/commitments` | Registrar compromiso no contable |
| POST | `/projects/{projectId}/commitments/{commitmentId}/realize` | Realizar parcialmente contra gasto existente; requiere `amount` e `idempotencyKey`, enlazando asignación en la misma transacción |
| POST | `/projects/{projectId}/financing-plans` | Vincular fondos EF-10 o deudas existentes |
| POST | `/projects/{projectId}/asset-links` | Vincular activo EF-12 sin capitalización |
| POST | `/projects/{projectId}/close` / `reopen` | Cierre/reapertura auditados |
| GET | `/projects/{projectId}/summary` | Presupuesto, costo económico, pagos, compromisos y saldo |

Las asignaciones se bloquean por gasto (`FOR UPDATE`) y su suma activa no puede superar el costo económico. Las etapas y líneas se validan dentro del proyecto. Los compromisos mantienen `realizedAmount` y saldo pendiente; cada realización crea su asignación vinculada atómicamente. Los compromisos realizados dejan de sumar como compromiso; el gasto asignado cuenta una sola vez. Las amortizaciones de deuda no se agregan a ejecución: las compras a cuotas exponen `capitalPaid` y `capitalPending` desde la deuda asociada. Las reservas `FUND` se acumulan bajo bloqueo del fondo y no pueden superar su saldo EF-10. La financiación y los vínculos a fondos/activos no generan asientos, liquidez, patrimonio ni capitalización.

Toda clave idempotente compara el hash de contenido: replay del mismo contenido devuelve la representación existente; contenido distinto devuelve `409 IDEMPOTENCY_KEY_REUSED`. Las reconciliaciones posteriores de gastos asignados quedan bloqueadas con `RECORD_REFERENCED_BY_PROJECT`. Las revisiones presupuestarias son append-only y un trigger impide update/delete.

Escrituras: cuenta activa, administrador o titular del proyecto individual, `AccountWriteLock`, clave idempotente, auditoría y límites de cuenta. Lecturas: miembros activos. El frontend ya refleja el resumen y expone métodos DTO para revisiones, compromisos y realizaciones parciales; siguen omitidos en UI los editores detallados de etapas/líneas/compromisos, desviaciones por etapa/categoría/período y el detalle verificable de financiación/activos. El E2E completo queda reservado para CI.
