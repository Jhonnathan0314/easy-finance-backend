package com.easyfinance.financialflows.infrastructure.persistence;

import com.easyfinance.financialflows.application.port.out.FinancialFlowsRepositoryPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
public class JdbcFinancialFlowsRepository implements FinancialFlowsRepositoryPort {

    /** EF-12: v3 = v2 (EF-11 card liability of EVERY card expense and card movements) + the asset capitalization / disposal overlay (identical to v2 without assets). v_financial_events (EF-09) is OBSOLETE (previous image only). */
    static final String EVENTS_VIEW = "v_financial_events_v3";

    private final JdbcTemplate jdbc;

    public JdbcFinancialFlowsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Date sql(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    @Override
    public List<EventAgg> eventAggregates(long accountId, LocalDate from, LocalDate to, LocalDate cutoff, Long participantId) {
        String sql = "SELECT event_date, source_type, component, economic_class, cash_section, monetary, cap, SUM(amount) AS amount, SUM(consumption_amount) AS consumption, "
                + "SUM(financing_cost_amount) AS cost, SUM(liquidity_delta) AS liquidity, SUM(card_liability_delta) AS card, SUM(debt_delta) AS debt, SUM(receivable_delta) AS receivable, "
                + "SUM(financial_net_worth_delta) AS net_worth FROM ("
                + "SELECT e.*, CASE WHEN e.financial_account_id IS NOT NULL AND o.balance_date IS NOT NULL AND e.event_date > o.balance_date THEN 'C' "
                + "WHEN e.financial_account_id IS NULL AND CAST(? AS date) IS NOT NULL AND e.event_date > CAST(? AS date) THEN 'U' ELSE 'V' END AS cap "
                + "FROM " + EVENTS_VIEW + " e LEFT JOIN financial_account_opening_balances o ON o.account_id = e.account_id AND o.financial_account_id = e.financial_account_id AND o.status = 'ACTIVE' "
                + "WHERE e.account_id = ? AND e.event_date >= ? AND e.event_date <= ?" + (participantId == null ? "" : " AND e.participant_id = ?") + ") x "
                + "GROUP BY event_date, source_type, component, economic_class, cash_section, monetary, cap ORDER BY event_date, source_type, component";
        List<Object> args = new ArrayList<>(List.of(sql(cutoff) == null ? new java.sql.Date(0) : sql(cutoff), sql(cutoff) == null ? new java.sql.Date(0) : sql(cutoff), accountId, sql(from), sql(to)));
        if (cutoff == null) {
            // no opening at all: nothing is covered; the sentinel date (1970) would mark everything as unassigned, so force it to the far future instead
            args.set(0, Date.valueOf(LocalDate.of(9999, 12, 31)));
            args.set(1, Date.valueOf(LocalDate.of(9999, 12, 31)));
        }
        if (participantId != null) {
            args.add(participantId);
        }
        return jdbc.query(sql, (rs, n) -> new EventAgg(rs.getDate("event_date").toLocalDate(), rs.getString("source_type"), rs.getString("component"), rs.getString("economic_class"),
                rs.getString("cash_section"), rs.getBoolean("monetary"), rs.getString("cap"), rs.getBigDecimal("amount"), rs.getBigDecimal("consumption"), rs.getBigDecimal("cost"),
                rs.getBigDecimal("liquidity"), rs.getBigDecimal("card"), rs.getBigDecimal("debt"), rs.getBigDecimal("receivable"), rs.getBigDecimal("net_worth")), args.toArray());
    }

    @Override
    public PrincipalBalances principalAt(long accountId, LocalDate asOf) {
        BigDecimal receivables = jdbc.queryForObject("SELECT COALESCE((SELECT SUM(principal_outstanding) FROM receivables WHERE account_id = ? AND state <> 'CANCELLED'), 0) "
                + "- COALESCE((SELECT SUM(delta) FROM v_receivable_principal_changes WHERE account_id = ? AND change_date > ?), 0)", BigDecimal.class, accountId, accountId, sql(asOf));
        BigDecimal debts = jdbc.queryForObject("SELECT COALESCE((SELECT SUM(remaining_amount) FROM debts WHERE account_id = ? AND state <> 'CANCELLED'), 0) "
                + "- COALESCE((SELECT SUM(delta) FROM v_debt_principal_changes WHERE account_id = ? AND change_date > ?), 0)", BigDecimal.class, accountId, accountId, sql(asOf));
        return new PrincipalBalances(receivables, debts);
    }

    private static final RowMapper<EventRow> EVENT = (rs, n) -> new EventRow(rs.getString("event_id"), rs.getDate("event_date").toLocalDate(), rs.getString("source_type"), rs.getLong("source_id"),
            rs.getString("component"), rs.getString("economic_class"), rs.getString("cash_section"), rs.getBoolean("monetary"), rs.getBigDecimal("amount"), rs.getBigDecimal("consumption_amount"),
            rs.getBigDecimal("financing_cost_amount"), rs.getBigDecimal("liquidity_delta"), rs.getBigDecimal("card_liability_delta"), rs.getBigDecimal("debt_delta"),
            rs.getBigDecimal("receivable_delta"), rs.getBigDecimal("financial_net_worth_delta"), (Long) rs.getObject("financial_account_id"), (Long) rs.getObject("payment_method_id"),
            (Long) rs.getObject("participant_id"), rs.getString("domain"), rs.getString("flags"));

    @Override
    public List<EventRow> events(long accountId, LocalDate from, LocalDate to, String economicClass, int page, int size) {
        return jdbc.query("SELECT * FROM " + EVENTS_VIEW + " WHERE account_id = ? AND event_date >= ? AND event_date <= ?" + (economicClass == null ? "" : " AND economic_class = ?")
                + " ORDER BY event_date, source_type, source_id, component LIMIT ? OFFSET ?", EVENT,
                economicClass == null ? new Object[]{accountId, sql(from), sql(to), size, (long) page * size} : new Object[]{accountId, sql(from), sql(to), economicClass, size, (long) page * size});
    }

    @Override
    public long countEvents(long accountId, LocalDate from, LocalDate to, String economicClass) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM " + EVENTS_VIEW + " WHERE account_id = ? AND event_date >= ? AND event_date <= ?" + (economicClass == null ? "" : " AND economic_class = ?"),
                Long.class, economicClass == null ? new Object[]{accountId, sql(from), sql(to)} : new Object[]{accountId, sql(from), sql(to), economicClass});
        return n == null ? 0 : n;
    }

    @Override
    public Map<String, Long> countsByClass(long accountId, LocalDate from, LocalDate to) {
        Map<String, Long> out = new LinkedHashMap<>();
        jdbc.query("SELECT economic_class, COUNT(*) AS n FROM " + EVENTS_VIEW + " WHERE account_id = ? AND event_date >= ? AND event_date <= ? GROUP BY economic_class ORDER BY economic_class",
                rs -> {
                    out.put(rs.getString("economic_class"), rs.getLong("n"));
                }, accountId, sql(from), sql(to));
        return out;
    }

    @Override
    public MovementsWithoutCash movementsWithoutCash(long accountId) {
        return jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM debt_capital_movements WHERE account_id = ? AND status = 'ACTIVE' AND cash_effect = 'NONE') AS n, "
                + "(SELECT COALESCE(SUM(amount), 0) FROM debt_capital_movements WHERE account_id = ? AND status = 'ACTIVE' AND cash_effect = 'NONE') AS amount, "
                + "(SELECT COUNT(*) FROM debt_capital_movements WHERE account_id = ? AND status = 'ACTIVE' AND cash_effect = 'NONE' AND (movement_date IS NULL OR date_precision <> 'EXACT')) AS undated, "
                + "(SELECT COUNT(*) FROM receivable_movements WHERE account_id = ? AND status = 'ACTIVE' AND cash_effect = 'NONE') AS rec",
                (rs, n) -> new MovementsWithoutCash(rs.getLong("n"), rs.getBigDecimal("amount"), rs.getLong("undated"), rs.getLong("rec")), accountId, accountId, accountId, accountId);
    }

    private static final String EXPENSE_EFFECTIVE = "CROSS JOIN LATERAL (SELECT (CASE WHEN e.reconciled_debt_payment_id IS NULL THEN e.amount "
            + "WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - COALESCE((SELECT p.amount FROM debt_payments p WHERE p.account_id = e.account_id AND p.id = e.reconciled_debt_payment_id), 0) "
            + "ELSE 0 END)::numeric(19, 2) AS amount) eff ";

    private ReferenceFindings findings(String expenseSql, String incomeSql, long accountId) {
        List<Long> expenseIds = new ArrayList<>();
        List<Long> incomeIds = new ArrayList<>();
        BigDecimal[] amount = {BigDecimal.ZERO};
        jdbc.query(expenseSql, rs -> {
            expenseIds.add(rs.getLong("id"));
            amount[0] = amount[0].add(rs.getBigDecimal("amount"));
        }, accountId);
        jdbc.query(incomeSql, rs -> {
            incomeIds.add(rs.getLong("id"));
            amount[0] = amount[0].add(rs.getBigDecimal("amount"));
        }, accountId);
        return new ReferenceFindings(expenseIds, incomeIds, amount[0]);
    }

    private static final String EXPENSE_USABLE = "e.status = 'ACTIVE' AND e.expense_type = 'SIMPLE' AND e.source_type <> 'DEBT_PAYMENT'";

    @Override
    public ReferenceFindings exceedingReferences(long accountId) {
        return findings("SELECT e.id, (refs.lent - eff.amount) AS amount FROM v_fe_expense_refs refs JOIN expenses e ON e.account_id = refs.account_id AND e.id = refs.expense_id "
                        + EXPENSE_EFFECTIVE + "WHERE refs.account_id = ? AND " + EXPENSE_USABLE + " AND refs.lent > eff.amount ORDER BY e.id",
                "SELECT i.id, (refs.loan + refs.recovered + refs.interest - i.amount) AS amount FROM v_fe_income_refs refs JOIN incomes i ON i.account_id = refs.account_id AND i.id = refs.income_id "
                        + "WHERE refs.account_id = ? AND i.status = 'ACTIVE' AND refs.loan + refs.recovered + refs.interest > i.amount ORDER BY i.id", accountId);
    }

    @Override
    public ReferenceFindings unavailableReferences(long accountId) {
        return findings("SELECT refs.expense_id AS id, refs.lent AS amount FROM v_fe_expense_refs refs LEFT JOIN expenses e ON e.account_id = refs.account_id AND e.id = refs.expense_id "
                        + "WHERE refs.account_id = ? AND (e.id IS NULL OR NOT (" + EXPENSE_USABLE + ")) ORDER BY refs.expense_id",
                "SELECT refs.income_id AS id, (refs.loan + refs.recovered + refs.interest) AS amount FROM v_fe_income_refs refs LEFT JOIN incomes i ON i.account_id = refs.account_id AND i.id = refs.income_id "
                        + "WHERE refs.account_id = ? AND (i.id IS NULL OR i.status <> 'ACTIVE') ORDER BY refs.income_id", accountId);
    }

    @Override
    public UncertainOrigins uncertainOrigins(long accountId) {
        return jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM debts d WHERE d.account_id = ? AND d.source_type = 'MANUAL' AND d.state = 'ACTIVE' AND EXISTS (SELECT 1 FROM debt_capital_movements m "
                        + "WHERE m.account_id = d.account_id AND m.debt_id = d.id AND m.movement_type = 'INITIAL_PRINCIPAL' AND m.status = 'ACTIVE' AND m.date_precision <> 'EXACT')) AS debts, "
                        + "(SELECT COALESCE(SUM(d.remaining_amount), 0) FROM debts d WHERE d.account_id = ? AND d.source_type = 'MANUAL' AND d.state = 'ACTIVE' AND EXISTS (SELECT 1 FROM debt_capital_movements m "
                        + "WHERE m.account_id = d.account_id AND m.debt_id = d.id AND m.movement_type = 'INITIAL_PRINCIPAL' AND m.status = 'ACTIVE' AND m.date_precision <> 'EXACT')) AS debts_amount, "
                        + "(SELECT COUNT(*) FROM receivables r WHERE r.account_id = ? AND r.state = 'ACTIVE' AND EXISTS (SELECT 1 FROM receivable_movements m WHERE m.account_id = r.account_id "
                        + "AND m.receivable_id = r.id AND m.movement_type = 'OPENING_BALANCE' AND m.status = 'ACTIVE' AND m.date_precision <> 'EXACT')) AS receivables, "
                        + "(SELECT COALESCE(SUM(r.principal_outstanding), 0) FROM receivables r WHERE r.account_id = ? AND r.state = 'ACTIVE' AND EXISTS (SELECT 1 FROM receivable_movements m WHERE m.account_id = r.account_id "
                        + "AND m.receivable_id = r.id AND m.movement_type = 'OPENING_BALANCE' AND m.status = 'ACTIVE' AND m.date_precision <> 'EXACT')) AS receivables_amount",
                (rs, n) -> new UncertainOrigins(rs.getLong("debts"), rs.getLong("receivables"), rs.getBigDecimal("debts_amount"), rs.getBigDecimal("receivables_amount")),
                accountId, accountId, accountId, accountId);
    }
}
