package com.easyfinance.debts.infrastructure.persistence;

import com.easyfinance.debts.application.port.out.DebtCashSupportPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.time.LocalDate;
import java.util.Optional;

@Repository
public class JdbcDebtCashSupportAdapter implements DebtCashSupportPort {

    private final JdbcTemplate jdbc;

    public JdbcDebtCashSupportAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<PaymentMethodFacts> lockPaymentMethod(Long accountId, Long paymentMethodId) {
        return jdbc.query("SELECT id, type, status FROM payment_methods WHERE account_id = ? AND id = ? FOR SHARE",
                (rs, n) -> new PaymentMethodFacts(rs.getLong("id"), rs.getString("type"), rs.getString("status")), accountId, paymentMethodId).stream().findFirst();
    }

    @Override
    public boolean isActiveMember(Long accountId, Long participantId) {
        return jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM account_participants WHERE account_id = ? AND participant_id = ? AND status = 'ACTIVE')", Boolean.class, accountId, participantId);
    }

    @Override
    public boolean activeIncomeExists(Long accountId, Long incomeId) {
        return jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM incomes WHERE account_id = ? AND id = ? AND status = 'ACTIVE')", Boolean.class, accountId, incomeId);
    }

    private Optional<Long> resolvedFinancialAccount(Long accountId, Long paymentMethodId, LocalDate date) {
        return jdbc.query("SELECT l.financial_account_id FROM payment_method_account_links l JOIN financial_accounts fa ON fa.account_id = l.account_id AND fa.id = l.financial_account_id "
                        + "WHERE l.account_id = ? AND l.payment_method_id = ? AND l.status = 'ACTIVE' AND ? >= l.effective_from AND (l.effective_to IS NULL OR ? <= l.effective_to) ORDER BY l.id LIMIT 1",
                (rs, n) -> rs.getLong(1), accountId, paymentMethodId, Date.valueOf(date), Date.valueOf(date)).stream().findFirst();
    }

    @Override
    public boolean hasLinkInForce(Long accountId, Long paymentMethodId, LocalDate date) {
        return resolvedFinancialAccount(accountId, paymentMethodId, date).isPresent();
    }

    @Override
    public Optional<LocalDate> openingDateOfResolvedAccount(Long accountId, Long paymentMethodId, LocalDate date) {
        Optional<Long> fa = resolvedFinancialAccount(accountId, paymentMethodId, date);
        if (fa.isEmpty()) {
            return Optional.empty();
        }
        jdbc.query("SELECT id FROM financial_accounts WHERE account_id = ? AND id = ? FOR SHARE", rs -> {
        }, accountId, fa.get());
        return jdbc.query("SELECT balance_date FROM financial_account_opening_balances WHERE account_id = ? AND financial_account_id = ? AND status = 'ACTIVE'",
                (rs, n) -> rs.getDate(1).toLocalDate(), accountId, fa.get()).stream().findFirst();
    }

    @Override
    public Optional<LocalDate> earliestOpeningDate(Long accountId) {
        return jdbc.query("SELECT MIN(balance_date) FROM financial_account_opening_balances WHERE account_id = ? AND status = 'ACTIVE'",
                (rs, n) -> rs.getDate(1) == null ? null : rs.getDate(1).toLocalDate(), accountId).stream().filter(java.util.Objects::nonNull).findFirst();
    }
}
