# Pendientes (lista única)

Estado a 2026-12-30. Cada punto es independiente; ninguno se corrigió en la reorganización del proyecto. Las limitaciones aceptadas están al final.

## Incidencias del backend (sin corregir)
| Incidencia | Efecto |
|---|---|
| `GET /card-accounts` | Responde 500 |
| `POST /projects` con estado inválido | Responde 500 (debería ser 422) |
| `recurrence_rules_state` | `NullPointerException` |
| `recurrence-occurrences` confirm sin `Idempotency-Key` | Responde 500 (debería ser 4xx) |
| EF-18: el refresco de recurrencias `CYCLE` no lee `day_spec` (`AlertUseCase.refreshInternal`) | `CYCLE_START`, `CYCLE_END` y `DAY_n` dan la misma fecha. Preexistente a CICLOS-01 F2 |

## Funcionales y de datos
- **Frontend:** PR #59 abierto (contraste AA del botón de advertencia y enlaces de creación en verde); falta tu revisión y fusión.
- **Validación visual** pendiente: Dashboard, Fondos y Acciones rápidas.
- **Documentación del frontend desfasada:** `docs/api/openapi.json` cubre ~59 rutas (faltan receivables, fondos, activos, proyectos, tarjetas, flujos, exportaciones, auditoría, períodos, refresh); `angular-architecture.md` y `api-overview`/`auth-flow`/`business/*` sin verificar contra el código.
- **Documentación del backend:** `docs/api/period-config-ef07.md` no describe el modo de ciclo uniforme de `PUT /period-config` (`previewHash`, `Idempotency-Key`) ni `GET /period-config/preview`; faltan documentos propios de `alerts`, `forecasts`, `notes` y `exports/report`; `docs/api/endpoints.md` y varios de `domain/` siguen en inglés y describen el MVP; `assets-ef12.md` y `receivables-ef06.md` citan diseños externos no versionados.
- **Auditoría e idempotencia generales:** los pagos de deuda no emiten eventos de auditoría ni usan clave de idempotencia (D8). Unificar quién puede tocar la cuenta financiera de quién entre gastos, transferencias, deudas y cuentas por cobrar.
- **Conciliaciones históricas** no autorizadas: pagos y gastos de hipoteca antiguos, deudas derivadas con impacto presupuestal, diferencias históricas de participante/medio de pago, pagos de libranza (siguen como `CASH_OUTFLOW`; reclasificar por el PATCH auditado, nunca con ids fijos en código o migraciones).
- **COR-05 (saldos de apertura):** requisito para que `totalNetWorth` no sea nulo en producción; mientras tanto se usa `netWorthExcludingLiquidity`.

## Seguridad y operación (MCP y despliegue)
- **Notificaciones de Cowork: sin validar.** Los textos de las tareas (resumen 8:00 a. m. y recordatorio horario) existen, pero no se ha probado en la aplicación que corran con el conector local, que respeten America/Bogota, que lleguen al celular ni que una ejecución «sin novedades» no avise. Ver `../easy-finance-mcp/docs/ASISTENTE_FINANCIERO.md`.
- **Autorización de la automatización:** vence el 2027-01-28; renovar con `efmcp auto-enable --days 30` (PIN). Revisar la semana de operación en `live` y los límites temporales (5 gastos / 3 ingresos al día).
- **Equipo:** la automatización exige Mac despierto, Docker Desktop iniciado con la sesión y las tareas de Cowork con Claude Desktop abierto; sin ello se detiene sin avisar.
- **Aclaración de pendientes** desde Easy Finance (administradores de la cuenta, sin PIN); la página `/auto` con PIN queda como alternativa local. Sin acceso remoto no hay ruta desde fuera del equipo donde corre Docker.
- **Secretos por defecto en el compose** (`JWT_SECRET`, `POSTGRES_PASSWORD`): válidos solo para uso local; fijarlos en `.env` en cualquier entorno expuesto.
- **Prueba `AlertRecurrenceIT.cardBudgetProjectFundAndGoalConnectorsAreGeneratedOnce` dependiente de la fecha:** falló en CI el 2026-12-31 (00:07 en Bogotá, un día antes de fin de año); hipótesis sin verificar: usa `hoy + 1 día` para el presupuesto y el conector evalúa el período actual, por lo que falla cuando `hoy + 1` cae en el mes siguiente. Debería pasar desde el 2027-01-01.
- **Código sin uso del MCP** (limpiar junto con el próximo cambio que lo justifique): `verify.subject_path`, `verify.collection_of`, `Settings.auto_port/auto_host`, `poll_minutes` de la configuración.
- **Decisiones permanentes:** el acceso remoto, la escritura sensible, el respaldo completo y el rol SUPER_ADMIN permanecen deshabilitados salvo orden expresa.

## Limitaciones conocidas y aceptadas
- Privacidad de fondos: para quien no es administrador ni propietario, los fondos individuales ajenos solo aparecen agregados; con un único fondo ajeno su saldo puede inferirse.
- Una violación del trigger de respaldo de saldo de fondos (inalcanzable por la API) se vería como 500.
- Los fondos no alteran presupuestos ni analíticas.
- Activos: no hay amortización ni depreciación (el valor es declarado); `otherLiabilities` no está modelado.
