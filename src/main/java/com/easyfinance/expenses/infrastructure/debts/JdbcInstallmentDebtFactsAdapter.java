package com.easyfinance.expenses.infrastructure.debts;

import com.easyfinance.expenses.application.port.out.InstallmentDebtFactsPort;
import com.easyfinance.expenses.domain.model.InstallmentDebtFacts;
import com.easyfinance.expenses.domain.model.InstallmentDebtState;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

@Repository
public class JdbcInstallmentDebtFactsAdapter implements InstallmentDebtFactsPort {

    private static final String SQL = """
            SELECT d.origin_expense_id, d.id AS debt_id, d.state, d.total_amount, d.remaining_amount,
                   COALESCE(SUM(p.capital_amount) FILTER (WHERE p.status = 'ACTIVE'), 0) AS capital_paid,
                   COALESCE(SUM(p.interest_amount) FILTER (WHERE p.status = 'ACTIVE'), 0) AS interest_paid
            FROM debts d
            LEFT JOIN debt_payments p ON p.account_id = d.account_id AND p.debt_id = d.id
            WHERE d.account_id = :accountId AND d.origin_expense_id IN (:expenseIds)
            GROUP BY d.id, d.origin_expense_id, d.state, d.total_amount, d.remaining_amount
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcInstallmentDebtFactsAdapter(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Map<Long, InstallmentDebtFacts> findByOriginExpenseIds(Long accountId, Collection<Long> expenseIds) {
        Map<Long, InstallmentDebtFacts> result = new HashMap<>();
        if (expenseIds == null || expenseIds.isEmpty()) {
            return result;
        }
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("accountId", accountId)
                .addValue("expenseIds", expenseIds);
        jdbcTemplate.query(SQL, params, rs -> {
            result.put(rs.getLong("origin_expense_id"), new InstallmentDebtFacts(
                    rs.getLong("debt_id"),
                    InstallmentDebtState.valueOf(rs.getString("state")),
                    rs.getBigDecimal("total_amount"),
                    rs.getBigDecimal("remaining_amount"),
                    rs.getBigDecimal("capital_paid"),
                    rs.getBigDecimal("interest_paid")
            ));
        });
        return result;
    }
}
