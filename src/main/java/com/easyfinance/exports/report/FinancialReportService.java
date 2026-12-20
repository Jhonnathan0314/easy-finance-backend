package com.easyfinance.exports.report;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.assets.application.service.AssetValuationReader;
import com.easyfinance.budgets.application.port.in.GetBudgetPort;
import com.easyfinance.cards.application.response.SimpleCardViews.CardView;
import com.easyfinance.cards.application.usecase.SimpleCardQueryUseCase;
import com.easyfinance.budgets.application.response.BudgetDetailResponse;
import com.easyfinance.exports.shared.ExportRequestException;
import com.easyfinance.financialflows.application.response.FlowViews.FinancialFlowsView;
import com.easyfinance.financialflows.application.usecase.FinancialFlowsUseCase;
import com.easyfinance.liquidity.application.response.LiquidityViews.BalanceView;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.application.usecase.LiquidityQueryUseCase;
import com.easyfinance.networth.application.response.NetWorthViews.AssetLine;
import com.easyfinance.networth.application.response.NetWorthViews.NetWorthView;
import com.easyfinance.networth.application.usecase.NetWorthUseCase;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.shared.application.BusinessClock;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Informe financiero general (xlsx de solo consulta). Construye el libro con SXSSF (ventana pequeña, hojas en archivos temporales), leyendo con cursores
 * (fetchSize) dentro de UNA transacción de lectura consistente, y reutilizando los servicios oficiales de lectura (liquidez, patrimonio, flujos, presupuestos,
 * activos) para todo saldo o total calculado. No modifica ningún otro módulo.
 */
@Service
public class FinancialReportService {

    private static final Logger log = LoggerFactory.getLogger(FinancialReportService.class);
    static final int FETCH_SIZE = 1000;

    private final NamedParameterJdbcTemplate named;
    private final PlatformTransactionManager txManager;
    private final AccountAuthorizationService auth;
    private final CurrentUserProvider currentUser;
    private final BusinessClock clock;
    private final LiquidityQueryUseCase liquidity;
    private final NetWorthUseCase netWorth;
    private final FinancialFlowsUseCase flows;
    private final GetBudgetPort budgets;
    private final AssetValuationReader assetReader;
    private final AuditEventPort audit;
    private final ExportConcurrencyGuard guard;
    private final SimpleCardQueryUseCase cards;
    private final PeriodResolutionService periods;

    public FinancialReportService(JdbcTemplate jdbc, PlatformTransactionManager txManager, AccountAuthorizationService auth, CurrentUserProvider currentUser,
                                  BusinessClock clock, LiquidityQueryUseCase liquidity, NetWorthUseCase netWorth, FinancialFlowsUseCase flows, GetBudgetPort budgets,
                                  AssetValuationReader assetReader, AuditEventPort audit, ExportConcurrencyGuard guard, SimpleCardQueryUseCase cards, PeriodResolutionService periods) {
        JdbcTemplate cursorJdbc = new JdbcTemplate(jdbc.getDataSource());
        cursorJdbc.setFetchSize(FETCH_SIZE);
        this.named = new NamedParameterJdbcTemplate(cursorJdbc);
        this.txManager = txManager;
        this.auth = auth;
        this.currentUser = currentUser;
        this.clock = clock;
        this.liquidity = liquidity;
        this.netWorth = netWorth;
        this.flows = flows;
        this.budgets = budgets;
        this.assetReader = assetReader;
        this.audit = audit;
        this.guard = guard;
        this.cards = cards;
        this.periods = periods;
    }

    /** Valida, reserva cupo, construye el libro y registra la auditoría. El llamador debe cerrar el handle (libera cupo y temporales). */
    public ReportHandle generate(Long accountId, LocalDate from, LocalDate to) {
        CurrentUser user = currentUser.currentUser().orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
        auth.requireActiveAdminForActiveAccount(accountId, user.participantId());
        if (from != null && to != null && from.isAfter(to)) {
            throw new ExportRequestException("EXPORT_RANGE_INVALID", "La fecha 'desde' no puede ser posterior a la fecha 'hasta'.");
        }
        LocalDate today = clock.today();
        LocalDate cutoff = to == null || to.isAfter(today) ? today : to;
        ReportContext ctx = new ReportContext(accountId, from, to, cutoff, today);
        Runnable release = guard.acquire(accountId);
        SXSSFWorkbook wb = new SXSSFWorkbook(100);
        wb.setCompressTempFiles(true);
        try {
            Map<String, Long> counts = new TransactionTemplate(txManager, readConsistent()).execute(status -> build(wb, ctx, user));
            return new ReportHandle(wb, release, filename(today, from, to), counts);
        } catch (RuntimeException ex) {
            try {
                wb.dispose();
                wb.close();
            } catch (Exception ignored) {
                // sin más que liberar
            }
            release.run();
            throw ex;
        }
    }

    private static TransactionDefinition readConsistent() {
        org.springframework.transaction.support.DefaultTransactionDefinition def = new org.springframework.transaction.support.DefaultTransactionDefinition();
        def.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return def;
    }

    static String filename(LocalDate today, LocalDate from, LocalDate to) {
        StringBuilder sb = new StringBuilder("easy-finance-informe-financiero-").append(today);
        if (from != null || to != null) {
            sb.append('_').append(from == null ? "inicio" : from.toString()).append('_').append(to == null ? "hoy" : to.toString());
        }
        return sb.append(".xlsx").toString();
    }

    // ------------------------------------------------------------------ construcción

    private Map<String, Long> build(SXSSFWorkbook wb, ReportContext ctx, CurrentUser user) {
        SheetSink.Styles styles = new SheetSink.Styles(wb);
        SummarySheet summary = new SummarySheet(wb, styles);
        MapSqlParameterSource params = params(ctx);
        Map<String, Long> counts = new LinkedHashMap<>();
        List<String> truncated = new ArrayList<>();
        List<String> notes = new ArrayList<>();

        // 1) movimientos
        String windows = ReportSheets.windowsTable(incomeWindows(ctx));
        sqlSheet(wb, styles, ReportSheets.ingresos(windows), params, counts, truncated);
        sqlSheet(wb, styles, ReportSheets.GASTOS, params, counts, truncated);
        budgetsSheet(wb, styles, ctx, counts, truncated, notes);
        sqlSheet(wb, styles, ReportSheets.DEUDAS, params, counts, truncated);
        for (SqlSheet sheet : List.of(ReportSheets.PAGOS_DEUDAS, ReportSheets.DESEMBOLSOS_DEUDAS, ReportSheets.CUENTAS_POR_COBRAR, ReportSheets.COBROS)) {
            sqlSheet(wb, styles, sheet, params, counts, truncated);
        }
        CardTotals cardTotals = cardsSheet(wb, styles, ctx, params, counts, truncated, notes);
        for (SqlSheet sheet : List.of(ReportSheets.EXTRACTOS_TARJETA, ReportSheets.MOVIMIENTOS_TARJETA, ReportSheets.CIERRES_TARJETA)) {
            sqlSheet(wb, styles, sheet, params, counts, truncated);
        }
        financialAccountsSheet(wb, styles, ctx, params, counts, truncated, notes);
        sqlSheet(wb, styles, ReportSheets.TRANSFERENCIAS, params, counts, truncated);
        sqlSheet(wb, styles, ReportSheets.CONCILIACIONES, params, counts, truncated);
        sqlSheet(wb, styles, ReportSheets.FONDOS, params, counts, truncated);
        sqlSheet(wb, styles, ReportSheets.APORTES_FONDOS, params, counts, truncated);
        NetWorthView nw = loadNetWorth(ctx, notes);
        List<AssetValuationReader.Point> points = loadAssetPoints(ctx, notes);
        assetsSheet(wb, styles, ctx, params, nw, counts, truncated);
        sqlSheet(wb, styles, ReportSheets.VALORACIONES, params, counts, truncated);
        sqlSheet(wb, styles, ReportSheets.CAPITALIZACIONES_VENTAS, params, counts, truncated);
        linkedDebtsSheet(wb, styles, params, points, counts, truncated);
        netWorthSheet(wb, styles, ctx, nw, counts, truncated);
        sqlSheet(wb, styles, ReportSheets.PROYECTOS, params, counts, truncated);
        sqlSheet(wb, styles, ReportSheets.RECURRENCIAS, params, counts, truncated);
        sqlSheet(wb, styles, ReportSheets.COMPROMISOS, params, counts, truncated);
        sqlSheet(wb, styles, ReportSheets.CATEGORIAS, params, counts, truncated);
        sqlSheet(wb, styles, ReportSheets.MEDIOS_PAGO, params, counts, truncated);
        sqlSheet(wb, styles, ReportSheets.PARTICIPANTES, params, counts, truncated);

        String accountName = named.queryForObject("SELECT name FROM accounts WHERE id = :accountId", params, String.class);
        if (nw != null && nw.components().cardLiabilities() != null && nw.components().cardLiabilities().compareTo(cardTotals.debt()) != 0) {
            notes.add("La deuda de tarjetas del Patrimonio (" + nw.components().cardLiabilities().toPlainString() + ") difiere de la del módulo Tarjetas (" + cardTotals.debt().toPlainString()
                    + "): usan fuentes distintas; la hoja «Tarjetas de crédito» sigue al módulo Tarjetas.");
        }
        Totals totals = totals(ctx, params, notes, windows);
        summary.fill(ctx, accountName, totals, nw, cardTotals, counts, truncated, notes);
        counts.put("Resumen", 1L);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("from", ctx.from() == null ? null : ctx.from().toString());
        metadata.put("to", ctx.to() == null ? null : ctx.to().toString());
        metadata.put("cutoff", ctx.cutoff().toString());
        metadata.put("sheets", new ArrayList<>(counts.keySet()));
        metadata.put("rowCounts", new LinkedHashMap<>(counts));
        metadata.put("truncatedSheets", truncated);
        audit.record(new AuditEvent("FINANCIAL_REPORT_EXPORTED", "FINANCIAL_REPORT", ctx.accountId(), ctx.accountId(), user.userId(), user.participantId(), metadata, null, null));
        return counts;
    }

    /** Ventanas contiguas de los períodos financieros (resolver operativo de la cuenta) que cubren todas las fechas de ingresos y todas las etiquetas explícitas. */
    private List<ResolvedPeriod> incomeWindows(ReportContext ctx) {
        PeriodResolver resolver = periods.operative(ctx.accountId());
        var r = named.queryForMap("SELECT MIN(income_date) AS d0, MAX(income_date) AS d1, MIN(assigned_period_year * 12 + assigned_period_month - 1) AS l0, "
                + "MAX(assigned_period_year * 12 + assigned_period_month - 1) AS l1 FROM incomes WHERE account_id = :accountId", new MapSqlParameterSource("accountId", ctx.accountId()));
        YearMonth first = resolver.labelOf(ctx.today());
        YearMonth last = first;
        if (r.get("d0") != null) {
            first = min(first, com.easyfinance.income.domain.model.IncomePeriodRule.automaticLabel(((java.sql.Date) r.get("d0")).toLocalDate()));
            last = max(last, com.easyfinance.income.domain.model.IncomePeriodRule.automaticLabel(((java.sql.Date) r.get("d1")).toLocalDate()));
        }
        if (r.get("l0") != null) {
            first = min(first, YearMonth.of(0, 1).plusMonths(((Number) r.get("l0")).longValue()));
            last = max(last, YearMonth.of(0, 1).plusMonths(((Number) r.get("l1")).longValue()));
        }
        return resolver.range(first, last);
    }

    private static YearMonth min(YearMonth a, YearMonth b) {
        return a.isBefore(b) ? a : b;
    }

    private static YearMonth max(YearMonth a, YearMonth b) {
        return a.isAfter(b) ? a : b;
    }

    private static MapSqlParameterSource params(ReportContext ctx) {
        return new MapSqlParameterSource()
                .addValue("accountId", ctx.accountId())
                .addValue("from", ctx.from() == null ? null : java.sql.Date.valueOf(ctx.from()), Types.DATE)
                .addValue("to", ctx.to() == null ? null : java.sql.Date.valueOf(ctx.to()), Types.DATE)
                .addValue("cutoff", java.sql.Date.valueOf(ctx.cutoff()), Types.DATE)
                .addValue("today", java.sql.Date.valueOf(ctx.today()), Types.DATE);
    }

    private void sqlSheet(SXSSFWorkbook wb, SheetSink.Styles styles, SqlSheet def, MapSqlParameterSource params, Map<String, Long> counts, List<String> truncated) {
        SheetSink sink = new SheetSink(wb, styles, def.name(), def.cols());
        List<Col> cols = def.cols();
        int n = cols.size();
        named.query(def.sql(), params, (RowCallbackHandler) rs -> {
            Object[] row = new Object[n];
            for (int i = 0; i < n; i++) {
                row[i] = switch (cols.get(i).type()) {
                    case DATE -> rs.getDate(i + 1);
                    case MONEY, PERCENT -> rs.getBigDecimal(i + 1);
                    case INT -> rs.getObject(i + 1);
                    default -> rs.getString(i + 1);
                };
            }
            sink.row(row);
        });
        finish(sink, counts, truncated);
    }

    private static void finish(SheetSink sink, Map<String, Long> counts, List<String> truncated) {
        sink.finish();
        counts.put(sink.name(), sink.dataRows());
        if (sink.truncated()) {
            truncated.add(sink.name());
        }
    }

    // ------------------------------------------------------------------ hojas con servicios oficiales

    private void budgetsSheet(SXSSFWorkbook wb, SheetSink.Styles styles, ReportContext ctx, Map<String, Long> counts, List<String> truncated, List<String> notes) {
        List<Col> cols = List.of(Col.num("Año"), Col.num("Mes"), Col.text("Período", 12), Col.en("Tipo de período", 16), Col.date("Inicio del período"), Col.date("Fin del período"),
                Col.text("Presupuesto", 28), Col.en("Estado del presupuesto", 14), Col.text("Subpresupuesto", 28), Col.text("Categoría", 26), Col.text("Participante", 22),
                Col.text("Deuda vinculada", 26), Col.en("Origen", 14), Col.en("Estado del subpresupuesto", 14), Col.money("Planeado"), Col.money("Gastado (oficial)"),
                Col.money("Diferencia"), Col.pct("Ejecución"));
        SheetSink sink = new SheetSink(wb, styles, "Presupuestos", cols);
        Map<Long, String> categories = lookup("SELECT c.id, COALESCE(pc.name || ' > ', '') || c.name FROM categories c LEFT JOIN categories pc ON pc.account_id = c.account_id AND pc.id = c.parent_category_id WHERE c.account_id = :accountId", ctx);
        Map<Long, String> participants = lookup("SELECT p.id, p.display_name FROM participants p JOIN account_participants ap ON ap.participant_id = p.id WHERE ap.account_id = :accountId", ctx);
        Map<Long, String> debts = lookup("SELECT id, name FROM debts WHERE account_id = :accountId", ctx);
        String sql = """
                SELECT b.year, b.month, b.period_type FROM budgets b
                WHERE b.account_id = :accountId
                  AND (CAST(:from AS date) IS NULL OR COALESCE(b.period_end, (make_date(b.year, b.month, 1) + INTERVAL '1 month - 1 day')::date) >= :from)
                  AND (CAST(:to AS date) IS NULL OR COALESCE(b.period_start, make_date(b.year, b.month, 1)) <= :to)
                ORDER BY b.year, b.month, b.id
                """;
        List<Object[]> keys = new ArrayList<>();
        named.query(sql, params(ctx), (RowCallbackHandler) rs -> keys.add(new Object[]{rs.getInt(1), rs.getInt(2), rs.getString(3)}));
        for (Object[] key : keys) {
            PeriodType type = key[2] == null ? null : PeriodType.valueOf((String) key[2]);
            BudgetDetailResponse detail;
            try {
                detail = budgets.getBudget(ctx.accountId(), (Integer) key[0], (Integer) key[1], type);
            } catch (RuntimeException ex) {
                log.warn("Informe: presupuesto {}-{} no disponible ({})", key[0], key[1], ex.getClass().getSimpleName());
                notes.add("El presupuesto " + key[0] + "-" + key[1] + " no pudo leerse y se omitió.");
                continue;
            }
            var b = detail.budget();
            String period = b.year() + "-" + String.format("%02d", b.month());
            if (detail.subBudgets().isEmpty()) {
                sink.row(b.year(), b.month(), period, b.periodType(), b.periodStart(), b.periodEnd(), b.name(), b.status(), null, null, null, null, null, null, null, null, null, null);
            }
            for (var sb : detail.subBudgets()) {
                BigDecimal planned = sb.plannedAmount();
                BigDecimal spent = sb.spentAmount();
                sink.row(b.year(), b.month(), period, b.periodType(), b.periodStart(), b.periodEnd(), b.name(), b.status(), sb.name(),
                        sb.categoryId() == null ? null : categories.get(sb.categoryId()), sb.participantId() == null ? null : participants.get(sb.participantId()),
                        sb.debtId() == null ? null : debts.get(sb.debtId()), sb.sourceType(), sb.status(), planned, spent,
                        planned == null || spent == null ? null : planned.subtract(spent),
                        planned != null && spent != null && planned.signum() > 0 ? spent.divide(planned, 6, java.math.RoundingMode.HALF_UP) : null);
            }
        }
        finish(sink, counts, truncated);
    }

    private Map<Long, String> lookup(String sql, ReportContext ctx) {
        Map<Long, String> out = new HashMap<>();
        named.query(sql, params(ctx), (RowCallbackHandler) rs -> out.put(rs.getLong(1), rs.getString(2)));
        return out;
    }

    private static String reliability(BalanceView v) {
        if (v == null || v.computedBalance() == null || !"OK".equals(v.status())) {
            return "UNKNOWN";
        }
        return "COMPLETE".equals(v.completeness()) ? "CONFIRMED" : "PARTIAL";
    }

    static String warningText(String code) {
        return switch (code) {
            case "ACCOUNT_NOT_INITIALIZED" -> "Cuenta sin saldo inicial";
            case "COVERAGE_BEFORE_OPENING" -> "La fecha es anterior al saldo inicial";
            case "UNASSIGNED_MOVEMENTS" -> "Hay movimientos sin cuenta financiera asignada";
            case "UNDATED_FINANCING_MOVEMENTS" -> "Hay movimientos de financiación sin fecha exacta";
            case "UNRESOLVED_CASH_REFERENCE" -> "Hay referencias de caja sin resolver";
            default -> code;
        };
    }

    private BalanceView balanceOrNull(ReportContext ctx, long financialAccountId, List<String> notes, String name) {
        // the cutoff before the opening has no balance: check it BEFORE calling the service, whose exception would leave the shared transaction rollback-only
        LocalDate opening = named.getJdbcTemplate().queryForList("SELECT balance_date FROM financial_account_opening_balances WHERE account_id = ? AND financial_account_id = ? AND status = 'ACTIVE'",
                java.sql.Date.class, ctx.accountId(), financialAccountId).stream().findFirst().map(java.sql.Date::toLocalDate).orElse(null);
        if (opening != null && ctx.cutoff().isBefore(opening)) {
            notes.add("Cuenta financiera «" + name + "»: saldo desconocido a la fecha de corte (ASOF_BEFORE_OPENING).");
            return null;
        }
        try {
            return liquidity.balance(ctx.accountId(), financialAccountId, ctx.cutoff());
        } catch (BusinessRuleViolationException ex) {
            notes.add("Cuenta financiera «" + name + "»: saldo desconocido a la fecha de corte (" + ex.code() + ").");
            return null;
        }
    }

    private void financialAccountsSheet(SXSSFWorkbook wb, SheetSink.Styles styles, ReportContext ctx, MapSqlParameterSource params, Map<String, Long> counts,
                                        List<String> truncated, List<String> notes) {
        List<Col> cols = List.of(Col.text("Cuenta financiera", 28), Col.en("Tipo", 18), Col.text("Titular", 22), Col.en("Estado", 12), Col.date("Fecha del saldo inicial"),
                Col.money("Saldo inicial"), Col.money("Entradas"), Col.money("Salidas"), Col.money("Transferencias recibidas"), Col.money("Transferencias enviadas"),
                Col.money("Cargos de tarjeta"), Col.money("Pagos de tarjeta"), Col.money("Saldo a la fecha de corte (tarjetas: deuda)"), Col.num("Movimientos sin asignar"),
                Col.en("Fiabilidad", 14), Col.text("Observaciones", 50));
        SheetSink sink = new SheetSink(wb, styles, "Cuentas financieras", cols);
        List<Object[]> accounts = new ArrayList<>();
        named.query("""
                SELECT fa.id, fa.name, fa.kind, p.display_name, fa.status FROM financial_accounts fa
                LEFT JOIN participants p ON p.id = fa.owner_participant_id WHERE fa.account_id = :accountId ORDER BY fa.id
                """, params, (RowCallbackHandler) rs -> accounts.add(new Object[]{rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)}));
        for (Object[] a : accounts) {
            BalanceView v = balanceOrNull(ctx, (Long) a[0], notes, (String) a[1]);
            String obs = v == null ? "Saldo desconocido a la fecha de corte" : observations(v);
            sink.row(a[1], a[2], a[3], a[4], v == null ? null : v.balanceDate(), v == null ? null : v.openingAmount(), v == null ? null : v.inflows(), v == null ? null : v.outflows(),
                    v == null ? null : v.transfersIn(), v == null ? null : v.transfersOut(), v == null ? null : v.charges(), v == null ? null : v.payments(),
                    v == null ? null : v.computedBalance(), v == null || v.unassigned() == null ? null : v.unassigned().count(), reliability(v), obs);
        }
        finish(sink, counts, truncated);
    }

    private static String observations(BalanceView v) {
        List<String> parts = new ArrayList<>();
        if (!"OK".equals(v.status())) {
            parts.add("Cuenta sin saldo inicial: saldo desconocido");
        }
        if (v.limitations() != null) {
            for (Warning w : v.limitations()) {
                parts.add(warningText(w.code()));
            }
        }
        if (v.dataWarnings() != null) {
            for (Warning w : v.dataWarnings()) {
                parts.add(warningText(w.code()));
            }
        }
        return parts.isEmpty() ? null : String.join("; ", parts.stream().distinct().toList());
    }

    /** Totales de tarjetas activas del módulo Tarjetas (fuente operativa); {@code reliability} es la peor de las tarjetas activas. */
    record CardTotals(int active, BigDecimal debt, BigDecimal limit, BigDecimal available, int withoutLimit, String reliability, String note) {
    }

    /**
     * Hoja de tarjetas alimentada por la FUENTE OPERATIVA vigente: {@link SimpleCardQueryUseCase#overview} (la misma lectura del endpoint oficial
     * {@code GET /cards/simple}: medios de pago tipo tarjeta ACTIVOS, con o sin cuenta financiera vinculada, términos {@code card_terms} vigentes y deuda
     * de los gastos con tarjeta). Las tarjetas inactivas se listan sin cifras y no suman en ningún total.
     */
    private CardTotals cardsSheet(SXSSFWorkbook wb, SheetSink.Styles styles, ReportContext ctx, MapSqlParameterSource params, Map<String, Long> counts, List<String> truncated,
                                  List<String> notes) {
        List<Col> cols = List.of(Col.text("Tarjeta", 26), Col.text("Titular", 22), Col.text("Cuenta financiera vinculada", 26), Col.en("Estado", 12), Col.money("Cupo aprobado"),
                Col.pct("Tasa efectiva anual"), Col.pct("Tasa mensual"), Col.pct("Tasa de mora"), Col.en("Regla de corte", 16), Col.num("Día de corte"), Col.en("Regla de pago", 16),
                Col.num("Días para pagar"), Col.num("Día de pago"), Col.money("Deuda a la fecha de corte"), Col.money("Dinero reservado"), Col.money("Pendiente por reservar"),
                Col.money("Cupo disponible"), Col.money("Próximo pago exigible"), Col.date("Fecha del próximo pago exigible"), Col.money("Pago del ciclo abierto"),
                Col.date("Fecha de pago del ciclo abierto"), Col.date("Próximo corte"), Col.en("Fiabilidad", 14), Col.text("Observaciones", 50));
        SheetSink sink = new SheetSink(wb, styles, "Tarjetas de crédito", cols);
        Map<Long, String> financialAccounts = lookup("SELECT id, name FROM financial_accounts WHERE account_id = :accountId", ctx);
        // detalle de condiciones (tasas y reglas) con el mismo criterio de vigencia que el módulo Tarjetas
        Map<Long, Object[]> terms = new HashMap<>();
        named.query("""
                SELECT pm.id, t.ea_rate / 100.0, t.monthly_rate / 100.0, t.default_rate / 100.0, t.cut_rule, t.due_rule, t.due_days
                FROM payment_methods pm
                LEFT JOIN LATERAL (SELECT l.financial_account_id FROM payment_method_account_links l WHERE l.account_id = pm.account_id AND l.payment_method_id = pm.id
                                   AND l.status = 'ACTIVE' AND l.effective_to IS NULL ORDER BY l.id DESC LIMIT 1) l ON TRUE
                JOIN LATERAL (SELECT * FROM card_terms x WHERE x.account_id = pm.account_id AND x.status = 'ACTIVE' AND x.effective_to IS NULL
                              AND (x.payment_method_id = pm.id OR (x.payment_method_id IS NULL AND x.financial_account_id = l.financial_account_id))
                              ORDER BY CASE WHEN x.payment_method_id = pm.id THEN 0 ELSE 1 END, x.effective_from DESC, x.id DESC LIMIT 1) t ON TRUE
                WHERE pm.account_id = :accountId AND pm.type = 'CREDIT_CARD'
                """, params, (RowCallbackHandler) rs -> terms.put(rs.getLong(1), new Object[]{rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getString(5), rs.getString(6), rs.getObject(7)}));

        List<CardView> active = cards.overview(ctx.accountId(), ctx.cutoff()).cards();
        BigDecimal debt = BigDecimal.ZERO;
        BigDecimal limitSum = BigDecimal.ZERO;
        BigDecimal availableSum = BigDecimal.ZERO;
        int withoutLimit = 0;
        String worst = "CONFIRMED";
        for (CardView c : active) {
            Object[] t = terms.getOrDefault(c.paymentMethodId(), new Object[6]);
            BigDecimal available = c.creditLimit() == null ? null : c.creditLimit().subtract(c.debtTotal());
            List<String> obs = new ArrayList<>();
            String rel = "CONFIRMED";
            if (c.financialAccountId() == null) {
                obs.add("Sin cuenta financiera vinculada: la deuda sale de los gastos con esta tarjeta");
            }
            if (c.creditLimit() == null) {
                withoutLimit++;
                rel = "PARTIAL";
                obs.add("Sin cupo configurado: el cupo disponible es desconocido");
            } else {
                limitSum = limitSum.add(c.creditLimit());
                availableSum = availableSum.add(available);
            }
            if (!c.configured()) {
                rel = "PARTIAL";
                obs.add("Sin día de corte o de pago configurado: no hay próximos pagos");
            }
            if (!c.debtHistoricalExact()) {
                rel = "PARTIAL";
                obs.addAll(c.limitations());
            }
            if (available != null && available.signum() < 0) {
                obs.add("La deuda supera el cupo aprobado");
            }
            debt = debt.add(c.debtTotal());
            worst = worse(worst, rel);
            Object cutRule = t[3];
            sink.row(c.name(), c.ownerName(), c.financialAccountId() == null ? "Sin cuenta vinculada" : financialAccounts.get(c.financialAccountId()), "ACTIVE", c.creditLimit(),
                    t[0], t[1], t[2], cutRule, c.cutDay(), t[4], t[5], c.paymentDay(), c.debtTotal(), c.reserved(), c.pendingToReserve(), available, c.nextPayment(), c.nextPaymentDate(),
                    c.openCyclePayment(), c.paymentDate(), c.nextCut(), rel, obs.isEmpty() ? null : String.join("; ", obs));
        }
        // tarjetas no activas: se listan sin cifras (no suman)
        named.query("""
                SELECT pm.name, pm.status, fa.name, p.display_name FROM payment_methods pm
                LEFT JOIN LATERAL (SELECT l.financial_account_id FROM payment_method_account_links l WHERE l.account_id = pm.account_id AND l.payment_method_id = pm.id
                                   ORDER BY CASE WHEN l.status = 'ACTIVE' THEN 0 ELSE 1 END, l.id DESC LIMIT 1) l ON TRUE
                LEFT JOIN financial_accounts fa ON fa.account_id = pm.account_id AND fa.id = l.financial_account_id
                LEFT JOIN participants p ON p.id = fa.owner_participant_id
                WHERE pm.account_id = :accountId AND pm.type = 'CREDIT_CARD' AND pm.status <> 'ACTIVE' ORDER BY pm.id
                """, params, (RowCallbackHandler) rs -> {
            Object[] r = new Object[cols.size()];
            r[0] = rs.getString(1);
            r[1] = rs.getString(4);
            r[2] = rs.getString(3) == null ? "Sin cuenta vinculada" : rs.getString(3);
            r[3] = rs.getString(2);
            r[cols.size() - 1] = "Tarjeta no activa: se lista sin cifras y no suma en los totales";
            sink.row(r);
        });
        finish(sink, counts, truncated);
        String note = null;
        if (withoutLimit > 0) {
            note = withoutLimit + " tarjeta(s) activa(s) sin cupo configurado: no entran en el cupo total ni en el disponible.";
            notes.add(note);
        }
        return new CardTotals(active.size(), debt, limitSum, availableSum, withoutLimit, worst, note);
    }

    private static String worse(String a, String b) {
        return "PARTIAL".equals(a) || "PARTIAL".equals(b) ? "PARTIAL" : "CONFIRMED";
    }

    private NetWorthView loadNetWorth(ReportContext ctx, List<String> notes) {
        try {
            return netWorth.netWorth(ctx.accountId(), ctx.cutoff());
        } catch (BusinessRuleViolationException ex) {
            notes.add("Patrimonio no disponible a la fecha de corte (" + ex.code() + ").");
            return null;
        }
    }

    private List<AssetValuationReader.Point> loadAssetPoints(ReportContext ctx, List<String> notes) {
        try {
            return assetReader.at(ctx.accountId(), ctx.cutoff());
        } catch (BusinessRuleViolationException ex) {
            notes.add("Activos no disponibles a la fecha de corte (" + ex.code() + ").");
            return List.of();
        }
    }

    private void assetsSheet(SXSSFWorkbook wb, SheetSink.Styles styles, ReportContext ctx, MapSqlParameterSource params, NetWorthView nw, Map<String, Long> counts, List<String> truncated) {
        List<Col> cols = List.of(Col.text("Activo", 30), Col.en("Tipo", 22), Col.en("Alcance", 12), Col.text("Titular", 22), Col.en("Estado", 12), Col.date("Fecha de adquisición"),
                Col.en("Precisión de la fecha", 14), Col.money("Costo de adquisición declarado"), Col.money("Valor comercial a la fecha de corte"), Col.pct("Participación"),
                Col.money("Valor atribuible"), Col.money("Mejoras desde la última valoración"), Col.money("Inversión aún sin valorar"), Col.money("Costo base"),
                Col.money("Deuda vinculada pendiente (asignada)"), Col.money("Patrimonio neto del activo"), Col.date("Fecha de la última valoración"), Col.en("Fiabilidad", 14),
                Col.text("Observaciones", 40), Col.text("Notas", 30));
        SheetSink sink = new SheetSink(wb, styles, "Activos", cols);
        Map<Long, AssetLine> lines = new HashMap<>();
        if (nw != null) {
            nw.assets().forEach(l -> lines.put(l.assetId(), l));
        }
        named.query("""
                SELECT a.id, a.name, a.kind, a.scope, p.display_name, a.state, a.acquisition_date, a.acquisition_date_precision, a.declared_acquisition_cost, a.notes
                FROM assets a LEFT JOIN participants p ON p.id = a.owner_participant_id WHERE a.account_id = :accountId ORDER BY a.id
                """, params, (RowCallbackHandler) rs -> {
            AssetLine l = lines.get(rs.getLong(1));
            String reliab;
            String obs = null;
            if (l == null || "NOT_RECOGNIZED".equals(l.recognition())) {
                reliab = "UNKNOWN";
                obs = "Sin valoración a la fecha de corte: el valor es desconocido (no se asume 0)";
            } else if ("DISPOSED".equals(l.recognition())) {
                reliab = null;
                obs = "Activo vendido a la fecha de corte";
            } else if (l.stale()) {
                reliab = "ESTIMATED";
                obs = "Valoración con más de 12 meses de antigüedad";
            } else {
                reliab = "CONFIRMED";
            }
            sink.row(rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getDate(7), rs.getString(8), rs.getBigDecimal(9),
                    l == null ? null : l.commercialValue(), l == null ? null : l.ownershipPercent(), l == null ? null : l.attributableValue(),
                    l == null ? null : l.improvementsSinceValuation(), l == null ? null : l.investmentNotYetValued(), l == null ? null : l.costBasis(),
                    l == null ? null : l.linkedDebtRemaining(), l == null ? null : l.equity(), l == null ? null : l.valuationDate(), reliab, obs, rs.getString(10));
        });
        finish(sink, counts, truncated);
    }

    private void linkedDebtsSheet(SXSSFWorkbook wb, SheetSink.Styles styles, MapSqlParameterSource params, List<AssetValuationReader.Point> points, Map<String, Long> counts,
                                  List<String> truncated) {
        List<Col> cols = List.of(Col.text("Activo", 30), Col.text("Deuda", 30), Col.en("Estado del vínculo", 14), Col.pct("Asignación de la deuda al activo"), Col.en("Estado de la deuda", 12),
                Col.money("Capital pendiente de la deuda a la fecha de corte"), Col.money("Saldo asignado al activo"), Col.date("Fecha del vínculo"));
        SheetSink sink = new SheetSink(wb, styles, "Deudas vinculadas a activos", cols);
        Map<Long, Map<Long, BigDecimal>> allocated = new HashMap<>();
        for (AssetValuationReader.Point pt : points) {
            allocated.put(pt.asset().id(), pt.linkedDebtBalances());
        }
        named.query("""
                SELECT l.asset_id, l.debt_id, a.name, d.name, l.status, l.allocation_percent / 100.0, d.state,
                       CASE WHEN d.state <> 'CANCELLED' THEN d.remaining_amount - COALESCE(ch.after_cutoff, 0) END, CAST(l.created_at AS date)
                FROM asset_debt_links l
                JOIN assets a ON a.account_id = l.account_id AND a.id = l.asset_id
                JOIN debts d ON d.account_id = l.account_id AND d.id = l.debt_id
                LEFT JOIN (SELECT debt_id, SUM(delta) AS after_cutoff FROM v_debt_principal_changes WHERE account_id = :accountId AND change_date > :cutoff GROUP BY debt_id) ch ON ch.debt_id = d.id
                WHERE l.account_id = :accountId ORDER BY a.name, l.id
                """, params, (RowCallbackHandler) rs -> {
            long assetId = rs.getLong(1);
            long debtId = rs.getLong(2);
            boolean active = "ACTIVE".equals(rs.getString(5));
            Map<Long, BigDecimal> m = allocated.get(assetId);
            sink.row(rs.getString(3), rs.getString(4), rs.getString(5), rs.getBigDecimal(6), rs.getString(7), rs.getBigDecimal(8), active && m != null ? m.get(debtId) : null, rs.getDate(9));
        });
        finish(sink, counts, truncated);
    }

    private void netWorthSheet(SXSSFWorkbook wb, SheetSink.Styles styles, ReportContext ctx, NetWorthView nw, Map<String, Long> counts, List<String> truncated) {
        List<Col> cols = List.of(Col.text("Componente", 50), Col.money("Monto a la fecha de corte"), Col.en("Fiabilidad", 14), Col.text("Nota", 80));
        SheetSink sink = new SheetSink(wb, styles, "Patrimonio", cols);
        if (nw == null) {
            sink.row("Patrimonio", null, "UNKNOWN", "No se pudo calcular el patrimonio a la fecha de corte " + ctx.cutoff() + ".");
        } else {
            var c = nw.components();
            String rel = nw.completeness() != null && "COMPLETE".equals(nw.completeness()) && !(ctx.to() != null && ctx.to().isAfter(ctx.today())) ? "CONFIRMED" : "PARTIAL";
            boolean liqKnown = c.liquidity() != null;
            sink.row("Fecha de corte", null, null, ctx.cutoff().toString());
            sink.row("Liquidez (cuentas líquidas)", c.liquidity(), liqKnown ? rel : "UNKNOWN", liqKnown ? "Incluye la reserva de fondos (informativa)." : "Sin saldos iniciales: la liquidez es desconocida, no 0.");
            sink.row("Cuentas por cobrar (capital)", c.receivablesPrincipal(), rel, "Solo capital pendiente de cobro.");
            sink.row("Activos no financieros", c.nonFinancialAssets(), assetsReliability(nw), "Solo activos con valoración declarada a la fecha de corte; los demás no se valoran en 0, se excluyen.");
            sink.row("Deudas (capital pendiente)", c.debtsPrincipal().total(), rel, null);
            sink.row("  de las cuales vinculadas a activos", c.debtsPrincipal().linked(), rel, "Informativo: ya están dentro del total de deudas.");
            sink.row("  de las cuales sin vincular", c.debtsPrincipal().unlinked(), rel, null);
            sink.row("Deuda de tarjetas de crédito", c.cardLiabilities(), rel, null);
            sink.row("Otros pasivos", c.otherLiabilities(), "UNKNOWN", "No modelados por diseño: no se incluyen en el patrimonio.");
            sink.row("Posición financiera neta", nw.financialNetPosition(), nw.financialNetPosition() == null ? "UNKNOWN" : rel, "Liquidez + cuentas por cobrar - deudas - tarjetas.");
            sink.row("Patrimonio total", nw.totalNetWorth(), nw.totalNetWorth() == null ? "UNKNOWN" : rel, "Posición financiera neta + activos no financieros.");
            sink.row("Patrimonio sin liquidez", nw.netWorthExcludingLiquidity(), rel, "Alternativa cuando la liquidez es desconocida.");
            sink.row("Fondos reservados (informativo)", nw.fundsReservedWithinLiquidity(), rel, "Reserva: no es dinero adicional; ya está dentro de la liquidez.");
        }
        finish(sink, counts, truncated);
    }

    private static String assetsReliability(NetWorthView nw) {
        boolean unrecognized = nw.assets().stream().anyMatch(a -> "NOT_RECOGNIZED".equals(a.recognition()));
        boolean stale = nw.assets().stream().anyMatch(AssetLine::stale);
        return unrecognized || stale ? "ESTIMATED" : "CONFIRMED";
    }

    // ------------------------------------------------------------------ totales del Resumen

    /** Totales del período, calculados con las mismas reglas que las hojas, más los oficiales de flujos. */
    record Totals(BigDecimal incomesRegistered, BigDecimal incomesAssigned, long incomesCount, long incomesCancelled, BigDecimal expensesCounted, long expensesCountedN, BigDecimal expensesExcluded,
                  long expensesExcludedN, long expensesCancelled, BigDecimal debtCapital, BigDecimal debtInterest, BigDecimal collectionCapital, BigDecimal collectionInterest,
                  BigDecimal transfers, BigDecimal cardSettlements, BigDecimal fundNet, FinancialFlowsView flows, String flowsNote, String flowsReliability, LocalDate flowsFromUsed, LocalDate flowsToUsed,
                  BigDecimal projectsBudget, BigDecimal projectsExecuted, List<String> coverage) {
    }

    Totals totals(ReportContext ctx, MapSqlParameterSource p, List<String> notes, String windows) {
        var inc = named.queryForMap("SELECT COALESCE(SUM(amount) FILTER (WHERE status = 'ACTIVE'), 0) AS s, COUNT(*) FILTER (WHERE status = 'ACTIVE') AS n, COUNT(*) FILTER (WHERE status = 'CANCELLED') AS c "
                + "FROM incomes i WHERE i.account_id = :accountId AND " + ReportSheets.range("i.income_date"), p);
        // Mismo criterio que la hoja Ingresos y que la analítica ASSIGNED: período efectivo (explícito prevalece; automático por la ventana de su fecha de recepción).
        BigDecimal assigned = named.queryForObject("SELECT COALESCE(SUM(i.amount), 0) FROM incomes i " + ReportSheets.effectiveIncomeJoin(windows)
                + " WHERE i.account_id = :accountId AND i.status = 'ACTIVE' AND " + ReportSheets.effectiveIncomeRange(), p, BigDecimal.class);
        var exp = named.queryForMap("SELECT COALESCE(SUM(e.amount) FILTER (WHERE " + ReportSheets.EXPENSE_COUNTED + "), 0) AS s, COUNT(*) FILTER (WHERE " + ReportSheets.EXPENSE_COUNTED + ") AS n, "
                + "COALESCE(SUM(e.amount) FILTER (WHERE e.status = 'ACTIVE' AND NOT (" + ReportSheets.EXPENSE_COUNTED + ")), 0) AS xs, COUNT(*) FILTER (WHERE e.status = 'ACTIVE' AND NOT (" + ReportSheets.EXPENSE_COUNTED + ")) AS xn, "
                + "COUNT(*) FILTER (WHERE e.status = 'CANCELLED') AS c FROM expenses e " + ReportSheets.RECONCILED_PAYMENTS_JOIN + " WHERE e.account_id = :accountId AND " + ReportSheets.range("e.expense_date"), p);
        var pay = named.queryForMap("SELECT COALESCE(SUM(dp.capital_amount), 0) AS cap, COALESCE(SUM(dp.interest_amount), 0) AS inte FROM debt_payments dp JOIN debts d ON d.account_id = dp.account_id AND d.id = dp.debt_id "
                + "WHERE dp.account_id = :accountId AND dp.status = 'ACTIVE' AND d.state <> 'CANCELLED' AND " + ReportSheets.range("dp.payment_date"), p);
        var col = named.queryForMap("SELECT COALESCE(SUM(m.capital_amount), 0) AS cap, COALESCE(SUM(m.interest_amount), 0) AS inte FROM receivable_movements m WHERE m.account_id = :accountId "
                + "AND m.movement_type = 'COLLECTION' AND m.status = 'ACTIVE' AND " + ReportSheets.rangeKeepUndated("m.movement_date"), p);
        BigDecimal transfers = named.queryForObject("SELECT COALESCE(SUM(t.amount), 0) FROM account_transfers t WHERE t.account_id = :accountId AND t.status = 'ACTIVE' AND " + ReportSheets.range("t.transfer_date"), p, BigDecimal.class);
        BigDecimal settlements = named.queryForObject("SELECT COALESCE(SUM(s.amount), 0) FROM card_settlements s WHERE s.account_id = :accountId AND s.status = 'ACTIVE' AND " + ReportSheets.range("s.settlement_date"), p, BigDecimal.class);
        BigDecimal fundNet = named.queryForObject("SELECT COALESCE(SUM(CASE WHEN m.movement_type IN ('OPENING_BALANCE', 'CONTRIBUTION') THEN m.amount ELSE -m.amount END), 0) FROM fund_movements m "
                + "WHERE m.account_id = :accountId AND m.status = 'ACTIVE' AND " + ReportSheets.range("m.movement_date"), p, BigDecimal.class);

        BigDecimal projectsBudget = named.queryForObject("SELECT COALESCE(SUM(l.planned_amount), 0) FROM project_budget_lines l JOIN projects pr ON pr.account_id = l.account_id AND pr.id = l.project_id "
                + "WHERE l.account_id = :accountId AND l.status = 'ACTIVE'", p, BigDecimal.class);
        BigDecimal projectsExecuted = named.queryForObject("SELECT COALESCE(SUM(a.amount), 0) FROM project_expense_allocations a JOIN expenses e ON e.account_id = a.account_id AND e.id = a.expense_id "
                + "JOIN projects pr ON pr.account_id = a.account_id AND pr.id = a.project_id "
                + "WHERE a.account_id = :accountId AND a.status = 'ACTIVE' AND e.status = 'ACTIVE' AND e.expense_date <= :cutoff", p, BigDecimal.class);

        List<String> coverage = new ArrayList<>();
        FinancialFlowsView view = null;
        String flowsNote = null;
        String flowsReliability = "CONFIRMED";
        LocalDate today = ctx.today();
        boolean toFuture = ctx.to() != null && ctx.to().isAfter(today);
        LocalDate flowsFrom = ctx.from();
        if (flowsFrom == null) {
            flowsFrom = named.queryForObject("SELECT MIN(d) FROM (SELECT MIN(income_date) d FROM incomes WHERE account_id = :accountId UNION ALL SELECT MIN(expense_date) FROM expenses WHERE account_id = :accountId "
                    + "UNION ALL SELECT MIN(payment_date) FROM debt_payments WHERE account_id = :accountId UNION ALL SELECT MIN(transfer_date) FROM account_transfers WHERE account_id = :accountId) x", p, LocalDate.class);
        }
        LocalDate flowsTo = ctx.to() == null || toFuture ? today : ctx.to();
        if (toFuture) {
            coverage.add("«Hasta» (" + ctx.to() + ") es posterior a hoy (" + today + "): los saldos, el patrimonio y los flujos oficiales se calculan hasta hoy; las hojas de movimientos sí listan los registros con fecha futura hasta " + ctx.to()
                    + ". Los totales de movimientos del Resumen incluyen esos registros futuros; los flujos oficiales no.");
        }
        if (ctx.to() == null && Boolean.TRUE.equals(named.queryForObject("SELECT EXISTS (SELECT 1 FROM incomes WHERE account_id = :accountId AND income_date > :today) "
                + "OR EXISTS (SELECT 1 FROM expenses WHERE account_id = :accountId AND expense_date > :today) OR EXISTS (SELECT 1 FROM debt_payments WHERE account_id = :accountId AND payment_date > :today) "
                + "OR EXISTS (SELECT 1 FROM account_transfers WHERE account_id = :accountId AND transfer_date > :today)", p, Boolean.class))) {
            coverage.add("Sin «hasta»: las hojas de movimientos incluyen registros con fecha posterior a hoy (" + today + ") y los totales de movimientos del Resumen también; los flujos oficiales llegan solo hasta hoy.");
            flowsReliability = "PARTIAL";
            flowsNote = "Los flujos oficiales se calculan hasta hoy (" + today + "); hay registros con fecha futura que no incluyen.";
        }
        if (flowsFrom == null) {
            flowsNote = "Sin movimientos registrados.";
        } else if (flowsFrom.isAfter(today)) {
            flowsReliability = "UNKNOWN";
            flowsNote = "El rango empieza después de hoy (" + today + "): los flujos oficiales solo existen hasta hoy y no se calculan.";
            coverage.add("Flujos oficiales no calculados: " + flowsNote);
        } else {
            LocalDate earliest = flowsTo.minusYears(10);
            if (flowsFrom.isBefore(earliest)) {
                coverage.add("Los flujos oficiales admiten como máximo 10 años: se calcularon desde " + earliest + " (no desde " + flowsFrom + "). Los movimientos anteriores aparecen en las hojas detalladas pero no en los totales oficiales de flujos.");
                flowsNote = (flowsNote == null ? "" : flowsNote + " ") + "Flujos oficiales recortados a 10 años: desde " + earliest + " hasta " + flowsTo + ".";
                flowsFrom = earliest;
                flowsReliability = "PARTIAL";
            }
            if (toFuture) {
                flowsReliability = "PARTIAL";
                flowsNote = (flowsNote == null ? "" : flowsNote + " ") + "Los flujos oficiales se calculan hasta hoy (" + today + "), no hasta una fecha futura.";
            }
            try {
                view = flows.flows(ctx.accountId(), flowsFrom, flowsTo, "TOTAL", null, null, null);
            } catch (BusinessRuleViolationException ex) {
                flowsReliability = "UNKNOWN";
                flowsNote = "Totales oficiales de flujos no disponibles para este rango (" + ex.code() + ").";
                notes.add(flowsNote);
                coverage.add(flowsNote);
            }
        }
        return new Totals((BigDecimal) inc.get("s"), assigned, ((Number) inc.get("n")).longValue(), ((Number) inc.get("c")).longValue(), (BigDecimal) exp.get("s"), ((Number) exp.get("n")).longValue(),
                (BigDecimal) exp.get("xs"), ((Number) exp.get("xn")).longValue(), ((Number) exp.get("c")).longValue(), (BigDecimal) pay.get("cap"), (BigDecimal) pay.get("inte"),
                (BigDecimal) col.get("cap"), (BigDecimal) col.get("inte"), transfers, settlements, fundNet, view, flowsNote, flowsReliability, view == null ? null : flowsFrom, view == null ? null : flowsTo,
                projectsBudget, projectsExecuted, coverage);
    }

    static Instant now() {
        return Instant.now();
    }
}
