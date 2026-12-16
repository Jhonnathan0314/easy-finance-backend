package com.easyfinance.expenses.infrastructure.budgets;

import com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;

@Repository
public class JdbcBudgetExpenseExecutionQueryAdapter implements BudgetExpenseExecutionQueryPort {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcBudgetExpenseExecutionQueryAdapter(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Map<Long, BigDecimal> sumManualExecutionByCategory(Long accountId, LocalDate from, LocalDate to, List<Long> categoryIds) {
        if (categoryIds == null || categoryIds.isEmpty()) {
            return Map.of();
        }
        String sql = """
                SELECT e.category_id, COALESCE(SUM(e.amount), 0) AS amount
                FROM expenses e
                WHERE e.account_id = :accountId
                  AND e.expense_date BETWEEN :from AND :to
                  AND e.status = 'ACTIVE'
                  AND e.expense_type = 'SIMPLE'
                  AND e.source_type IN ('MANUAL', 'IMPORT')
                  AND e.category_id IN (:categoryIds)
                GROUP BY e.category_id
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("accountId", accountId)
                .addValue("from", from)
                .addValue("to", to)
                .addValue("categoryIds", categoryIds);
        return jdbcTemplate.query(sql, params, (rs, rowNum) -> Map.entry(rs.getLong("category_id"), rs.getBigDecimal("amount")))
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    @Override
    public Map<Long, BigDecimal> sumManualExecutionByCategoryScope(Long accountId, LocalDate from, LocalDate to, List<BudgetExpenseExecutionQueryPort.CategoryScopeKey> keys) {
        if (keys == null || keys.isEmpty()) return Map.of();
        Map<Long, BigDecimal> result = new java.util.HashMap<>();
        keys.forEach(key -> result.putIfAbsent(key.categoryId(), BigDecimal.ZERO));
        StringBuilder branches = new StringBuilder();
        MapSqlParameterSource params = commonExecutionParams(accountId, from, to);
        for (int i = 0; i < keys.size(); i++) {
            BudgetExpenseExecutionQueryPort.CategoryScopeKey key = keys.get(i);
            if (i > 0) branches.append(" UNION ALL ");
            String categoryParam = "categoryId" + i;
            String resultParam = "resultCategoryId" + i;
            String predicate = key.scope() == CategoryBudgetScope.DESCENDANTS
                    ? "(e.category_id = :" + categoryParam + " OR EXISTS (SELECT 1 FROM categories child WHERE child.account_id = e.account_id AND child.parent_category_id = :" + categoryParam + " AND child.id = e.category_id))"
                    : "e.category_id = :" + categoryParam;
            branches.append("SELECT DISTINCT e.id AS expense_id, e.amount, :").append(resultParam)
                    .append(" AS result_category_id FROM expenses e WHERE ")
                    .append(commonExpensePredicate()).append(" AND ").append(predicate);
            params.addValue(categoryParam, key.categoryId()).addValue(resultParam, key.categoryId());
        }
        String sql = "SELECT result_category_id, COALESCE(SUM(amount),0) AS amount FROM (SELECT DISTINCT expense_id, amount, result_category_id FROM ("
                + branches + ") matched) deduplicated GROUP BY result_category_id";
        jdbcTemplate.query(sql, params, (rs, rowNum) -> {
            result.put(rs.getLong("result_category_id"), rs.getBigDecimal("amount"));
            return null;
        });
        return result;
    }

    @Override
    public Map<CategoryParticipantKey, BigDecimal> sumManualExecutionByCategoryAndParticipant(
            Long accountId,
            LocalDate from,
            LocalDate to,
            List<CategoryParticipantKey> keys
    ) {
        if (keys == null || keys.isEmpty()) {
            return Map.of();
        }
        Set<CategoryParticipantKey> requestedKeys = Set.copyOf(keys);
        List<Long> categoryIds = keys.stream().map(CategoryParticipantKey::categoryId).distinct().toList();
        List<Long> participantIds = keys.stream().map(CategoryParticipantKey::participantId).distinct().toList();
        String sql = """
                SELECT e.category_id, e.participant_id, COALESCE(SUM(e.amount), 0) AS amount
                FROM expenses e
                WHERE e.account_id = :accountId
                  AND e.expense_date BETWEEN :from AND :to
                  AND e.status = 'ACTIVE'
                  AND e.expense_type = 'SIMPLE'
                  AND e.source_type IN ('MANUAL', 'IMPORT')
                  AND e.category_id IN (:categoryIds)
                  AND e.participant_id IN (:participantIds)
                GROUP BY e.category_id, e.participant_id
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("accountId", accountId)
                .addValue("from", from)
                .addValue("to", to)
                .addValue("categoryIds", categoryIds)
                .addValue("participantIds", participantIds);
        return jdbcTemplate.query(sql, params, (rs, rowNum) -> Map.entry(
                        new CategoryParticipantKey(rs.getLong("category_id"), rs.getLong("participant_id")),
                        rs.getBigDecimal("amount")
                ))
                .stream()
                .filter(entry -> requestedKeys.contains(entry.getKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    @Override
    public Map<BudgetExpenseExecutionQueryPort.CategoryParticipantKey, BigDecimal> sumManualExecutionByCategoryParticipantScope(Long accountId, java.time.LocalDate from, java.time.LocalDate to, List<BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey> keys) {
        if (keys == null || keys.isEmpty()) return Map.of();
        Map<BudgetExpenseExecutionQueryPort.CategoryParticipantKey, BigDecimal> result = new java.util.HashMap<>();
        keys.forEach(key -> result.putIfAbsent(new BudgetExpenseExecutionQueryPort.CategoryParticipantKey(key.categoryId(), key.participantId()), BigDecimal.ZERO));
        StringBuilder branches = new StringBuilder();
        MapSqlParameterSource params = commonExecutionParams(accountId, from, to);
        for (int i = 0; i < keys.size(); i++) {
            BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey key = keys.get(i);
            if (i > 0) branches.append(" UNION ALL ");
            String categoryParam = "categoryId" + i;
            String participantParam = "participantId" + i;
            String resultCategoryParam = "resultCategoryId" + i;
            String resultParticipantParam = "resultParticipantId" + i;
            String predicate = key.scope() == CategoryBudgetScope.DESCENDANTS
                    ? "(e.category_id = :" + categoryParam + " OR EXISTS (SELECT 1 FROM categories child WHERE child.account_id=e.account_id AND child.parent_category_id=:" + categoryParam + " AND child.id=e.category_id))"
                    : "e.category_id=:" + categoryParam;
            branches.append("SELECT DISTINCT e.id AS expense_id, e.amount, :").append(resultCategoryParam)
                    .append(" AS result_category_id, :").append(resultParticipantParam)
                    .append(" AS result_participant_id FROM expenses e WHERE ")
                    .append(commonExpensePredicate()).append(" AND e.participant_id=:").append(participantParam).append(" AND ").append(predicate);
            params.addValue(categoryParam, key.categoryId()).addValue(participantParam, key.participantId())
                    .addValue(resultCategoryParam, key.categoryId()).addValue(resultParticipantParam, key.participantId());
        }
        String sql = "SELECT result_category_id, result_participant_id, COALESCE(SUM(amount),0) AS amount FROM (SELECT DISTINCT expense_id, amount, result_category_id, result_participant_id FROM ("
                + branches + ") matched) deduplicated GROUP BY result_category_id, result_participant_id";
        jdbcTemplate.query(sql, params, (rs, rowNum) -> {
            result.put(new BudgetExpenseExecutionQueryPort.CategoryParticipantKey(rs.getLong("result_category_id"), rs.getLong("result_participant_id")), rs.getBigDecimal("amount"));
            return null;
        });
        return result;
    }

    private MapSqlParameterSource commonExecutionParams(Long accountId, LocalDate from, LocalDate to) {
        return new MapSqlParameterSource()
                .addValue("accountId", accountId)
                .addValue("from", from)
                .addValue("to", to);
    }

    private String commonExpensePredicate() {
        return "e.account_id=:accountId AND e.expense_date BETWEEN :from AND :to AND e.status='ACTIVE' AND e.expense_type='SIMPLE' AND e.source_type IN ('MANUAL','IMPORT')";
    }
}
