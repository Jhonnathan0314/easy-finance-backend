# EF-06 — API de cuentas por cobrar (referencia para frontend)

> Fuente viva: `/v3/api-docs` (etiqueta *Receivables (EF-06)*), protegida por `ReceivablesOpenApiContractIT` y `src/test/resources/receivables/openapi-contract.json`. Diseño: `EF-06/DISENO_EF06_V2.md`.

## Convenciones
- **Idempotencia**: toda escritura de dominio (excepto PATCH) lleva `idempotencyKey` (8–100 car.) en el body. Mismo key + mismo contenido → `200` con `replayed=true`; mismo key + distinto contenido → `409 IDEMPOTENCY_KEY_CONFLICT`. Un error libera la clave (se puede reintentar con la misma).
- **Estados HTTP**: 201 creación, 200 replay/consulta/acciones, 400 `VALIDATION_ERROR`/`MALFORMED_JSON`, 401, 403, 404, 409 (conflictos), 422 (reglas de negocio). Cuerpo de error: `{code, message, …}`.
- **Fechas parciales**: `{date, datePrecision}` con `EXACT|MONTH|YEAR|UNKNOWN`. MONTH→día 1, YEAR→1 ene (se normaliza). UNKNOWN→`date` null. No se aceptan fechas futuras (America/Bogota).
- **Efecto en caja** (`cashEffect`): obligatorio en DISBURSEMENT/COLLECTION. `CASH_OUTFLOW`/`CASH_INFLOW` exigen fecha EXACT + `paymentMethodId` + `participantId`. `NONE` exige `cashNoneReason` (`ALREADY_RECORDED_ELSEWHERE` [referencia explícita obligatoria, ver abajo], `NON_CASH` [justificación en `notes` ≥5], `HISTORICAL_PRE_REGISTRATION`). OPENING_BALANCE: siempre NONE, sin motivo. **Advertir en UI**: el efecto en caja queda registrado pero NO entra aún en flujo de caja/resúmenes generales (`cashIncludedInGeneralCashflow=false`). NONE no es "dato desconocido".
- `previewHash` opcional en register/replace: si no coincide con el estado actual → `409 RECEIVABLE_PREVIEW_STALE` (volver a previsualizar). No sustituye autorización; las reglas se reevalúan siempre.
- `warnings`: `CHRONOLOGY_INCONCLUSIVE` (fechas parciales/desconocidas impiden verificar cronología; no bloquea).

## Referencia de `ALREADY_RECORDED_ELSEWHERE`
Solo con `cashEffect=NONE` + `cashNoneReason=ALREADY_RECORDED_ELSEWHERE`; en cualquier otro caso la referencia se rechaza (`CASH_REFERENCE_NOT_ALLOWED`).
- `cashReferenceKind=EF_EXPENSE|EF_INCOME` + `cashReferenceId` (id de un gasto/ingreso de **la misma cuenta**; se verifica que exista, `CASH_REFERENCE_NOT_FOUND`; no hay conciliación automática ni FK). Sin `cashReferenceText`.
- `cashReferenceKind=EXTERNAL_DOCUMENT` + `cashReferenceText` (5–200 caracteres, descriptivo; **no se verifica**). Sin `cashReferenceId`.
- Sin referencia: `CASH_REFERENCE_REQUIRED`; forma inválida: `CASH_REFERENCE_INVALID`. La justificación libre va en `notes`. La UI debe presentar la referencia como “declarada”, no como verificada, cuando es externa.
- `MovementView` devuelve `cashReferenceKind/Id/Text`.

## Endpoints
| Método y ruta | Body (resumen) | Resp. |
|---|---|---|
| `POST /counterparties` | `{idempotencyKey,name,relationship?(FAMILY/FRIEND/OTHER),notes?}` | 201/200 `{counterparty,replayed}` |
| `GET /counterparties?status=` · `GET /counterparties/{id}` | | lista / `CounterpartyView` |
| `PATCH /counterparties/{id}` | `{name?,relationship?,notes?}` (sin cambios efectivos = sin escritura) | `CounterpartyView` |
| `POST /counterparties/{id}/deactivate` · `/reactivate` | `{idempotencyKey}` | 200 `{counterparty,replayed}` |
| `POST /receivables` | `{idempotencyKey,counterpartyId,ownerParticipantId,name,description?,notes?,reportedOriginalPrincipal?,priorRecoveryEvidence?(NONE/INFERRED/DOCUMENTED),originatedDate?,originatedPrecision,origin:MovementBody(OPENING_BALANCE|DISBURSEMENT),initialTerms?:TermsBody(scope ORIGINAL)}` | 201/200 `{receivable,replayed}` |
| `GET /receivables?state=&counterpartyId=&sort=(name\|outstanding)&descending=&page=&size=` | | `{items,page,size,totalElements,totalPages}` (sin términos) |
| `GET /receivables/{id}` | | `ReceivableView` con `originalTerms`/`currentTerms` |
| `PATCH /receivables/{id}` | `{name?,description?,notes?,reportedOriginalPrincipal?,clearReportedOriginalPrincipal?,priorRecoveryEvidence?}` | `ReceivableView` |
| `POST /receivables/{id}/cancel` | `{idempotencyKey,reason}` | `{receivable,replayed}` |
| `GET /receivables/summary?from=&to=` | por defecto últimos 12 meses; máx. 24 | `{current,periodMovements}` |
| `GET /receivables/{id}/movements` | | lista (incluye CANCELLED) |
| `POST /receivables/{id}/movements` | `{idempotencyKey,movement:MovementBody(DISBURSEMENT\|COLLECTION),previewHash?}` | 201/200 `{movement,receivable,warnings,replayed}` |
| `POST /receivables/{id}/movements/preview` | `{movement}` | `{valid,resultingOutstandingPrincipal,resultingState,warnings,cashNotice,previewHash,ledgerRevision}` |
| `POST /receivables/{id}/movements/{mid}/cancel` | `{idempotencyKey,reason}` | `{movement,receivable}` |
| `POST /receivables/{id}/movements/{mid}/replace` | `{idempotencyKey,movement,reason,previewHash?}` | 201/200 `{movement,replaced,receivable}` |
| `POST /receivables/{id}/movements/{mid}/replace/preview` | `{movement,reason}` | `PreviewResult` |
| `GET /receivables/{id}/terms` | | todas las versiones |
| `POST /receivables/{id}/terms` | `{idempotencyKey,terms:TermsBody}` (`replacesVersionId` = corrección) | 201/200 `{terms,voided,replayed}` |
| `POST /receivables/{id}/terms/{versionId}/void` | `{idempotencyKey,reason}` | `{voided}` |

`MovementBody`: `{type,capitalAmount,interestAmount?,date?,datePrecision,cashEffect?,cashNoneReason?,paymentMethodId?,participantId?,notes?,cashReferenceKind?,cashReferenceId?,cashReferenceText?}` (COLLECTION: capital e interés explícitos, uno puede ser 0).
`TermsBody`: `{scope(ORIGINAL|AMENDMENT),scheduleKind(UNSPECIFIED|FIXED_INSTALLMENTS|FIXED_AMOUNT),agreedInstallmentCount?,installmentAmount?,periodicity?(MONTHLY|UNKNOWN; obligatoria si hay cuotas),interestPolicy(UNKNOWN|NONE|FORGIVEN_FUTURE|STATED_RATE),statedPeriodicRate?(fracción mensual, 0<r≤1),effectiveDate?,effectivePrecision,reason,notes?,replacesVersionId?}`. Informativos: no generan calendario ni acumulación.

`amounts` de `ReceivableView`: `reportedOriginalPrincipal, openingPrincipal, disbursedPrincipalRegistered, recoveredPrincipalRegistered, interestCollectedRegistered, outstandingPrincipal, priorRecoveryInferred{amount,evidence,informational,label}` (diferencia histórica solo informativa; nunca afecta saldos). Estados: `ACTIVE|PAID|CANCELLED`.
**Resumen**: `current` = saldos registrados (no liquidez), CANCELLED contada pero excluida de saldos. `periodMovements`: `months[]` (EXACT y MONTH completo en rango; `approximate` si hay MONTH), `yearOnlyWithinRange`, `partialOverlapWithRange`, `undated` aparte; aperturas excluidas; `byCashEffect` por mes.

## Códigos de error (principales)
404: `RECEIVABLE_NOT_FOUND, COUNTERPARTY_NOT_FOUND, RECEIVABLE_MOVEMENT_NOT_FOUND, RECEIVABLE_TERMS_NOT_FOUND`.
409: `IDEMPOTENCY_KEY_CONFLICT, RECEIVABLE_PREVIEW_STALE, COUNTERPARTY_NAME_EXISTS, COUNTERPARTY_ALREADY_(IN)ACTIVE, MOVEMENT_ALREADY_CANCELLED, RECEIVABLE_ALREADY_CANCELLED, TERMS_ALREADY_VOIDED`.
422: `COLLECTION_EXCEEDS_OUTSTANDING, MOVEMENT_CANCEL_WOULD_MAKE_BALANCE_NEGATIVE, MOVEMENT_REPLACE_WOULD_MAKE_BALANCE_NEGATIVE, RECEIVABLE_CHRONOLOGY_NEGATIVE_BALANCE, RECEIVABLE_REQUIRES_ORIGIN_MOVEMENT, RECEIVABLE_HAS_ACTIVE_COLLECTIONS, RECEIVABLE_CANCELLED, RECEIVABLE_PAID, COUNTERPARTY_INACTIVE, COUNTERPARTY_HAS_ACTIVE_RECEIVABLES, MOVEMENT_DATE_FUTURE, ORIGINATED_DATE_FUTURE, DATE_PRECISION_INVALID, CASH_EFFECT_REQUIRED/INVALID_FOR_TYPE, CASH_EFFECT_REQUIRES_EXACT_DATE/PAYMENT_METHOD/PARTICIPANT, CASH_NONE_REASON_REQUIRED/NOT_ALLOWED, CASH_NONE_NOTES_REQUIRED, CASH_REFERENCE_REQUIRED/INVALID/NOT_FOUND/NOT_ALLOWED, PAYMENT_METHOD_NOT_ACTIVE, PARTICIPANT_NOT_ACTIVE, AMOUNT_*, COLLECTION_AMOUNTS_*, MOVEMENT_TYPE_INVALID, TERMS_INVALID, TERMS_PERIODICITY_REQUIRED, TERMS_ORIGINAL_ALREADY_EXISTS, TERMS_EFFECTIVE_BEFORE_CURRENT, TERMS_EFFECTIVE_DATE_FUTURE, REASON_REQUIRED, IDEMPOTENCY_KEY_REQUIRED, SUMMARY_RANGE_TOO_LARGE/INVALID, RECEIVABLE_INCONSISTENT, PRIOR_RECOVERY_EVIDENCE_REQUIRES_REPORTED_ORIGINAL`.

## Autorización
Lectura: miembro activo de la cuenta. Escritura: miembro activo de cuenta ACTIVA. No hay diferencia entre ACCOUNT_MEMBER y ACCOUNT_ADMIN. No miembro/membresía inactiva/otra cuenta → 404 `ACCOUNT_NOT_FOUND`; cuenta inactiva (solo escrituras) → 403 `ACCOUNT_NOT_ACTIVE`; sin sesión → 401. El OpenAPI vivo está en `/v3/api-docs` (etiqueta "Receivables (EF-06)").

## Flujos UI
1. Crear contraparte → crear cuenta con saldo de apertura (fecha/efecto UNKNOWN/NONE) y términos originales opcionales.
2. Registrar cobro: preview → mostrar saldo resultante/avisos/aviso de caja → confirmar con `previewHash`; si 409 stale, re-previsualizar.
3. Corregir: anular (motivo) o reemplazar (preview de reemplazo → confirmar); reabre saldo si estaba PAID.
4. Términos: registrar enmienda (versión + posición lógica); corregir con `replacesVersionId`; anular versión.
