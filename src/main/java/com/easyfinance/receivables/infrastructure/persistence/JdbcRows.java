package com.easyfinance.receivables.infrastructure.persistence;

import com.easyfinance.receivables.domain.CashReferenceKind;
import com.easyfinance.receivables.domain.CashReference;
import com.easyfinance.receivables.domain.CancelKind;
import com.easyfinance.receivables.domain.CashEffect;
import com.easyfinance.receivables.domain.CashNoneReason;
import com.easyfinance.receivables.domain.CounterpartyRecord;
import com.easyfinance.receivables.domain.CounterpartyRelationship;
import com.easyfinance.receivables.domain.CounterpartyStatus;
import com.easyfinance.receivables.domain.DatePrecision;
import com.easyfinance.receivables.domain.InterestPolicy;
import com.easyfinance.receivables.domain.MovementRecord;
import com.easyfinance.receivables.domain.MovementStatus;
import com.easyfinance.receivables.domain.MovementType;
import com.easyfinance.receivables.domain.PartialDate;
import com.easyfinance.receivables.domain.Periodicity;
import com.easyfinance.receivables.domain.PriorRecoveryEvidence;
import com.easyfinance.receivables.domain.ReceivableRecord;
import com.easyfinance.receivables.domain.ReceivableState;
import com.easyfinance.receivables.domain.ScheduleKind;
import com.easyfinance.receivables.domain.TermsRecord;
import com.easyfinance.receivables.domain.TermsScope;
import com.easyfinance.receivables.domain.TermsStatus;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/** Row mappers of the receivables tables (SQL is the single source of truth of the module; no JPA entities). */
final class JdbcRows {

    private JdbcRows() {
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    static PartialDate partialDate(ResultSet rs, String dateColumn, String precisionColumn) throws SQLException {
        LocalDate date = rs.getObject(dateColumn, LocalDate.class);
        return new PartialDate(date, DatePrecision.valueOf(rs.getString(precisionColumn)));
    }

    static <E extends Enum<E>> E enumOrNull(Class<E> type, String value) {
        return value == null ? null : Enum.valueOf(type, value);
    }

    static final RowMapper<CounterpartyRecord> COUNTERPARTY = (rs, n) -> new CounterpartyRecord(
            rs.getLong("id"), rs.getLong("account_id"), rs.getString("name"), rs.getString("normalized_name"),
            enumOrNull(CounterpartyRelationship.class, rs.getString("relationship")), rs.getString("notes"),
            CounterpartyStatus.valueOf(rs.getString("status")), instant(rs, "created_at"), instant(rs, "updated_at"));

    static final RowMapper<ReceivableRecord> RECEIVABLE = (rs, n) -> new ReceivableRecord(
            rs.getLong("id"), rs.getLong("account_id"), rs.getLong("counterparty_id"), rs.getLong("owner_participant_id"),
            rs.getString("name"), rs.getString("description"), rs.getString("notes"), ReceivableState.valueOf(rs.getString("state")),
            rs.getBigDecimal("reported_original_principal"), PriorRecoveryEvidence.valueOf(rs.getString("prior_recovery_evidence")),
            partialDate(rs, "originated_on", "originated_precision"),
            rs.getBigDecimal("opening_principal"), rs.getBigDecimal("disbursed_principal_registered"),
            rs.getBigDecimal("recovered_principal_registered"), rs.getBigDecimal("interest_collected_registered"),
            rs.getBigDecimal("principal_outstanding"), rs.getLong("ledger_revision"), instant(rs, "cancelled_at"), rs.getString("cancel_reason"),
            instant(rs, "created_at"), instant(rs, "updated_at"));

    private static CashReference reference(java.sql.ResultSet rs) throws java.sql.SQLException {
        CashReferenceKind kind = enumOrNull(CashReferenceKind.class, rs.getString("cash_reference_kind"));
        return kind == null ? null : new CashReference(kind, nullableLong(rs, "cash_reference_id"), rs.getString("cash_reference_text"));
    }

    static final RowMapper<MovementRecord> MOVEMENT = (rs, n) -> new MovementRecord(
            rs.getLong("id"), rs.getLong("account_id"), rs.getLong("receivable_id"), MovementType.valueOf(rs.getString("movement_type")),
            rs.getBigDecimal("capital_amount"), rs.getBigDecimal("interest_amount"), partialDate(rs, "movement_date", "date_precision"),
            CashEffect.valueOf(rs.getString("cash_effect")), enumOrNull(CashNoneReason.class, rs.getString("cash_none_reason")), reference(rs),
            nullableLong(rs, "payment_method_id"), nullableLong(rs, "participant_id"), MovementStatus.valueOf(rs.getString("status")),
            enumOrNull(CancelKind.class, rs.getString("cancel_kind")), instant(rs, "cancelled_at"), rs.getString("cancel_reason"),
            nullableLong(rs, "replaces_movement_id"), rs.getString("notes"), instant(rs, "created_at"));

    static final RowMapper<TermsRecord> TERMS = (rs, n) -> {
        int count = rs.getInt("agreed_installment_count");
        Integer installmentCount = rs.wasNull() ? null : count;
        return new TermsRecord(
                rs.getLong("id"), rs.getLong("account_id"), rs.getLong("receivable_id"), rs.getInt("version_number"), rs.getInt("logical_position"),
                TermsScope.valueOf(rs.getString("scope")), ScheduleKind.valueOf(rs.getString("schedule_kind")), installmentCount,
                rs.getBigDecimal("installment_amount"), enumOrNull(Periodicity.class, rs.getString("periodicity")),
                InterestPolicy.valueOf(rs.getString("interest_policy")), rs.getBigDecimal("stated_periodic_rate"),
                partialDate(rs, "effective_on", "effective_precision"), rs.getString("reason"), rs.getString("notes"),
                TermsStatus.valueOf(rs.getString("status")), instant(rs, "voided_at"), rs.getString("void_reason"),
                nullableLong(rs, "replaces_version_id"), instant(rs, "created_at"));
    };
}
