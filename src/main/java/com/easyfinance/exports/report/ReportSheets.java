package com.easyfinance.exports.report;

import com.easyfinance.periods.domain.ResolvedPeriod;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Hojas del informe alimentadas por SQL propio de SOLO LECTURA (parámetros con nombre: accountId, from, to, cutoff). Todas filtran por {@code account_id}
 * y los nombres se resuelven con JOIN scoped a la misma cuenta (nunca ids técnicos). Semántica temporal:
 * movimientos del período -> from/to; saldos -> cutoff; catálogos -> sin filtro; compromisos -> desde cutoff.
 */
final class ReportSheets {

    private ReportSheets() {
    }

    /** Condición de rango (from/to opcionales) sobre una columna de fecha. */
    static String range(String column) {
        return "(CAST(:from AS date) IS NULL OR " + column + " >= :from) AND (CAST(:to AS date) IS NULL OR " + column + " <= :to)";
    }

    /** Igual que {@link #range} pero conserva las filas sin fecha (fecha desconocida nunca se descarta en silencio). */
    static String rangeKeepUndated(String column) {
        return "(" + column + " IS NULL OR (" + range(column) + "))";
    }

    private static final String CAT = "COALESCE(pc.name || ' > ', '') || c.name";

    /**
     * Ventanas de los períodos financieros (etiqueta año/mes, inicio, fin) como tabla derivada {@code w(y, m, start_date, end_date)}, generadas con el resolver
     * operativo de la cuenta. Son contiguas, así que cada fecha cae en exactamente una ventana. Solo se renderizan enteros y fechas ISO.
     */
    static String windowsTable(List<ResolvedPeriod> periods) {
        String values = periods.stream().map(p -> "(%d, %d, DATE '%s', DATE '%s')".formatted(p.label().getYear(), p.label().getMonthValue(), p.start(), p.end()))
                .collect(Collectors.joining(", "));
        return "(VALUES " + values + ") w(y, m, start_date, end_date)";
    }

    /**
     * Ingresos con su período financiero EFECTIVO: el explícito (prevalece) o, si es automático, el mes de recepción + 1.
     * Regla de pertenencia al rango [from,to] (única, la de {@code assignedIncomeSource} de la analítica): el INICIO de la ventana de la
     * ETIQUETA de su período efectivo cae en el rango (automático: mes de recepción + 1; manual: su etiqueta). Es la misma que usa el total «Ingresos asignados al período» del Resumen.
     */
    static String effectiveIncomeJoin(String windows) {
        // effective label: explicit, otherwise reception month + 1 (IncomePeriodRule); the window of each label comes from the operative resolver
        return "JOIN " + windows + " ON w.y = COALESCE(i.assigned_period_year, EXTRACT(YEAR FROM (date_trunc('month', i.income_date) + interval '1 month'))::int) "
                + "AND w.m = COALESCE(i.assigned_period_month, EXTRACT(MONTH FROM (date_trunc('month', i.income_date) + interval '1 month'))::int)";
    }

    static String effectiveIncomeRange() {
        return "(" + range("w.start_date") + ")";
    }

    /** Recibido en el rango por fecha real (caja): base de las cifras «recibido» y de las columnas oficiales de flujos, que son por fecha. */
    static final String RCV = "(" + range("i.income_date") + ")";

    static final String ASG = effectiveIncomeRange();

    /** Ventanas ficticias para el catálogo estático de columnas (no se ejecuta). */
    static final String PLACEHOLDER_WINDOWS = "(VALUES (2000, 1, DATE '2000-01-01', DATE '2000-01-31')) w(y, m, start_date, end_date)";

    static final SqlSheet INGRESOS = ingresos(PLACEHOLDER_WINDOWS);

    static SqlSheet ingresos(String windows) {
        return new SqlSheet("Ingresos", List.of(
            Col.date("Fecha de recepción"), Col.text("Período financiero efectivo", 14), Col.text("Período fijado manualmente", 14), Col.text("Descripción", 38),
            Col.text("Categoría", 26), Col.text("Participante", 22), Col.text("Cuenta financiera destino", 24), Col.money("Monto registrado"), Col.en("Estado", 12),
            Col.money("Ingreso operativo (oficial)"), Col.money("Préstamo recibido"), Col.money("Recuperación de capital prestado"),
            Col.money("Interés cobrado (ingreso financiero)"), Col.money("Venta de activo (no es ingreso)"), Col.text("Suma en recibido (fecha real)", 14), Col.text("Suma en asignado (período financiero)", 16)),
            """
            SELECT i.income_date,
                   w.y || '-' || lpad(w.m::text, 2, '0'),
                   CASE WHEN i.assigned_period_year IS NULL THEN 'No' ELSE 'Sí' END,
                   i.description, %s, p.display_name, fa.name, i.amount, i.status,
                   CASE WHEN i.status = 'ACTIVE' AND %s THEN COALESCE(ev.op, 0) - COALESCE(di.amount, 0) END,
                   CASE WHEN i.status = 'ACTIVE' AND %s THEN COALESCE(ev.loan, 0) END,
                   CASE WHEN i.status = 'ACTIVE' AND %s THEN COALESCE(ev.rec, 0) END,
                   CASE WHEN i.status = 'ACTIVE' AND %s THEN COALESCE(ev.fin, 0) END,
                   CASE WHEN i.status = 'ACTIVE' AND %s THEN COALESCE(di.amount, 0) END,
                   CASE WHEN i.status = 'ACTIVE' AND %s THEN 'Sí' ELSE 'No' END,
                   CASE WHEN i.status = 'ACTIVE' AND %s THEN 'Sí' ELSE 'No' END
            FROM incomes i
            %s
            LEFT JOIN categories c ON c.account_id = i.account_id AND c.id = i.category_id
            LEFT JOIN categories pc ON pc.account_id = c.account_id AND pc.id = c.parent_category_id
            LEFT JOIN participants p ON p.id = i.participant_id
            LEFT JOIN financial_accounts fa ON fa.account_id = i.account_id AND fa.id = i.financial_account_id
            LEFT JOIN (SELECT source_id,
                              SUM(amount) FILTER (WHERE economic_class = 'OPERATING_INCOME') AS op,
                              SUM(amount) FILTER (WHERE economic_class = 'LOAN_PROCEEDS') AS loan,
                              SUM(amount) FILTER (WHERE economic_class = 'LENDING_RECOVERY') AS rec,
                              SUM(amount) FILTER (WHERE economic_class = 'FINANCIAL_INCOME') AS fin
                       FROM v_financial_events_v4 WHERE account_id = :accountId AND source_type = 'INCOME' GROUP BY source_id) ev ON ev.source_id = i.id
            LEFT JOIN (SELECT x.income_id, SUM(x.amount) AS amount
                       FROM asset_disposal_incomes x
                       JOIN asset_disposals d ON d.account_id = x.account_id AND d.id = x.disposal_id AND d.status = 'ACTIVE'
                       WHERE x.account_id = :accountId GROUP BY x.income_id) di ON di.income_id = i.id
            WHERE i.account_id = :accountId AND %s
            ORDER BY i.income_date, i.id
            """.formatted(CAT, RCV, RCV, RCV, RCV, RCV, RCV, ASG, effectiveIncomeJoin(windows), "(" + RCV + " OR " + ASG + ")"));
    }

    /** Regla de la analítica oficial: un gasto técnico (generado por pago de deuda) cuyo pago fue conciliado con un gasto original NO se cuenta (el original lo representa). */
    static final String EXPENSE_COUNTED = "e.status = 'ACTIVE' AND recx.pid IS NULL";

    /** Pagos de deuda ya conciliados con un gasto original (conjunto pequeño y plan estable: evita un NOT EXISTS correlacionado sobre toda la tabla). */
    static final String RECONCILED_PAYMENTS_JOIN = "LEFT JOIN (SELECT DISTINCT reconciled_debt_payment_id AS pid FROM expenses WHERE account_id = :accountId "
            + "AND reconciled_debt_payment_id IS NOT NULL AND status = 'ACTIVE') recx ON recx.pid = e.source_debt_payment_id";

    static final SqlSheet GASTOS = new SqlSheet("Gastos", List.of(
            Col.date("Fecha del gasto"), Col.text("Descripción", 38), Col.text("Categoría", 26), Col.text("Participante", 22), Col.text("Medio de pago", 22),
            Col.money("Monto registrado"), Col.en("Estado de pago", 14), Col.en("Estado", 12), Col.en("Tipo", 12), Col.en("Origen", 30),
            Col.text("Deuda relacionada", 26), Col.en("Tratamiento de la diferencia conciliada", 22), Col.text("Suma en total de gastos", 12), Col.text("Observación", 44),
            Col.money("Consumo económico (oficial)"), Col.money("Capitalizado en activo")),
            """
            SELECT e.expense_date, e.description, %s, p.display_name, pm.name, e.amount, e.payment_state, e.status, e.expense_type, e.source_type,
                   COALESCE(rd.name, sd.name), e.reconciliation_difference_treatment,
                   CASE WHEN %s THEN 'Sí' ELSE 'No' END,
                   CASE WHEN e.status = 'CANCELLED' THEN 'Cancelado: se lista pero no suma'
                        WHEN e.status = 'ACTIVE' AND NOT (%s) THEN 'Gasto técnico de pago de deuda conciliado con un gasto original: no suma (evita doble conteo)'
                        WHEN e.reconciled_debt_payment_id IS NOT NULL THEN 'Gasto original conciliado con un pago de deuda (representa la operación)'
                        WHEN e.source_type = 'DEBT_PAYMENT' THEN 'Gasto técnico generado por un pago de deuda'
                        ELSE NULL END,
                   CASE WHEN e.status = 'ACTIVE' THEN COALESCE(ev.cons, 0) - COALESCE(cap.amt, 0) END,
                   CASE WHEN e.status = 'ACTIVE' THEN cap.amt END
            FROM expenses e
            %s
            LEFT JOIN categories c ON c.account_id = e.account_id AND c.id = e.category_id
            LEFT JOIN categories pc ON pc.account_id = c.account_id AND pc.id = c.parent_category_id
            LEFT JOIN participants p ON p.id = e.participant_id
            LEFT JOIN payment_methods pm ON pm.account_id = e.account_id AND pm.id = e.payment_method_id
            LEFT JOIN debt_payments rp ON rp.account_id = e.account_id AND rp.id = e.reconciled_debt_payment_id
            LEFT JOIN debts rd ON rd.account_id = rp.account_id AND rd.id = rp.debt_id
            LEFT JOIN debts sd ON sd.account_id = e.account_id AND sd.id = e.source_debt_id
            LEFT JOIN (SELECT source_id, SUM(consumption_amount) AS cons FROM v_financial_events_v4
                       WHERE account_id = :accountId AND source_type = 'EXPENSE' GROUP BY source_id) ev ON ev.source_id = e.id
            LEFT JOIN (SELECT x.expense_id, SUM(x.amount) AS amt FROM asset_capitalizations x
                       WHERE x.account_id = :accountId AND x.status = 'ACTIVE' AND x.treatment IN ('ACQUISITION', 'IMPROVEMENT') GROUP BY x.expense_id) cap ON cap.expense_id = e.id
            WHERE e.account_id = :accountId AND %s
            ORDER BY e.expense_date, e.id
            """.formatted(CAT, EXPENSE_COUNTED, EXPENSE_COUNTED, RECONCILED_PAYMENTS_JOIN, range("e.expense_date")));

    static final SqlSheet DEUDAS = new SqlSheet("Deudas", List.of(
            Col.text("Deuda", 30), Col.text("Participante", 22), Col.en("Origen", 18), Col.en("Estado", 12), Col.en("Modalidad", 14), Col.date("Fecha de origen"), Col.date("Fecha de inicio"),
            Col.date("Fecha de fin"), Col.money("Monto original"), Col.money("Capital pendiente a la fecha de corte"), Col.money("Capital pendiente actual"),
            Col.money("Capital pagado"), Col.money("Intereses pagados"), Col.pct("Avance de pago"), Col.num("Cuotas pactadas"), Col.money("Valor de la cuota"),
            Col.pct("Tasa de interés periódica"), Col.text("Categoría presupuestal", 24), Col.en("Fiabilidad del saldo", 14), Col.text("Notas", 36)),
            """
            SELECT d.name, p.display_name, d.source_type, d.state, d.repayment_mode, d.originated_on, d.start_date, d.end_date, d.total_amount,
                   CASE WHEN d.state <> 'CANCELLED' THEN d.remaining_amount - COALESCE(ch.after_cutoff, 0) END,
                   CASE WHEN d.state <> 'CANCELLED' THEN d.remaining_amount END,
                   COALESCE(pay.capital, 0), COALESCE(pay.interest, 0),
                   CASE WHEN d.total_amount > 0 AND d.state <> 'CANCELLED' THEN (d.total_amount - d.remaining_amount) / d.total_amount END,
                   d.installment_count, d.installment_amount, d.periodic_interest_rate, bc.name,
                   CASE WHEN d.state = 'CANCELLED' THEN NULL
                        WHEN :cutoff >= :today THEN 'CONFIRMED'
                        WHEN EXISTS (SELECT 1 FROM debt_capital_movements m WHERE m.account_id = d.account_id AND m.debt_id = d.id AND m.status = 'ACTIVE' AND m.date_precision <> 'EXACT') THEN 'PARTIAL'
                        ELSE 'CONFIRMED' END,
                   d.notes
            FROM debts d
            LEFT JOIN participants p ON p.id = d.participant_id
            LEFT JOIN categories bc ON bc.account_id = d.account_id AND bc.id = d.budget_category_id
            LEFT JOIN (SELECT debt_id, SUM(delta) AS after_cutoff FROM v_debt_principal_changes
                       WHERE account_id = :accountId AND change_date > :cutoff GROUP BY debt_id) ch ON ch.debt_id = d.id
            LEFT JOIN (SELECT debt_id, SUM(capital_amount) AS capital, SUM(interest_amount) AS interest FROM debt_payments
                       WHERE account_id = :accountId AND status = 'ACTIVE' GROUP BY debt_id) pay ON pay.debt_id = d.id
            WHERE d.account_id = :accountId
            ORDER BY d.id
            """);

    static final SqlSheet PAGOS_DEUDAS = new SqlSheet("Pagos de deudas", List.of(
            Col.date("Fecha del pago"), Col.text("Deuda", 30), Col.text("Participante", 22), Col.text("Medio de pago", 22), Col.en("Tipo de pago", 16),
            Col.money("Monto total"), Col.money("Capital"), Col.money("Intereses"), Col.money("Excedente conciliado"), Col.en("Tratamiento en caja", 22), Col.en("Estado", 12),
            Col.text("Gasto original conciliado", 34), Col.text("Suma en totales", 12), Col.money("Costo financiero (oficial)")),
            """
            SELECT dp.payment_date, d.name, p.display_name, pm.name, dp.payment_type, dp.amount, dp.capital_amount, dp.interest_amount,
                   CASE WHEN rec.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN rec.amount - dp.amount END,
                   dp.cashflow_treatment, dp.status, rec.description,
                   CASE WHEN dp.status = 'ACTIVE' AND d.state <> 'CANCELLED' THEN 'Sí' ELSE 'No' END,
                   CASE WHEN dp.status = 'ACTIVE' AND d.state <> 'CANCELLED' THEN COALESCE(ev.cost, 0) END
            FROM debt_payments dp
            JOIN debts d ON d.account_id = dp.account_id AND d.id = dp.debt_id
            LEFT JOIN participants p ON p.id = dp.participant_id
            LEFT JOIN payment_methods pm ON pm.account_id = dp.account_id AND pm.id = dp.payment_method_id
            LEFT JOIN expenses rec ON rec.account_id = dp.account_id AND rec.reconciled_debt_payment_id = dp.id AND rec.status = 'ACTIVE'
            LEFT JOIN (SELECT source_id, SUM(consumption_amount) AS cost FROM v_financial_events_v4
                       WHERE account_id = :accountId AND source_type = 'DEBT_PAYMENT' GROUP BY source_id) ev ON ev.source_id = dp.id
            WHERE dp.account_id = :accountId AND %s
            ORDER BY dp.payment_date, dp.id
            """.formatted(range("dp.payment_date")));

    static final SqlSheet DESEMBOLSOS_DEUDAS = new SqlSheet("Desembolsos de deudas", List.of(
            Col.date("Fecha"), Col.en("Precisión de la fecha", 14), Col.text("Deuda", 30), Col.en("Tipo", 22), Col.money("Monto"), Col.en("Efecto en caja", 18),
            Col.text("Medio de pago", 22), Col.text("Participante", 22), Col.en("Estado", 12), Col.text("Notas", 36)),
            """
            SELECT m.movement_date, m.date_precision, d.name, m.movement_type, m.amount, m.cash_effect, pm.name, p.display_name, m.status, m.notes
            FROM debt_capital_movements m
            JOIN debts d ON d.account_id = m.account_id AND d.id = m.debt_id
            LEFT JOIN payment_methods pm ON pm.account_id = m.account_id AND pm.id = m.payment_method_id
            LEFT JOIN participants p ON p.id = m.participant_id
            WHERE m.account_id = :accountId AND %s
            ORDER BY m.movement_date NULLS FIRST, m.id
            """.formatted(rangeKeepUndated("m.movement_date")));

    static final SqlSheet CUENTAS_POR_COBRAR = new SqlSheet("Cuentas por cobrar", List.of(
            Col.text("Cuenta por cobrar", 30), Col.text("Deudor", 24), Col.text("Titular", 22), Col.en("Estado", 12), Col.date("Fecha de origen"), Col.en("Precisión de la fecha", 14),
            Col.money("Capital inicial registrado"), Col.money("Capital desembolsado"), Col.money("Capital recuperado"), Col.money("Intereses cobrados"),
            Col.money("Capital pendiente a la fecha de corte"), Col.money("Capital pendiente actual"), Col.money("Cuota pactada"), Col.en("Periodicidad", 14),
            Col.en("Política de intereses", 18), Col.pct("Tasa pactada"), Col.en("Fiabilidad del saldo", 14), Col.text("Notas", 36)),
            """
            SELECT r.name, cp.name, p.display_name, r.state, r.originated_on, r.originated_precision, r.opening_principal, r.disbursed_principal_registered,
                   r.recovered_principal_registered, r.interest_collected_registered,
                   CASE WHEN r.state <> 'CANCELLED' THEN r.principal_outstanding - COALESCE(ch.after_cutoff, 0) END,
                   CASE WHEN r.state <> 'CANCELLED' THEN r.principal_outstanding END,
                   t.installment_amount, t.periodicity, t.interest_policy, t.stated_periodic_rate,
                   CASE WHEN r.state = 'CANCELLED' THEN NULL
                        WHEN :cutoff >= :today THEN 'CONFIRMED'
                        WHEN EXISTS (SELECT 1 FROM receivable_movements m WHERE m.account_id = r.account_id AND m.receivable_id = r.id AND m.status = 'ACTIVE' AND m.date_precision <> 'EXACT') THEN 'PARTIAL'
                        ELSE 'CONFIRMED' END,
                   r.notes
            FROM receivables r
            LEFT JOIN counterparties cp ON cp.account_id = r.account_id AND cp.id = r.counterparty_id
            LEFT JOIN participants p ON p.id = r.owner_participant_id
            LEFT JOIN (SELECT receivable_id, SUM(delta) AS after_cutoff FROM v_receivable_principal_changes
                       WHERE account_id = :accountId AND change_date > :cutoff GROUP BY receivable_id) ch ON ch.receivable_id = r.id
            LEFT JOIN LATERAL (SELECT x.installment_amount, x.periodicity, x.interest_policy, x.stated_periodic_rate FROM receivable_terms x
                               WHERE x.account_id = r.account_id AND x.receivable_id = r.id AND x.status = 'ACTIVE'
                               ORDER BY x.version_number DESC LIMIT 1) t ON TRUE
            WHERE r.account_id = :accountId
            ORDER BY r.id
            """);

    static final SqlSheet COBROS = new SqlSheet("Cobros recibidos", List.of(
            Col.date("Fecha del cobro"), Col.en("Precisión de la fecha", 14), Col.text("Cuenta por cobrar", 30), Col.text("Deudor", 24),
            Col.money("Capital recuperado (no es ingreso)"), Col.money("Interés cobrado (ingreso financiero)"), Col.money("Total cobrado"), Col.en("Efecto en caja", 18),
            Col.text("Medio de pago", 22), Col.text("Participante", 22), Col.en("Estado", 12), Col.text("Notas", 36)),
            """
            SELECT m.movement_date, m.date_precision, r.name, cp.name, m.capital_amount, m.interest_amount, m.capital_amount + m.interest_amount, m.cash_effect,
                   pm.name, p.display_name, m.status, m.notes
            FROM receivable_movements m
            JOIN receivables r ON r.account_id = m.account_id AND r.id = m.receivable_id
            LEFT JOIN counterparties cp ON cp.account_id = r.account_id AND cp.id = r.counterparty_id
            LEFT JOIN payment_methods pm ON pm.account_id = m.account_id AND pm.id = m.payment_method_id
            LEFT JOIN participants p ON p.id = m.participant_id
            WHERE m.account_id = :accountId AND m.movement_type = 'COLLECTION' AND %s
            ORDER BY m.movement_date NULLS FIRST, m.id
            """.formatted(rangeKeepUndated("m.movement_date")));

    static final SqlSheet EXTRACTOS_TARJETA = new SqlSheet("Extractos de tarjeta", List.of(
            Col.text("Tarjeta", 26), Col.date("Inicio del período"), Col.date("Fecha de corte"), Col.date("Fecha límite de pago"), Col.money("Saldo anterior"), Col.money("Compras"),
            Col.money("Cuotas"), Col.money("Intereses"), Col.money("Comisiones"), Col.money("Otros cargos"), Col.money("Créditos"), Col.money("Pagos"), Col.money("Total del extracto"),
            Col.money("Total a pagar"), Col.money("Pago mínimo"), Col.en("Estado", 12)),
            """
            SELECT fa.name, s.period_start, s.cut_date, s.due_date, s.previous_balance, s.purchases, s.installments, s.interest, s.fees, s.other_charges, s.credits, s.payments,
                   s.statement_total, s.payment_total, s.minimum_payment, s.status
            FROM card_statements s
            JOIN financial_accounts fa ON fa.account_id = s.account_id AND fa.id = s.financial_account_id
            WHERE s.account_id = :accountId AND %s
            ORDER BY s.cut_date, s.id
            """.formatted(range("s.cut_date")));

    static final SqlSheet MOVIMIENTOS_TARJETA = new SqlSheet("Movimientos de tarjeta", List.of(
            Col.date("Fecha"), Col.text("Tarjeta", 26), Col.en("Tipo", 20), Col.en("Sentido", 10), Col.money("Monto"), Col.text("Descripción", 36), Col.en("Estado", 12),
            Col.money("Costo financiero (oficial)")),
            """
            SELECT m.movement_date, fa.name, m.kind, m.direction, m.amount, COALESCE(m.description, e.description), m.status,
                   CASE WHEN m.status = 'ACTIVE' THEN COALESCE(ev.cost, 0) END
            FROM card_movements m
            JOIN financial_accounts fa ON fa.account_id = m.account_id AND fa.id = m.financial_account_id
            LEFT JOIN expenses e ON e.account_id = m.account_id AND e.id = m.expense_id
            LEFT JOIN (SELECT source_id, SUM(consumption_amount) AS cost FROM v_financial_events_v4
                       WHERE account_id = :accountId AND source_type = 'CARD_MOVEMENT' GROUP BY source_id) ev ON ev.source_id = m.id
            WHERE m.account_id = :accountId AND %s
            ORDER BY m.movement_date, m.id
            """.formatted(range("m.movement_date")));

    static final SqlSheet CIERRES_TARJETA = new SqlSheet("Cierres de tarjetas", List.of(
            Col.date("Fecha del cierre"), Col.text("Tarjeta", 26), Col.text("Medio de pago", 24), Col.money("Monto pagado"), Col.en("Estado", 12), Col.text("Suma en totales", 12)),
            """
            SELECT s.settlement_date, fa.name, pm.name, s.amount, s.status, CASE WHEN s.status = 'ACTIVE' THEN 'Sí' ELSE 'No' END
            FROM card_settlements s
            JOIN financial_accounts fa ON fa.account_id = s.account_id AND fa.id = s.financial_account_id
            LEFT JOIN payment_methods pm ON pm.account_id = s.account_id AND pm.id = s.payment_method_id
            WHERE s.account_id = :accountId AND %s
            ORDER BY s.settlement_date, s.id
            """.formatted(range("s.settlement_date")));

    static final SqlSheet TRANSFERENCIAS = new SqlSheet("Transferencias", List.of(
            Col.date("Fecha"), Col.text("Cuenta origen", 26), Col.text("Cuenta destino", 26), Col.money("Monto"), Col.en("Tipo", 24), Col.en("Subtipo", 18),
            Col.text("Descripción", 36), Col.en("Estado", 12), Col.text("Suma en totales", 12)),
            """
            SELECT t.transfer_date, fa.name, tb.name, t.amount, t.transfer_kind, t.transfer_subtype, t.description, t.status, CASE WHEN t.status = 'ACTIVE' THEN 'Sí' ELSE 'No' END
            FROM account_transfers t
            JOIN financial_accounts fa ON fa.account_id = t.account_id AND fa.id = t.from_financial_account_id
            JOIN financial_accounts tb ON tb.account_id = t.account_id AND tb.id = t.to_financial_account_id
            WHERE t.account_id = :accountId AND %s
            ORDER BY t.transfer_date, t.id
            """.formatted(range("t.transfer_date")));

    static final SqlSheet CONCILIACIONES = new SqlSheet("Conciliaciones de saldo", List.of(
            Col.date("Fecha de corte"), Col.text("Cuenta financiera", 26), Col.money("Saldo declarado"), Col.money("Saldo calculado"), Col.money("Diferencia"), Col.num("Movimientos sin asignar"),
            Col.money("Monto sin asignar"), Col.en("Estado", 20), Col.en("Fiabilidad", 14), Col.en("Causa de la diferencia", 24), Col.text("Nota", 36)),
            """
            SELECT r.as_of_date, fa.name, r.declared_balance, r.computed_balance, r.difference, r.unassigned_count, r.unassigned_amount, r.status,
                   CASE WHEN r.completeness = 'COMPLETE' THEN 'CONFIRMED' ELSE 'PARTIAL' END, r.cause_code, r.note
            FROM balance_reconciliations r
            JOIN financial_accounts fa ON fa.account_id = r.account_id AND fa.id = r.financial_account_id
            WHERE r.account_id = :accountId AND %s
            ORDER BY r.as_of_date, r.id
            """.formatted(range("r.as_of_date")));

    static final SqlSheet FONDOS = new SqlSheet("Fondos", List.of(
            Col.text("Fondo", 28), Col.en("Tipo", 16), Col.en("Alcance", 12), Col.text("Titular", 22), Col.text("Cuenta que lo respalda", 24), Col.en("Estado", 12),
            Col.money("Saldo a la fecha de corte"), Col.money("Meta"), Col.date("Fecha de la meta"), Col.en("Precisión de la fecha", 14), Col.pct("Avance hacia la meta"),
            Col.money("Falta para la meta"), Col.money("Aporte esperado"), Col.num("Recurrencia (meses)"),
            Col.en("Fiabilidad", 14), Col.text("Notas", 30)),
            """
            SELECT f.name, f.kind, f.scope, p.display_name, hfa.name, f.state, b.balance, f.target_amount, f.target_date, f.target_date_precision,
                   CASE WHEN f.target_amount > 0 THEN b.balance / f.target_amount END,
                   CASE WHEN f.target_amount > 0 THEN GREATEST(f.target_amount - b.balance, 0) END,
                   f.expected_amount, f.recurrence_months, 'CONFIRMED', f.notes
            FROM funds f
            LEFT JOIN participants p ON p.id = f.owner_participant_id
            LEFT JOIN financial_accounts hfa ON hfa.account_id = f.account_id AND hfa.id = f.held_financial_account_id
            LEFT JOIN LATERAL (SELECT COALESCE(SUM(CASE WHEN m.movement_type IN ('OPENING_BALANCE', 'CONTRIBUTION') THEN m.amount ELSE -m.amount END), 0) AS balance
                               FROM fund_movements m WHERE m.account_id = f.account_id AND m.fund_id = f.id AND m.status = 'ACTIVE' AND m.movement_date <= :cutoff) b ON TRUE
            WHERE f.account_id = :accountId
            ORDER BY f.id
            """);

    static final SqlSheet APORTES_FONDOS = new SqlSheet("Aportes a fondos", List.of(
            Col.date("Fecha"), Col.text("Fondo", 28), Col.en("Tipo de movimiento", 16), Col.money("Monto"), Col.en("Modo", 18), Col.text("Participante", 22),
            Col.text("Gasto cubierto", 34), Col.text("Motivo", 30), Col.en("Estado", 12), Col.text("Suma en totales", 12)),
            """
            SELECT m.movement_date, f.name, m.movement_type, m.amount, m.funding_mode, p.display_name, e.description, m.reason, m.status,
                   CASE WHEN m.status = 'ACTIVE' THEN 'Sí' ELSE 'No' END
            FROM fund_movements m
            JOIN funds f ON f.account_id = m.account_id AND f.id = m.fund_id
            LEFT JOIN participants p ON p.id = m.participant_id
            LEFT JOIN expenses e ON e.account_id = m.account_id AND e.id = m.expense_id
            WHERE m.account_id = :accountId AND %s
            ORDER BY m.movement_date, m.id
            """.formatted(range("m.movement_date")));

    static final SqlSheet VALORACIONES = new SqlSheet("Valoraciones de activos", List.of(
            Col.date("Fecha de valoración"), Col.text("Activo", 30), Col.money("Valor"), Col.en("Método", 22), Col.text("Fuente / nota", 36), Col.en("Estado", 12), Col.text("Suma en totales", 12)),
            """
            SELECT v.valuation_date, a.name, v.amount, v.method, v.source_note, v.status, CASE WHEN v.status = 'ACTIVE' THEN 'Sí' ELSE 'No' END
            FROM asset_valuations v
            JOIN assets a ON a.account_id = v.account_id AND a.id = v.asset_id
            WHERE v.account_id = :accountId AND %s
            ORDER BY v.valuation_date, v.id
            """.formatted(range("v.valuation_date")));

    static final SqlSheet CAPITALIZACIONES_VENTAS = new SqlSheet("Capitalizaciones y ventas", List.of(
            Col.date("Fecha"), Col.text("Activo", 30), Col.en("Operación", 18), Col.money("Monto"), Col.pct("Porcentaje vendido"), Col.money("Valor en libros"),
            Col.money("Ganancia o pérdida"), Col.text("Gasto o motivo", 36), Col.en("Estado", 12)),
            """
            SELECT x.dt, x.asset_name, x.op, x.amount, x.pct, x.carrying, x.gain, x.detail, x.status FROM (
              SELECT c.capitalization_date AS dt, a.name AS asset_name, c.treatment AS op, c.amount AS amount, NULL::numeric AS pct, NULL::numeric AS carrying, NULL::numeric AS gain,
                     COALESCE(e.description, c.reason) AS detail, c.status AS status, c.id AS id, 1 AS ord
              FROM asset_capitalizations c
              JOIN assets a ON a.account_id = c.account_id AND a.id = c.asset_id
              LEFT JOIN expenses e ON e.account_id = c.account_id AND e.id = c.expense_id
              WHERE c.account_id = :accountId AND %s
              UNION ALL
              SELECT d.disposal_date, a.name, 'DISPOSAL', d.proceeds_amount, d.disposed_percent / 100.0, d.carrying_value, d.gain_loss, d.notes, d.status, d.id, 2
              FROM asset_disposals d
              JOIN assets a ON a.account_id = d.account_id AND a.id = d.asset_id
              WHERE d.account_id = :accountId AND %s
            ) x ORDER BY x.dt, x.ord, x.id
            """.formatted(range("c.capitalization_date"), range("d.disposal_date")));

    static final SqlSheet PROYECTOS = new SqlSheet("Proyectos", List.of(
            Col.text("Proyecto", 30), Col.en("Alcance", 12), Col.text("Responsable", 22), Col.en("Estado", 12), Col.date("Inicio planeado"), Col.date("Fin planeado"), Col.date("Inicio real"),
            Col.date("Fin real"), Col.money("Presupuesto vigente"), Col.money("Ejecutado a la fecha de corte"), Col.money("Pagado a la fecha de corte"), Col.pct("Avance de ejecución"),
            Col.money("Compromisos pendientes"), Col.money("Financiación planeada"), Col.text("Descripción", 36)),
            """
            SELECT pr.name, pr.scope, p.display_name, pr.state, pr.planned_start_date, pr.planned_end_date, pr.actual_start_date, pr.actual_end_date,
                   bud.budget, ex.executed, ex.paid, CASE WHEN bud.budget > 0 THEN ex.executed / bud.budget END, com.committed, fin.planned, pr.description
            FROM projects pr
            LEFT JOIN participants p ON p.id = pr.owner_participant_id
            LEFT JOIN LATERAL (SELECT COALESCE(SUM(l.planned_amount), 0) AS budget FROM project_budget_lines l
                               WHERE l.account_id = pr.account_id AND l.project_id = pr.id AND l.status = 'ACTIVE') bud ON TRUE
            LEFT JOIN LATERAL (SELECT COALESCE(SUM(a.amount), 0) AS executed, COALESCE(SUM(a.amount) FILTER (WHERE e.payment_state = 'PAID'), 0) AS paid
                               FROM project_expense_allocations a JOIN expenses e ON e.account_id = a.account_id AND e.id = a.expense_id
                               WHERE a.account_id = pr.account_id AND a.project_id = pr.id AND a.status = 'ACTIVE' AND e.status = 'ACTIVE' AND e.expense_date <= :cutoff) ex ON TRUE
            LEFT JOIN LATERAL (SELECT COALESCE(SUM(c.expected_amount), 0) AS committed FROM project_commitments c
                               WHERE c.account_id = pr.account_id AND c.project_id = pr.id AND c.status IN ('PLANNED', 'COMMITTED')) com ON TRUE
            LEFT JOIN LATERAL (SELECT COALESCE(SUM(f.planned_amount), 0) AS planned FROM project_financing_plans f
                               WHERE f.account_id = pr.account_id AND f.project_id = pr.id AND f.status = 'ACTIVE') fin ON TRUE
            WHERE pr.account_id = :accountId
            ORDER BY pr.id
            """);

    static final SqlSheet RECURRENCIAS = new SqlSheet("Recurrencias", List.of(
            Col.text("Descripción", 34), Col.en("Tipo", 10), Col.money("Monto"), Col.en("Frecuencia", 14), Col.text("Día", 16), Col.date("Inicio"), Col.date("Fin"), Col.en("Estado", 12),
            Col.text("Categoría", 24), Col.text("Medio de pago", 22), Col.text("Cuenta financiera", 24), Col.text("Participante", 22),
            Col.date("Próxima ocurrencia desde el corte"), Col.num("Ocurrencias pendientes desde el corte"), Col.en("Fiabilidad", 14)),
            """
            SELECT r.description, r.kind, r.amount, r.frequency, r.day_spec, r.start_on, r.end_on, r.state, c.name, pm.name, fa.name, p.display_name,
                   o.next_on, COALESCE(o.pending, 0), 'ESTIMATED'
            FROM recurrence_rules r
            LEFT JOIN categories c ON c.account_id = r.account_id AND c.id = r.category_id
            LEFT JOIN payment_methods pm ON pm.account_id = r.account_id AND pm.id = r.payment_method_id
            LEFT JOIN financial_accounts fa ON fa.account_id = r.account_id AND fa.id = r.financial_account_id
            LEFT JOIN participants p ON p.id = r.participant_id
            LEFT JOIN LATERAL (SELECT MIN(x.scheduled_on) AS next_on, COUNT(*) AS pending FROM recurrence_occurrences x
                               WHERE x.account_id = r.account_id AND x.rule_id = r.id AND x.state IN ('PLANNED', 'DUE') AND x.scheduled_on >= :cutoff) o ON TRUE
            WHERE r.account_id = :accountId
            ORDER BY r.id
            """);

    static final SqlSheet COMPROMISOS = new SqlSheet("Compromisos futuros", List.of(
            Col.en("Tipo", 26), Col.text("Referencia", 34), Col.date("Fecha"), Col.money("Monto"), Col.text("Detalle", 50), Col.en("Fiabilidad", 14)),
            """
            SELECT x.kind, x.ref, x.dt, x.amount, x.detail, x.reliab FROM (
              SELECT 'CARD_DUE' AS kind, fa.name AS ref, o.due_date AS dt, o.estimated_pending AS amount,
                     'Pago estimado pendiente del extracto con corte ' || o.cut_date || CASE WHEN o.minimum_known THEN '; pago mínimo ' || o.minimum_payment ELSE '; pago mínimo desconocido' END AS detail,
                     'ESTIMATED' AS reliab
              FROM v_card_obligations o JOIN financial_accounts fa ON fa.account_id = o.account_id AND fa.id = o.financial_account_id
              WHERE o.account_id = :accountId AND o.due_date >= :cutoff AND o.estimated_pending > 0
              UNION ALL
              SELECT 'RECURRENCE', r.description, x.scheduled_on, x.amount, 'Recurrencia de ' || CASE WHEN r.kind = 'INCOME' THEN 'ingreso' ELSE 'gasto' END, 'ESTIMATED'
              FROM recurrence_occurrences x JOIN recurrence_rules r ON r.account_id = x.account_id AND r.id = x.rule_id
              WHERE x.account_id = :accountId AND x.state IN ('PLANNED', 'DUE') AND x.scheduled_on >= :cutoff AND r.state = 'ACTIVE'
              UNION ALL
              SELECT 'DEBT_INSTALLMENT_PLAN', d.name, make_date(bi.period_year, bi.period_month, 1), bi.expected_amount - bi.paid_amount,
                     'Cuota presupuestada del período ' || bi.period_year || '-' || lpad(bi.period_month::text, 2, '0'), 'ESTIMATED'
              FROM budget_impacts bi JOIN debts d ON d.account_id = bi.account_id AND d.id = bi.debt_id
              WHERE bi.account_id = :accountId AND bi.status = 'ACTIVE' AND bi.expected_amount > bi.paid_amount
                AND make_date(bi.period_year, bi.period_month, 1) >= date_trunc('month', CAST(:cutoff AS date))::date
              UNION ALL
              SELECT 'DEBT_END', d.name, d.end_date, d.remaining_amount - COALESCE(ch.after_cutoff, 0),
                     'Fecha de fin de la deuda; monto = capital pendiente a la fecha de corte', 'CONFIRMED'
              FROM debts d
              LEFT JOIN (SELECT debt_id, SUM(delta) AS after_cutoff FROM v_debt_principal_changes WHERE account_id = :accountId AND change_date > :cutoff GROUP BY debt_id) ch ON ch.debt_id = d.id
              WHERE d.account_id = :accountId AND d.state = 'ACTIVE' AND d.end_date >= :cutoff
              UNION ALL
              SELECT 'FUND_TARGET', f.name, f.target_date, f.target_amount,
                     'Meta del fondo (precisión de fecha: ' || f.target_date_precision || ')', CASE WHEN f.target_date_precision = 'EXACT' THEN 'CONFIRMED' ELSE 'ESTIMATED' END
              FROM funds f WHERE f.account_id = :accountId AND f.state = 'ACTIVE' AND f.target_date >= :cutoff
              UNION ALL
              SELECT 'PROJECT_COMMITMENT', pr.name || ' - ' || c.description, c.expected_date, c.expected_amount, 'Compromiso de proyecto en estado ' || c.status, 'ESTIMATED'
              FROM project_commitments c JOIN projects pr ON pr.account_id = c.account_id AND pr.id = c.project_id
              WHERE c.account_id = :accountId AND c.status IN ('PLANNED', 'COMMITTED') AND c.expected_date >= :cutoff
            ) x ORDER BY x.dt, x.kind, x.ref
            """);

    static final SqlSheet CATEGORIAS = new SqlSheet("Categorías", List.of(
            Col.text("Categoría", 30), Col.text("Categoría padre", 30), Col.en("Tipo", 12), Col.en("Estado", 12), Col.text("Descripción", 40)),
            """
            SELECT c.name, pc.name, c.type, c.status, c.description
            FROM categories c LEFT JOIN categories pc ON pc.account_id = c.account_id AND pc.id = c.parent_category_id
            WHERE c.account_id = :accountId ORDER BY c.type, COALESCE(pc.name, c.name), c.name
            """);

    static final SqlSheet MEDIOS_PAGO = new SqlSheet("Medios de pago", List.of(
            Col.text("Medio de pago", 30), Col.en("Tipo", 20), Col.en("Estado", 12), Col.text("Cuenta financiera vinculada", 28), Col.text("Descripción", 40)),
            """
            SELECT pm.name, pm.type, pm.status, fa.name, pm.description
            FROM payment_methods pm
            LEFT JOIN payment_method_account_links l ON l.account_id = pm.account_id AND l.payment_method_id = pm.id AND l.status = 'ACTIVE'
                 AND l.effective_from <= :cutoff AND (l.effective_to IS NULL OR l.effective_to >= :cutoff)
            LEFT JOIN financial_accounts fa ON fa.account_id = l.account_id AND fa.id = l.financial_account_id
            WHERE pm.account_id = :accountId ORDER BY pm.name, pm.id
            """);

    static final SqlSheet PARTICIPANTES = new SqlSheet("Participantes", List.of(
            Col.text("Participante", 30), Col.en("Rol en la cuenta", 16), Col.en("Estado en la cuenta", 16), Col.date("Fecha de ingreso")),
            """
            SELECT p.display_name, ap.role, ap.status, CAST(ap.joined_at AS date)
            FROM account_participants ap JOIN participants p ON p.id = ap.participant_id
            WHERE ap.account_id = :accountId ORDER BY p.display_name, p.id
            """);

    /** Presupuestos se arman en Java (gasto oficial por subpresupuesto) y los demás con SQL, en el orden de las hojas del libro. */
    static List<SqlSheet> afterBudgets() {
        return List.of(DEUDAS, PAGOS_DEUDAS, DESEMBOLSOS_DEUDAS, CUENTAS_POR_COBRAR, COBROS);
    }
}
