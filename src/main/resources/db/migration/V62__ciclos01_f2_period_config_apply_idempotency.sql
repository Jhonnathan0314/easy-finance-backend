-- CICLOS-01 F2: la operación applyUniform (PUT period-config con previewHash) es idempotente por Idempotency-Key como el resto de escrituras.
-- Solo amplía los CHECK de la tabla de claves existente (nueva operación APPLY_PERIOD_CONFIG y nuevo tipo de recurso PERIOD_CONFIG). Sin tablas ni columnas nuevas,
-- sin datos tocados; reversible volviendo a las listas de V61/V60.
ALTER TABLE receivable_idempotency_keys DROP CONSTRAINT IF EXISTS chk_receivable_idempotency_operation;
ALTER TABLE receivable_idempotency_keys ADD CONSTRAINT chk_receivable_idempotency_operation CHECK (operation IN (
 'CREATE_COUNTERPARTY','DEACTIVATE_COUNTERPARTY','REACTIVATE_COUNTERPARTY','CREATE_RECEIVABLE','CANCEL_RECEIVABLE','REGISTER_MOVEMENT','CANCEL_MOVEMENT','REPLACE_MOVEMENT','REGISTER_TERMS','VOID_TERMS',
 'CREATE_EXPENSE','CREATE_INSTALLMENT_EXPENSE','DUPLICATE_EXPENSE','UPDATE_EXPENSE','CANCEL_EXPENSE','CREATE_INCOME','DUPLICATE_INCOME','UPDATE_INCOME','CANCEL_INCOME','REGISTER_DEBT_PAYMENT','UPDATE_DEBT_PAYMENT','CANCEL_DEBT_PAYMENT',
 'CREATE_DEBT','CANCEL_DEBT','UPDATE_BUDGET','CREATE_CATEGORY','UPDATE_CATEGORY','DEACTIVATE_CATEGORY','CREATE_RECURRENCE','UPDATE_RECURRENCE','REFRESH_ALERTS','UPDATE_ALERT','CONFIRM_OCCURRENCE',
 'ASSIGN_INCOME_PERIOD','ASSIGN_INCOME_PERIODS','APPLY_PERIOD_CONFIG'));
ALTER TABLE receivable_idempotency_keys DROP CONSTRAINT IF EXISTS chk_receivable_idempotency_resource;
ALTER TABLE receivable_idempotency_keys ADD CONSTRAINT chk_receivable_idempotency_resource CHECK ((resource_type IS NULL AND resource_id IS NULL) OR (resource_type IS NOT NULL AND resource_id IS NOT NULL AND resource_id > 0 AND resource_type IN ('COUNTERPARTY','RECEIVABLE','RECEIVABLE_MOVEMENT','RECEIVABLE_TERMS','EXPENSE','INCOME','DEBT_PAYMENT','DEBT','BUDGET','CATEGORY','RECURRENCE','ALERT','OCCURRENCE','PERIOD_CONFIG')));
