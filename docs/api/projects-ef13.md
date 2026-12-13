# EF-13 — Proyectos

Implementación inicial sobre Flyway V53. Base `/api/v1/accounts/{accountId}`.

| Método | Ruta | Función |
|---|---|---|
| POST/GET | `/projects` | Crear/listar proyectos; creación idempotente |
| GET | `/projects/{projectId}` | Detalle con resumen económico |
| POST | `/projects/{projectId}/stages` | Crear etapa opcional |
| POST | `/projects/{projectId}/budget-lines` | Agregar línea presupuestaria e historial inicial |
| POST | `/projects/{projectId}/expense-allocations` | Asignar parcialmente un gasto existente |
| POST | `/projects/{projectId}/commitments` | Registrar compromiso no contable |
| POST | `/projects/{projectId}/commitments/{commitmentId}/realize` | Realizar compromiso contra gasto existente |
| POST | `/projects/{projectId}/financing-plans` | Vincular fondos EF-10 o deudas existentes |
| POST | `/projects/{projectId}/asset-links` | Vincular activo EF-12 sin capitalización |
| POST | `/projects/{projectId}/close` / `reopen` | Cierre/reapertura auditados |
| GET | `/projects/{projectId}/summary` | Presupuesto, costo económico, pagos, compromisos y saldo |

Las asignaciones se bloquean por gasto (`FOR UPDATE`) y su suma activa no puede superar el costo económico. Los compromisos realizados dejan de sumar como compromiso; el gasto asignado cuenta una sola vez. Las amortizaciones de deuda no se agregan a ejecución. La financiación y los vínculos a fondos/activos no generan asientos, liquidez, patrimonio ni capitalización.

Escrituras: cuenta activa, administrador o titular del proyecto individual, `AccountWriteLock`, clave idempotente, auditoría y límites de cuenta. Lecturas: miembros activos. El E2E completo queda reservado para CI.
