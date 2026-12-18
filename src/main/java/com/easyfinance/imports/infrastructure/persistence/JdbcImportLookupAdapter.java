package com.easyfinance.imports.infrastructure.persistence;

import com.easyfinance.imports.application.port.out.ImportLookupPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;

/** Consultas de SOLO LECTURA sobre tablas de otros módulos (detección de posibles duplicados y catálogos de plantilla). */
@Repository
public class JdbcImportLookupAdapter implements ImportLookupPort {

    private final JdbcTemplate jdbc;

    public JdbcImportLookupAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<IncomeKey> activeIncomes(Long accountId, LocalDate from, LocalDate to) {
        return jdbc.query("SELECT income_date, amount, description, category_id FROM incomes WHERE account_id = ? AND status = 'ACTIVE' AND income_date BETWEEN ? AND ?",
                (rs, i) -> new IncomeKey(rs.getDate("income_date").toLocalDate(), rs.getBigDecimal("amount"), rs.getString("description"), rs.getLong("category_id")),
                accountId, from, to);
    }

    @Override
    public List<ExpenseKey> activeExpenses(Long accountId, LocalDate from, LocalDate to) {
        return jdbc.query("SELECT expense_date, amount, description, category_id, payment_method_id FROM expenses WHERE account_id = ? AND status = 'ACTIVE' AND expense_date BETWEEN ? AND ?",
                (rs, i) -> new ExpenseKey(rs.getDate("expense_date").toLocalDate(), rs.getBigDecimal("amount"), rs.getString("description"),
                        rs.getLong("category_id"), rs.getLong("payment_method_id")),
                accountId, from, to);
    }

    @Override
    public List<DebtKey> nonCancelledDebts(Long accountId) {
        return jdbc.query("SELECT name, total_amount, start_date FROM debts WHERE account_id = ? AND state <> 'CANCELLED'",
                (rs, i) -> new DebtKey(rs.getString("name"), rs.getBigDecimal("total_amount"), rs.getDate("start_date").toLocalDate()), accountId);
    }

    @Override
    public List<FinancialAccountView> activeLiquidFinancialAccounts(Long accountId) {
        return jdbc.query("SELECT id, name, kind, status FROM financial_accounts WHERE account_id = ? AND status = 'ACTIVE' AND kind IN ('CASH', 'BANK_ACCOUNT', 'DIGITAL_WALLET') ORDER BY name",
                (rs, i) -> new FinancialAccountView(rs.getLong("id"), rs.getString("name"), rs.getString("kind"), rs.getString("status")), accountId);
    }
}
