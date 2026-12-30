# Documentación de Easy Finance Backend

Índice único. Punto de entrada general: [README del repositorio](../README.md). Ante discrepancias prevalecen el código y las migraciones Flyway.

## Visión general

- [FUNCIONAL.md](FUNCIONAL.md): propósito, módulos, reglas de negocio y períodos financieros.
- [PENDIENTES.md](PENDIENTES.md): trabajo pendiente consolidado.

## Despliegue y operación

- [DESPLIEGUE.md](DESPLIEGUE.md): compose de 5 servicios, modos local/producción, variables, verificación y operación.
- [RESPALDO_COMPLETO.md](RESPALDO_COMPLETO.md): respaldo completo de `SUPER_ADMIN`, restauración aislada.
- [database/migration-recovery.md](database/migration-recovery.md): recuperación ante fallos de migraciones.
- [release/staging-deploy.md](release/staging-deploy.md), [release/qa-checklist.md](release/qa-checklist.md), [release/smoke-tests.md](release/smoke-tests.md): despliegue en staging, lista de QA y pruebas de humo.

## Arquitectura

- [architecture/overview.md](architecture/overview.md), [architecture/backend-architecture.md](architecture/backend-architecture.md)
- ADR: [0001 estilo](architecture/adr/0001-architecture-style.md), [0002 Spring MVC](architecture/adr/0002-spring-mvc-over-webflux.md), [0003 PostgreSQL y JPA](architecture/adr/0003-postgresql-jpa-persistence.md), [0004 identidad y roles](architecture/adr/0004-identity-participant-account-roles.md)

## Dominio

- [domain/domain-model.md](domain/domain-model.md), [domain/business-rules.md](domain/business-rules.md), [domain/debt-budget-rules.md](domain/debt-budget-rules.md)
- [domain/interest-only-debts.md](domain/interest-only-debts.md), [domain/installment-financial-state.md](domain/installment-financial-state.md), [domain/debt-payment-expense-reconciliation.md](domain/debt-payment-expense-reconciliation.md)

## Períodos y ciclos (CICLOS-01)

- [ciclos-01/RESTAURACION_EXACTA_AUDITORIA.md](ciclos-01/RESTAURACION_EXACTA_AUDITORIA.md) y el script [restore_period_config_from_audit.sql](ciclos-01/restore_period_config_from_audit.sql)

## API

- [api/endpoints.md](api/endpoints.md): referencia de endpoints base (Auth a Importaciones de gastos).
- [api/rest-api-guidelines.md](api/rest-api-guidelines.md): convenciones REST.
- Contratos por módulo: [EF-06 cuentas por cobrar](api/receivables-ef06.md), [EF-07 períodos](api/period-config-ef07.md), [EF-08 liquidez](api/liquidity-ef08.md), [EF-09 flujos](api/financial-flows-ef09.md), [EF-10 fondos](api/funds-ef10.md), [EF-11 tarjetas](api/cards-ef11.md), [EF-12 activos](api/assets-ef12.md), [EF-13 proyectos](api/projects-ef13.md), [COR-04B adaptación de presupuestos](api/budget-period-adaptation-cor04b.md), [CICLOS-01 F1 ingresos](api/income-period-ciclos01-f1.md)
- Fuente viva: Swagger (`/swagger-ui.html`) y `/v3/api-docs`.

## Datos, seguridad y auditoría

- [database/data-model.md](database/data-model.md)
- [security/security-model.md](security/security-model.md)
- [audit/audit-strategy.md](audit/audit-strategy.md)

## Pruebas

- [testing/test-environment.md](testing/test-environment.md), [testing/testing-strategy.md](testing/testing-strategy.md)

## Históricos

Planes de [implementation/](implementation/) (hoja de ruta del MVP, refresh token, perfil, importación de deudas, división capital/interés, modo oscuro y requisitos pendientes de EF-02). Se conservan como registro de decisiones y **no** reflejan el estado actual.

## Repos hermanos

- Frontend: `../easy-finance-frontend/docs` (contratos para el cliente, guía Angular).
- Asistente MCP: `../easy-finance-mcp/docs/ASISTENTE_FINANCIERO.md`.
