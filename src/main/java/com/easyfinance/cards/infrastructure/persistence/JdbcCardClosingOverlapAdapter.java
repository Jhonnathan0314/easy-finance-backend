package com.easyfinance.cards.infrastructure.persistence;

import com.easyfinance.shared.application.CardClosingOverlapPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;

@Component
public class JdbcCardClosingOverlapAdapter implements CardClosingOverlapPort {

    private final JdbcTemplate jdbc;

    public JdbcCardClosingOverlapAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<String> warnings(Long accountId, Long paymentMethodId, LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            return List.of();
        }
        Boolean overlaps = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM card_statements s JOIN payment_method_account_links l ON l.account_id = s.account_id AND l.financial_account_id = s.financial_account_id "
                + "WHERE s.account_id = ? AND l.payment_method_id = ? AND l.status = 'ACTIVE' AND s.status = 'ACTIVE' AND s.period_start <= ? AND s.cut_date >= ?)", Boolean.class, accountId, paymentMethodId,
                Date.valueOf(to), Date.valueOf(from));
        return Boolean.TRUE.equals(overlaps) ? List.of(OVERLAP_WARNING) : List.of();
    }
}
