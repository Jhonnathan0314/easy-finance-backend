package com.easyfinance.cards.infrastructure.persistence;

import com.easyfinance.shared.application.CardLinkGuardPort;
import com.easyfinance.shared.domain.DetailedBusinessRuleViolationException.Detail;
import com.easyfinance.shared.domain.DetailedConflictException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Component
public class JdbcCardLinkGuardAdapter implements CardLinkGuardPort {

    private final JdbcTemplate jdbc;

    public JdbcCardLinkGuardAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireLinkChangeAllowed(Long accountId, Long paymentMethodId, Long newFinancialAccountId, LocalDate from) {
        Set<Long> involved = new LinkedHashSet<>(jdbc.queryForList("SELECT DISTINCT l.financial_account_id FROM payment_method_account_links l JOIN financial_accounts f ON f.account_id = l.account_id AND f.id = l.financial_account_id "
                + "WHERE l.account_id = ? AND l.payment_method_id = ? AND f.kind = 'CREDIT_CARD'", Long.class, accountId, paymentMethodId));
        boolean oldCards = !involved.isEmpty();
        if (newFinancialAccountId != null && Boolean.TRUE.equals(jdbc.queryForObject("SELECT kind = 'CREDIT_CARD' FROM financial_accounts WHERE account_id = ? AND id = ?", Boolean.class, accountId, newFinancialAccountId))) {
            involved.add(newFinancialAccountId);
        }
        if (newFinancialAccountId != null) {
            involved.remove(newFinancialAccountId);
            if (oldCards && involved.isEmpty() && jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM payment_method_account_links WHERE account_id = ? AND payment_method_id = ? AND financial_account_id = ?)", Boolean.class,
                    accountId, paymentMethodId, newFinancialAccountId)) {
                return;                                                                                   // same card again: nothing is reassigned
            }
            involved.add(newFinancialAccountId);
            if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT kind = 'CREDIT_CARD' FROM financial_accounts WHERE account_id = ? AND id = ?", Boolean.class, accountId, newFinancialAccountId))) {
                involved.remove(newFinancialAccountId);
            }
        } else if (involved.isEmpty()) {
            return;
        }
        if (involved.isEmpty()) {
            return;
        }
        Date since = Date.valueOf(from);
        long expenses = count("SELECT COUNT(*) FROM expenses WHERE account_id = ? AND payment_method_id = ? AND status = 'ACTIVE' AND expense_date >= ?", accountId, paymentMethodId, since);
        long debts = count("SELECT COUNT(*) FROM debts d JOIN expenses e ON e.account_id = d.account_id AND e.id = d.origin_expense_id WHERE d.account_id = ? AND d.source_type = 'INSTALLMENT_EXPENSE' AND d.state <> 'CANCELLED' "
                + "AND e.payment_method_id = ?", accountId, paymentMethodId);
        long refs = count("SELECT COUNT(*) FROM card_movements m JOIN expenses e ON e.account_id = m.account_id AND e.id = m.expense_id WHERE m.account_id = ? AND m.status = 'ACTIVE' AND e.payment_method_id = ?", accountId, paymentMethodId);
        if (expenses == 0 && debts == 0 && refs == 0) {
            return;                                                                                       // nothing historical is affected
        }
        long statements = 0;
        long compositions = 0;
        for (Long card : involved) {
            statements += count("SELECT COUNT(*) FROM card_statements WHERE account_id = ? AND financial_account_id = ? AND status = 'ACTIVE' AND cut_date >= ?", accountId, card, since);
            if (debts > 0) {
                compositions += count("SELECT COUNT(*) FROM card_opening_composition WHERE account_id = ? AND financial_account_id = ? AND status = 'ACTIVE'", accountId, card);
            }
        }
        boolean debtsWouldDouble = debts > 0 && newFinancialAccountId != null && oldCards && !involved.equals(Set.of(newFinancialAccountId));
        if (statements == 0 && compositions == 0 && refs == 0 && !debtsWouldDouble) {
            return;
        }
        List<Detail> details = new ArrayList<>();
        details.add(new Detail("cardFinancialAccountIds", involved.toString()));
        details.add(new Detail("expenses", String.valueOf(expenses)));
        details.add(new Detail("installmentDebts", String.valueOf(debts)));
        details.add(new Detail("cardMovements", String.valueOf(refs)));
        details.add(new Detail("statements", String.valueOf(statements)));
        details.add(new Detail("openingCompositions", String.valueOf(compositions)));
        throw new DetailedConflictException(CODE, "The payment method link cannot change: the credit card(s) already have installment debts, statements, an opening composition or card movements that depend on it. "
                + "Cancel or replace them first.", details);
    }
}
