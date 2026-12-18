-- Elimina el módulo «Metas de ahorro» (V57). Solo se retiran los objetos exclusivos del módulo:
--   vista v_savings_goal_status, trigger y función de inmutabilidad de revisiones, y las tablas fund_goal_revisions y fund_goal_profiles.
-- SE CONSERVA TODO LO DEMÁS: funds (con sus notas, objetivo, fecha, alcance, participante y cuenta retenida), fund_movements, v_fund_balances,
-- proyectos vinculados a fondos y la auditoría histórica (audit_events, incluidos los eventos SAVINGS_GOAL_*, que no se tocan).
-- Los datos exclusivos de las metas (perfiles y revisiones) quedan únicamente en el respaldo previo al despliegue.
-- Sin CASCADE: ningún otro objeto depende de lo eliminado; si apareciera una dependencia, la migración falla en lugar de borrarla en silencio.
-- Seguro de ejecutar una vez (y re-ejecutable): cada sentencia usa IF EXISTS.
DROP VIEW IF EXISTS v_savings_goal_status;
DROP TRIGGER IF EXISTS trg_fund_goal_revisions_immutable ON fund_goal_revisions;
DROP FUNCTION IF EXISTS fund_goal_revisions_immutable();
DROP TABLE IF EXISTS fund_goal_revisions;
DROP TABLE IF EXISTS fund_goal_profiles;
