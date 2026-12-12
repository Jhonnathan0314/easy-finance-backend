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
                + "FROM v_financial_events e LEFT JOIN financial_account_opening_balances o ON o.account_id = e.account_id AND o.financial_account_id = e.financial_account_id AND o.status = 'ACTIVE' "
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
        return jdbc.query("SELECT * FROM v_financial_events WHERE account_id = ? AND event_date >= ? AND event_date <= ?" + (economicClass == null ? "" : " AND economic_class = ?")
                + " ORDER BY event_date, source_type, source_id, component LIMIT ? OFFSET ?", EVENT,
                economicClass == null ? new Object[]{accountId, sql(from), sql(to), size, (long) page * size} : new Object[]{accountId, sql(from), sql(to), economicClass, size, (long) page * size});
    }

    @Override
    public long countEvents(long accountId, LocalDate from, LocalDate to, String economicClass) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events WHERE account_id = ? AND event_date >= ? AND event_date <= ?" + (economicClass == null ? "" : " AND economic_class = ?"),
                Long.class, economicClass == null ? new Object[]{accountId, sql(from), sql(to)} : new Object[]{accountId, sql(from), sql(to), economicClass});
        return n == null ? 0 : n;
    }

    @Override
    public Map<String, Long> countsByClass(long accountId, LocalDate from, LocalDate to) {
        Map<String, Long> out = new LinkedHashMap<>();
        jdbc.query("SELECT economic_class, COUNT(*) AS n FROM v_financial_events WHERE account_id = ? AND event_date >= ? AND event_date <= ? GROUP BY economic_class ORDER BY economic_class",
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
}
