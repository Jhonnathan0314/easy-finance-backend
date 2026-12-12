package com.easyfinance.liquidity.infrastructure.persistence;

import com.easyfinance.shared.application.FinancialAccountOwnershipPort;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.time.LocalDate;
import java.util.Objects;

@Repository
public class JdbcFinancialAccountOwnershipAdapter implements FinancialAccountOwnershipPort {

    private final JdbcTemplate jdbc;

    public JdbcFinancialAccountOwnershipAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void requireOwnedByMember(Long accountId, Long paymentMethodId, LocalDate date, Long memberParticipantId, String errorCode) {
        if (memberParticipantId == null || paymentMethodId == null || date == null) {
            return;
        }
        // Same link resolution as the liquidity views (ACTIVE link in force on the date) and the same rule as IncomeDestinationValidator: owner must be the member.
        var owners = jdbc.query("SELECT fa.id, fa.owner_participant_id FROM payment_method_account_links l JOIN financial_accounts fa ON fa.account_id = l.account_id AND fa.id = l.financial_account_id "
                        + "WHERE l.account_id = ? AND l.payment_method_id = ? AND l.status = 'ACTIVE' AND ? >= l.effective_from AND (l.effective_to IS NULL OR ? <= l.effective_to) ORDER BY l.id LIMIT 1 FOR SHARE OF fa",
                (rs, n) -> new Object[]{rs.getLong(1), rs.getObject(2) == null ? null : rs.getLong(2)}, accountId, paymentMethodId, Date.valueOf(date), Date.valueOf(date));
        if (owners.isEmpty()) {
            return;
        }
        if (!Objects.equals(owners.get(0)[1], memberParticipantId)) {
            throw new ForbiddenOperationException(errorCode, "A member can only move money of financial accounts it owns.");
        }
    }
}
