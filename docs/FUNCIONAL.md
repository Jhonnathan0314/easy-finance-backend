# Easy Finance: contexto funcional

Documento de entrada para entender **qué hace** el sistema. Sintetiza y enlaza los documentos de detalle; ante cualquier discrepancia prevalecen el código y las migraciones Flyway (V1 a V69). Moneda única: COP. Fecha de negocio: zona `America/Bogota`.

## 1. Propósito

Easy Finance permite a una persona, pareja u hogar llevar sus finanzas de forma colaborativa: registrar gastos e ingresos, controlar deudas y tarjetas, planear con presupuestos mensuales/anuales, conocer su patrimonio y proyectar la liquidez. Cada dato pertenece a una **cuenta** compartida por varios participantes.

## 2. Identidad, cuentas y roles

- Un `User` (credenciales) tiene exactamente un `Participant` (actor financiero). Un participante puede pertenecer a varias cuentas.
- Toda entidad financiera pertenece a una sola cuenta; nadie lee ni escribe datos de una cuenta sin membresía activa (un no miembro recibe 404, sin filtraciones entre cuentas).
- Roles globales: `SUPER_ADMIN`, `USER`. Roles de cuenta: `ACCOUNT_ADMIN`, `ACCOUNT_MEMBER`. Lectura: cualquier miembro activo; configuración y operaciones sensibles: administrador. Una cuenta archivada es de solo lectura.
- Autenticación: JWT de acceso (1 h) más refresh token rotativo en cookie httpOnly; `/auth/register`, `/login`, `/refresh`, `/logout`, `/me` (GET y PUT para el nombre).
- Detalle: [business-rules](domain/business-rules.md), [security-model](security/security-model.md).

## 3. Módulos

| Módulo | Qué cubre | Referencia |
| --- | --- | --- |
| Catálogos | Categorías y medios de pago por cuenta | [business-rules](domain/business-rules.md) |
| Gastos | Simples (pagados) y en cuotas (generan deuda y planes de presupuesto); cierre de tarjeta de crédito; cobertura con fondos | [business-rules](domain/business-rules.md), [installment-financial-state](domain/installment-financial-state.md) |
| Ingresos | Ingresos con período financiero asignable, anulación y duplicado | [income-period-ciclos01-f1](api/income-period-ciclos01-f1.md) |
| Deudas | Cuotas, manuales e `INTEREST_ONLY`; pagos con capital/interés, ajustes, movimientos de capital y proyección de intereses | [debt-budget-rules](domain/debt-budget-rules.md), [interest-only-debts](domain/interest-only-debts.md), [conciliación pago-gasto](domain/debt-payment-expense-reconciliation.md) |
| Presupuestos | Mensuales, anuales, subpresupuestos manuales y derivados de deuda, duplicación y adaptación de rango | [debt-budget-rules](domain/debt-budget-rules.md), [COR-04B](api/budget-period-adaptation-cor04b.md) |
| Períodos | Configuración de ciclos financieros y resolución de períodos | [EF-07](api/period-config-ef07.md) |
| Cuentas por cobrar | Préstamos y créditos a terceros | [EF-06](api/receivables-ef06.md) |
| Liquidez | Cuentas financieras, saldos, transferencias y conciliación bancaria | [EF-08](api/liquidity-ef08.md) |
| Flujos financieros | Consumo, flujo de caja y variación del patrimonio financiero (vista única `v_financial_events`) | [EF-09](api/financial-flows-ef09.md) |
| Fondos | Provisiones y fondos con movimientos | [EF-10](api/funds-ef10.md) |
| Tarjetas | Tarjetas de crédito, cortes, liquidaciones y vista de liquidez | [EF-11](api/cards-ef11.md) |
| Activos | Activos, valoraciones, propiedad, deudas vinculadas, capitalizaciones, ventas y patrimonio neto | [EF-12](api/assets-ef12.md) |
| Proyectos | Proyectos y su ejecución | [EF-13](api/projects-ef13.md) |
| Analíticas | Resumen mensual, flujo de caja, desgloses por categoría/medio de pago, presupuesto vs. gasto, analítica de deudas, cambios de patrimonio | [endpoints](api/endpoints.md) |
| Alertas y recurrencias | Alertas, reglas de recurrencia, ocurrencias y preferencias | código: paquete `alerts` |
| Pronósticos | Proyecciones por cuenta (`/forecasts`) | código: paquete `forecasts` |
| Importaciones | Excel de gastos (vista previa y confirmación por lote) y carga directa de ingresos, categorías, medios de pago, presupuestos anuales y deudas manuales | [endpoints](api/endpoints.md) |
| Exportaciones | Informe financiero por cuenta (`/exports/financial-report`) | código: `exports/report` |
| Respaldo completo | ZIP con `pg_dump` de toda la base, solo `SUPER_ADMIN` y con la función habilitada | [RESPALDO_COMPLETO](RESPALDO_COMPLETO.md) |
| Nota personal | Nota por usuario (`/personal-note`) | código: paquete `notes` |
| Auditoría | Eventos funcionales consultables por cuenta (`/audit-events`) | [audit-strategy](audit/audit-strategy.md) |

Fuera de alcance: deudas mutuas entre participantes y otras monedas. Las metas de ahorro se eliminaron (V69).

## 4. Reglas de negocio clave

- Los importes se manejan como `Money` (COP); las operaciones críticas son transaccionales.
- Un gasto simple cuenta en el flujo de caja cuando está pagado. Un gasto en cuotas crea una deuda y un impacto de presupuesto por cada cuota; el pago de una cuota reduce el saldo de capital y marca la deuda `PAID` al saldarla.
- Un pago de deuda puede generar su gasto asociado. El flujo de caja nunca cuenta dos veces: el gasto ligado a un pago se excluye del flujo simple, aunque las vistas conceptuales de gasto sí lo incluyen.
- Pago de cuota con costo financiero implícito: solo la parte de capital reduce el saldo; el interés se registra aparte.
- Un subpresupuesto puede ser `MANUAL` o `DEBT_DERIVED`; los derivados los generan y actualizan las deudas, no se editan a mano.
- Las escrituras de EF-06 a EF-13 exigen `idempotencyKey` (8 a 100 caracteres): mismo contenido responde 200 con `replayed=true`; distinto contenido, 409 `IDEMPOTENCY_KEY_CONFLICT`. Las operaciones de ciclo uniforme exigen la cabecera `Idempotency-Key`.
- El valor de un activo es la última valoración activa vigente multiplicada por el porcentaje de propiedad; las mejoras nunca elevan el valor comercial ([EF-12](api/assets-ef12.md)).
- Auditoría: los cambios sensibles (períodos, asignaciones de ingresos, adaptación de presupuestos, tratamiento de pagos) emiten eventos funcionales.

## 5. Períodos financieros

- **Período efectivo.** Cada fecha pertenece a una etiqueta `(año, mes)` = mes en que cierra el período. Con día de inicio `S` (1 a 28), el período de la etiqueta `L` va del día `S` del mes anterior al día previo a `S` de `L`; `S = 1` equivale al mes calendario. Tipos: `CALENDAR_MONTH` (histórico y valor por defecto en analíticas) y `FINANCIAL_CYCLE` (configuración operativa de la cuenta); `RETROSPECTIVE_CYCLE` sirve para consultar con un día de inicio dado.
- **Vigencias.** Un cambio de `S` es una vigencia futura `(cycleStartDay, effectiveYear, effectiveMonth)`; el período previo al cambio es de transición (corto o largo). Los presupuestos guardan un snapshot inmutable `periodType/periodStart/periodEnd` y la ejecución se mide con él ([EF-07](api/period-config-ef07.md)).
- **Adaptación de presupuestos existentes** a la configuración operativa: vista previa con `planHash` y aplicación en una transacción; no hay deshacer, se corrige hacia adelante ([COR-04B](api/budget-period-adaptation-cor04b.md)).
- **Ciclo uniforme (CICLOS-01 F2).** `PUT /period-config` con `cycleStartDay` y `previewHash` (de `GET /period-config/preview?day=`), sin vigencia, aplica un día de inicio uniforme a todo el histórico (presupuestos, impactos y subplanes derivados) y es idempotente. Se revierte con exactitud con el script de auditoría ([RESTAURACION_EXACTA_AUDITORIA](ciclos-01/RESTAURACION_EXACTA_AUDITORIA.md)).
- **Ingresos y período asignado (CICLOS-01 F1).** `incomeDate` es la fecha real de recepción y nunca cambia. El período efectivo es la asignación explícita, si existe; si no, el **mes siguiente al de recepción** (octubre da noviembre; diciembre, enero del año siguiente), sin importar el día (`IncomePeriodRule`). Se asigna individualmente (`PATCH .../period`) o por lote (`POST .../period-assignments`, 1 a 200 ingresos, todo o nada). Los listados y el resumen mensual aceptan `basis=ASSIGNED|RECEIVED`; el saldo neto de caja siempre usa la fecha recibida ([F1](api/income-period-ciclos01-f1.md)).
- **Presupuestos mensuales y anuales.** Un presupuesto por etiqueta, sin solapes (lo impide un disparador de base de datos). El anual crea los 12 mensuales de una vez (`POST /budgets/annual`) y un mes puede duplicarse (`POST /budgets/{año}/{mes}/duplicate`).
- Pendientes del bloque (EF-18, RETROSPECTIVE_CYCLE): [PENDIENTES](PENDIENTES.md).

## 6. Funcionamiento general

1. El usuario se registra, inicia sesión y crea una cuenta o recibe acceso a una.
2. Define catálogos, presupuesto y, si aplica, el día de inicio del ciclo.
3. Registra gastos e ingresos (a mano o por Excel); las compras en cuotas y las deudas alimentan los presupuestos.
4. Registra pagos, transferencias y conciliaciones; tarjetas, fondos, activos y cuentas por cobrar completan la posición financiera.
5. Consulta analíticas, patrimonio, alertas y pronósticos, y exporta informes. El administrador del sistema puede generar un respaldo completo.

Los administradores de la cuenta aclaran, registran o descartan los gastos e ingresos que el MCP dejó pendientes desde Acciones rápidas («Gastos e ingresos por confirmar»); la cola, las reglas y los límites siguen siendo del MCP.

Clientes: la interfaz web (`../easy-finance-frontend`) y el asistente por MCP (`../easy-finance-mcp`) consumen esta misma API.
