package com.easyfinance.debts.infrastructure.persistence;

import com.easyfinance.debts.application.port.out.DebtInterestOnlyFactsPort;
import com.easyfinance.debts.application.response.DebtInterestOnlyFacts;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

@Repository
public class JdbcDebtInterestOnlyFactsAdapter implements DebtInterestOnlyFactsPort {

    private static final String SQL = """
            WITH pay AS (
                SELECT p.debt_id,
                       SUM(p.interest_amount) AS interest_paid,
                       COUNT(*) FILTER (WHERE p.interest_amount > 0) AS interest_count,
                       MAX(p.payment_date) FILTER (WHERE p.interest_amount > 0) AS last_interest_date,
                       SUM(p.capital_amount) AS capital_paid
                FROM debt_payments p
                WHERE p.account_id = :accountId AND p.debt_id IN (:debtIds) AND p.status = 'ACTIVE'
                GROUP BY p.debt_id
            ), mov AS (
                SELECT m.debt_id,
                       COALESCE(SUM(m.amount) FILTER (WHERE m.movement_type = 'INITIAL_PRINCIPAL'), 0) AS initial_principal,
                       COALESCE(SUM(m.amount) FILTER (WHERE m.movement_type = 'ADDITIONAL_DISBURSEMENT'), 0) AS additional_total
                FROM debt_capital_movements m
                WHERE m.account_id = :accountId AND m.debt_id IN (:debtIds) AND m.status = 'ACTIVE'
                GROUP BY m.debt_id
            )
            SELECT d.id AS debt_id,
                   COALESCE(pay.interest_paid, 0) AS interest_paid,
                   COALESCE(pay.interest_count, 0) AS interest_count,
                   pay.last_interest_date,
                   COALESCE(pay.capital_paid, 0) AS capital_paid,
                   COALESCE(mov.initial_principal, 0) AS initial_principal,
                   COALESCE(mov.additional_total, 0) AS additional_total
            FROM debts d
            LEFT JOIN pay ON pay.debt_id = d.id
            LEFT JOIN mov ON mov.debt_id = d.id
            WHERE d.account_id = :accountId AND d.id IN (:debtIds)
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcDebtInterestOnlyFactsAdapter(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Map<Long, DebtInterestOnlyFacts> findByDebtIds(Long accountId, Collection<Long> debtIds) {
        Map<Long, DebtInterestOnlyFacts> result = new HashMap<>();
        if (debtIds == null || debtIds.isEmpty()) {
            return result;
        }
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("accountId", accountId).addValue("debtIds", debtIds);
        jdbcTemplate.query(SQL, params, rs -> {
            Date last = rs.getDate("last_interest_date");
            result.put(rs.getLong("debt_id"), new DebtInterestOnlyFacts(
                    rs.getBigDecimal("interest_paid"),
                    rs.getLong("interest_count"),
                    last == null ? null : last.toLocalDate(),
                    rs.getBigDecimal("capital_paid"),
                    rs.getBigDecimal("initial_principal"),
                    rs.getBigDecimal("additional_total")
            ));
        });
        return result;
    }
}
