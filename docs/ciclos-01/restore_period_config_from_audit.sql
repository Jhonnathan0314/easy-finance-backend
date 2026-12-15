-- CICLOS-01 F2: restauración EXACTA del estado anterior a un applyUniform, usando solo su evento de auditoría (ACCOUNT_PERIOD_CONFIG_APPLIED).
-- Procedimiento operativo (no es un endpoint). Ver docs/ciclos-01/RESTAURACION_EXACTA_AUDITORIA.md.
--
-- Uso (una sola transacción; el id del evento sale de: SELECT id, occurred_at FROM audit_events WHERE account_id = <cuenta> AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED' ORDER BY id DESC):
--   psql -v ON_ERROR_STOP=1 -1 -c "SELECT set_config('restore.event_id', '<ID>', true)" -f restore_period_config_from_audit.sql
--
-- Se niega a actuar (y la transacción revierte sin escribir) si, ya bajo los bloqueos: el evento no existe; hay un applyUniform posterior; la vigencia actual no es la que escribió la operación;
-- una ventana de presupuesto, la ubicación de un impacto o de su subplan derivado ya no es la que dejó la operación (alguien los modificó legítimamente después); cambió el número de
-- presupuestos, impactos o subplanes desde la operación (filas creadas o borradas); o un presupuesto creado por la operación ya no está vacío. Nunca sobrescribe cambios posteriores.
-- Restaura: ubicación de cada impacto y de su subplan derivado, ventana (tipo, inicio, fin) de cada presupuesto, vigencias archivadas y elimina los presupuestos creados vacíos.
-- NO restaura datos regenerables: ocurrencias futuras de recurrencias CYCLE y alertas de presupuesto de ventanas obsoletas (el refresco normal de alertas las vuelve a generar).
DO $restore$
DECLARE
    ev        audit_events%ROWTYPE;
    meta      jsonb;
    prev      jsonb;
    step      record;
    created   bigint;
    v         jsonb;
    counts    jsonb;
BEGIN
    SELECT * INTO ev FROM audit_events WHERE id = current_setting('restore.event_id')::bigint AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED';
    IF NOT FOUND THEN
        RAISE EXCEPTION 'restore: no existe el evento ACCOUNT_PERIOD_CONFIG_APPLIED %', current_setting('restore.event_id');
    END IF;
    meta := ev.metadata_json::jsonb;
    prev := ev.previous_state_json::jsonb;

    -- mismo orden de bloqueo que la operación: cuenta, presupuestos por id, advisory del trigger
    PERFORM 1 FROM accounts WHERE id = ev.account_id FOR NO KEY UPDATE;
    PERFORM 1 FROM budgets WHERE account_id = ev.account_id ORDER BY id FOR UPDATE;
    PERFORM pg_advisory_xact_lock(hashtextextended('budgets_period:' || ev.account_id::text, 0));

    IF EXISTS (SELECT 1 FROM audit_events WHERE account_id = ev.account_id AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED' AND id > ev.id) THEN
        RAISE EXCEPTION 'restore: hay un applyUniform posterior en la cuenta %; restaurar primero el último', ev.account_id;
    END IF;
    -- COMPROBACIONES bajo bloqueo: el estado actual debe ser exactamente el que dejó la operación; si no, abortar sin escribir
    IF meta -> 'postCounts' IS NULL THEN
        RAISE EXCEPTION 'restore: el evento % no registra postCounts (no se puede verificar el estado)', ev.id;
    END IF;
    counts := jsonb_build_object(
        'budgets',    (SELECT COUNT(*) FROM budgets WHERE account_id = ev.account_id),
        'impacts',    (SELECT COUNT(*) FROM budget_impacts WHERE account_id = ev.account_id),
        'subBudgets', (SELECT COUNT(*) FROM sub_budgets WHERE account_id = ev.account_id));
    IF counts IS DISTINCT FROM (meta -> 'postCounts') THEN
        RAISE EXCEPTION 'restore: cambió el número de presupuestos/impactos/subplanes desde la operación (actual %, al aplicar %)', counts, meta -> 'postCounts';
    END IF;
    IF (SELECT COUNT(*) FROM account_period_configs WHERE account_id = ev.account_id) <> 1
       OR NOT EXISTS (SELECT 1 FROM account_period_configs WHERE account_id = ev.account_id AND id = (ev.new_state_json ->> 'configId')::bigint
                      AND cycle_start_day = (ev.new_state_json ->> 'cycleStartDay')::int AND effective_year = (ev.new_state_json ->> 'effectiveYear')::int
                      AND effective_month = (ev.new_state_json ->> 'effectiveMonth')::int) THEN
        RAISE EXCEPTION 'restore: la vigencia de la cuenta ya no es la que escribió la operación';
    END IF;
    FOR step IN SELECT e FROM jsonb_array_elements(meta -> 'budgets') AS t(e) LOOP
        IF NOT EXISTS (SELECT 1 FROM budgets WHERE account_id = ev.account_id AND id = (step.e ->> 'budgetId')::bigint AND period_type = step.e ->> 'toType'
                       AND period_start = (step.e ->> 'toStart')::date AND period_end = (step.e ->> 'toEnd')::date) THEN
            RAISE EXCEPTION 'restore: el presupuesto % ya no tiene la ventana que dejó la operación', step.e ->> 'budgetId';
        END IF;
    END LOOP;
    FOR step IN SELECT e FROM jsonb_array_elements(meta -> 'impacts') AS t(e) LOOP
        IF NOT EXISTS (SELECT 1 FROM budget_impacts bi WHERE bi.account_id = ev.account_id AND bi.id = (step.e ->> 'impactId')::bigint AND bi.budget_id = (step.e ->> 'toBudgetId')::bigint
                       AND bi.period_year = split_part(step.e ->> 'toLabel', '-', 1)::int AND bi.period_month = split_part(step.e ->> 'toLabel', '-', 2)::int
                       AND EXISTS (SELECT 1 FROM sub_budgets sb WHERE sb.account_id = bi.account_id AND sb.id = bi.sub_budget_id AND sb.budget_id = (step.e ->> 'toBudgetId')::bigint)) THEN
            RAISE EXCEPTION 'restore: el impacto % (o su subplan derivado) ya no está donde lo dejó la operación', step.e ->> 'impactId';
        END IF;
    END LOOP;

    -- deshacer en orden INVERSO al de aplicación: cada paso intermedio satisface las restricciones no diferibles porque el orden de ida lo hacía
    FOR step IN SELECT e, n FROM jsonb_array_elements(meta -> 'impacts') WITH ORDINALITY AS t(e, n) ORDER BY n DESC LOOP
        UPDATE budget_impacts SET budget_id = (step.e ->> 'fromBudgetId')::bigint,
               period_year = split_part(step.e ->> 'fromLabel', '-', 1)::int, period_month = split_part(step.e ->> 'fromLabel', '-', 2)::int
         WHERE account_id = ev.account_id AND id = (step.e ->> 'impactId')::bigint;
        UPDATE sub_budgets SET budget_id = (step.e ->> 'fromBudgetId')::bigint
         WHERE account_id = ev.account_id AND id = (SELECT sub_budget_id FROM budget_impacts WHERE account_id = ev.account_id AND id = (step.e ->> 'impactId')::bigint);
    END LOOP;

    FOR created IN SELECT value::bigint FROM jsonb_array_elements_text(meta -> 'createdBudgetIds') LOOP
        IF EXISTS (SELECT 1 FROM budget_impacts WHERE budget_id = created) OR EXISTS (SELECT 1 FROM sub_budgets WHERE budget_id = created) THEN
            RAISE EXCEPTION 'restore: el presupuesto creado % ya no está vacío', created;
        END IF;
        DELETE FROM budgets WHERE account_id = ev.account_id AND id = created;
    END LOOP;

    FOR step IN SELECT e, n FROM jsonb_array_elements(meta -> 'budgets') WITH ORDINALITY AS t(e, n) ORDER BY n DESC LOOP
        UPDATE budgets SET period_type = step.e ->> 'fromType', period_start = (step.e ->> 'fromStart')::date, period_end = (step.e ->> 'fromEnd')::date, updated_at = NOW()
         WHERE account_id = ev.account_id AND id = (step.e ->> 'budgetId')::bigint;
    END LOOP;

    DELETE FROM account_period_configs WHERE account_id = ev.account_id;
    FOR v IN SELECT value FROM jsonb_array_elements(prev -> 'validities') LOOP
        INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month)
        VALUES (ev.account_id, (v ->> 'cycleStartDay')::int, (v ->> 'effectiveYear')::int, (v ->> 'effectiveMonth')::int);
    END LOOP;
END
$restore$;
