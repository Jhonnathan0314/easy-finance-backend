# Easy Finance Backend

Backend colaborativo de finanzas personales y del hogar: cuentas con participantes y roles, gastos, ingresos, deudas, presupuestos, tarjetas, activos, fondos, proyectos, cuentas por cobrar, flujos de caja, analíticas, importaciones/exportaciones y auditoría. Moneda: COP.

## Stack

Java 21, Spring Boot 4.0.6 (Spring MVC, Spring Data JPA, Spring Security con JWT), PostgreSQL 17, Flyway, Bean Validation, Actuator, springdoc-openapi, JUnit 5, Mockito, AssertJ y Testcontainers. Build con Maven.

## Arquitectura

- Monolito modular bajo `com.easyfinance` (un paquete por módulo: `accounts`, `expenses`, `debts`, `budgets`, `income`, `periods`, `cards`, `assets`, `funds`, `projects`, `receivables`, `analytics`, `imports`, `exports`, etc.).
- Arquitectura hexagonal: `domain` sin Spring, `application` (casos de uso y puertos), `infrastructure` (JPA/JDBC) y `entrypoint/rest`.
- Seguridad limitada a la cuenta: toda operación valida la membresía activa y el rol dentro de la cuenta.
- Esquema versionado con Flyway (`src/main/resources/db/migration`, V1 a V69).
- Auditoría técnica y funcional (`audit_events`).

## Perfiles

- `local`: perfil por defecto para desarrollo.
- `test`: pruebas automatizadas.
- `prod`: valores orientados a producción; falla al arrancar si `JWT_SECRET` falta o usa el valor de desarrollo.

## Variables de entorno principales

Parte de `.env.example`. Docker Compose lee `.env` (ignorado por git; nunca se versionan secretos).

| Variable | Por defecto | Descripción |
| --- | --- | --- |
| `SERVER_PORT` | `8080` | Puerto HTTP |
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | `jdbc:postgresql://localhost:5432/easy_finance` / `easy_finance` / `easy_finance` | Conexión a PostgreSQL |
| `JWT_SECRET` | solo desarrollo | Secreto HMAC del JWT; obligatorio y validado en `prod` |
| `JWT_ISSUER` / `JWT_EXPIRATION` | `easy-finance` / `PT1H` | Emisor y vigencia del token de acceso |
| `REFRESH_TOKEN_EXPIRATION` / `REFRESH_TOKEN_COOKIE_SECURE` | `P30D` / `true` | Refresh token en cookie httpOnly |
| `CORS_ALLOWED_ORIGINS` | ver `application.yml` | Orígenes permitidos (y `CORS_*` relacionadas) |
| `EXPENSE_IMPORT_MAX_FILE_SIZE`, `EXPENSE_IMPORT_MAX_ROWS`, `IMPORT_BATCH_TTL` | `5MB`, `1500`, `PT24H` | Límites de importación |
| `EASYFINANCE_BACKUP_ENABLED` | `false` | Habilita el respaldo completo (solo `SUPER_ADMIN`) |

La lista completa está en `src/main/resources/application*.yml`.

## Ejecución local

```bash
docker compose up -d postgres      # solo la base de datos
mvn spring-boot:run                # perfil local
curl http://localhost:8080/actuator/health
```

Swagger UI: `http://localhost:8080/swagger-ui.html` (público en `local`; en producción debe protegerse o deshabilitarse con `SPRINGDOC_SWAGGER_UI_ENABLED=false` y `SPRINGDOC_API_DOCS_ENABLED=false`).

Para levantar todo el sistema (postgres, backend, frontend, MCP y worker de Gmail) basta `docker compose up -d` desde esta carpeta. Modos local/producción, variables, CORS, verificación y operación: [docs/DESPLIEGUE.md](docs/DESPLIEGUE.md).

## Build y pruebas

```bash
mvn clean package          # construye el JAR
mvn test                   # unitarias y de slice; la prueba de contexto con Testcontainers se omite sin Docker
mvn verify -Pci            # integración estricta con Testcontainers; requiere Docker y es la puerta de calidad
```

Detalles en [docs/testing/test-environment.md](docs/testing/test-environment.md) y [docs/testing/testing-strategy.md](docs/testing/testing-strategy.md).

## Mapa de documentación

Índice completo: [docs/README.md](docs/README.md).

| Tema | Documento |
| --- | --- |
| Funcional (módulos, reglas, períodos) | [docs/FUNCIONAL.md](docs/FUNCIONAL.md) |
| Arquitectura | [docs/architecture/overview.md](docs/architecture/overview.md), [backend-architecture.md](docs/architecture/backend-architecture.md) |
| Seguridad | [docs/security/security-model.md](docs/security/security-model.md) |
| API (referencia y contratos por módulo) | [docs/api/endpoints.md](docs/api/endpoints.md), [docs/api/rest-api-guidelines.md](docs/api/rest-api-guidelines.md) |
| Base de datos | [docs/database/data-model.md](docs/database/data-model.md), [migration-recovery.md](docs/database/migration-recovery.md) |
| Despliegue y operación | [docs/DESPLIEGUE.md](docs/DESPLIEGUE.md) |
| Respaldo completo | [docs/RESPALDO_COMPLETO.md](docs/RESPALDO_COMPLETO.md) |
| Pendientes | [docs/PENDIENTES.md](docs/PENDIENTES.md) |
| Frontend (repo hermano) | [../easy-finance-frontend](../easy-finance-frontend) y su carpeta `docs/` |
| Asistente MCP (repo hermano) | [../easy-finance-mcp](../easy-finance-mcp) y [docs/ASISTENTE_FINANCIERO.md](../easy-finance-mcp/docs/ASISTENTE_FINANCIERO.md) |
