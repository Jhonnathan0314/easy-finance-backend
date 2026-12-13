package com.easyfinance.funds.infrastructure.persistence;

import com.easyfinance.funds.application.port.out.FundRepositoryPort;
import com.easyfinance.funds.domain.DatePrecision;
import com.easyfinance.funds.domain.FundKind;
import com.easyfinance.funds.domain.FundMath.Flow;
import com.easyfinance.funds.domain.FundScope;
import com.easyfinance.funds.domain.FundState;
import com.easyfinance.funds.domain.FundingMode;
import com.easyfinance.funds.domain.MovementType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class JdbcFundRepository implements FundRepositoryPort {

    /** EF-03 net amount of an expense (same expression as v_fe_expense_base / CashReferenceGuard). */
    static final String EFFECTIVE = """
            (CASE WHEN e.reconciled_debt_payment_id IS NULL THEN e.amount
                  WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - COALESCE((SELECT p.amount FROM debt_payments p WHERE p.account_id = e.account_id AND p.id = e.reconciled_debt_payment_id), 0)
                  ELSE 0 END)""";
    static final String EXPENSE_ACTIVE = "(e.status = 'ACTIVE' AND e.expense_type = 'SIMPLE' AND e.source_type <> 'DEBT_PAYMENT')";

    private static final String FUND_COLS = "id, account_id, name, kind, scope, owner_participant_id, held_financial_account_id, target_amount, target_date, target_date_precision, recurrence_months, "
            + "expected_amount, state, notes, version, renewal_count, created_at, updated_at, request_hash, card_financial_account_id";
    private static final String MOVEMENT_COLS = "id, fund_id, movement_type, amount, movement_date, funding_mode, transfer_id, expense_id, participant_id, reason, status, cancel_reason, replaces_movement_id, created_at, created_by, request_hash, card_payment_transfer_id";

    private final JdbcTemplate jdbc;

    public JdbcFundRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Long nullableLong(ResultSet rs, String col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    private static Integer nullableInt(ResultSet rs, String col) throws SQLException {
        int v = rs.getInt(col);
        return rs.wasNull() ? null : v;
    }

    private static LocalDate date(ResultSet rs, String col) throws SQLException {
        Date d = rs.getDate(col);
        return d == null ? null : d.toLocalDate();
    }

    private static final RowMapper<FundRow> FUND = (rs, n) -> new FundRow(rs.getLong("id"), rs.getLong("account_id"), rs.getString("name"), FundKind.valueOf(rs.getString("kind")),
            FundScope.valueOf(rs.getString("scope")), nullableLong(rs, "owner_participant_id"), nullableLong(rs, "held_financial_account_id"), rs.getBigDecimal("target_amount"), date(rs, "target_date"),
            DatePrecision.valueOf(rs.getString("target_date_precision")), nullableInt(rs, "recurrence_months"), rs.getBigDecimal("expected_amount"), FundState.valueOf(rs.getString("state")),
            rs.getString("notes"), rs.getLong("version"), rs.getInt("renewal_count"), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(), rs.getString("request_hash"), nullableLong(rs, "card_financial_account_id"));

    private static final RowMapper<MovementRow> MOVEMENT = (rs, n) -> new MovementRow(rs.getLong("id"), rs.getLong("fund_id"), MovementType.valueOf(rs.getString("movement_type")), rs.getBigDecimal("amount"),
            date(rs, "movement_date"), FundingMode.valueOf(rs.getString("funding_mode")), nullableLong(rs, "transfer_id"), nullableLong(rs, "expense_id"), rs.getLong("participant_id"), rs.getString("reason"),
            rs.getString("status"), rs.getString("cancel_reason"), nullableLong(rs, "replaces_movement_id"), rs.getTimestamp("created_at").toInstant(), nullableLong(rs, "created_by"), rs.getString("request_hash"), nullableLong(rs, "card_payment_transfer_id"));

    private static final RowMapper<HistoryRow> HISTORY = (rs, n) -> new HistoryRow(rs.getLong("id"), rs.getLong("fund_id"), rs.getString("change_type"), rs.getInt("sequence_number"),
            rs.getBigDecimal("previous_target_amount"), date(rs, "previous_target_date"), DatePrecision.valueOf(rs.getString("previous_target_date_precision")), rs.getBigDecimal("previous_expected_amount"),
            nullableInt(rs, "previous_recurrence_months"), FundState.valueOf(rs.getString("previous_state")), rs.getBigDecimal("new_target_amount"), date(rs, "new_target_date"),
            DatePrecision.valueOf(rs.getString("new_target_date_precision")), rs.getBigDecimal("new_expected_amount"), nullableInt(rs, "new_recurrence_months"), rs.getBigDecimal("balance_at_change"),
            rs.getString("reason"), rs.getTimestamp("changed_at").toInstant(), nullableLong(rs, "changed_by"), rs.getString("request_hash"));

    private static Date sql(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    // ------------------------------------------------------------------------------------------------ locks
    @Override
    public void lockIdempotencyKey(long accountId, String scope, String key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('funds_idem:' || ?::text || ':' || ? || ':' || ?, 0))", rs -> {
        }, accountId, scope, key);
    }

    @Override
    public Optional<FundRow> lockFund(long accountId, long fundId) {
        return jdbc.query("SELECT " + FUND_COLS + " FROM funds WHERE account_id = ? AND id = ? FOR UPDATE", FUND, accountId, fundId).stream().findFirst();
    }

    @Override
    public void lockFinancialAccountShared(long accountId, long financialAccountId) {
        jdbc.query("SELECT id FROM financial_accounts WHERE account_id = ? AND id = ? FOR SHARE", rs -> {
        }, accountId, financialAccountId);
    }

    // ------------------------------------------------------------------------------------------------ funds
    @Override
    public FundRow insertFund(long accountId, String name, String normalizedName, FundKind kind, FundScope scope, Long owner, Long held, BigDecimal targetAmount, LocalDate targetDate, DatePrecision precision,
                              Integer recurrenceMonths, BigDecimal expectedAmount, String notes, String key, String requestHash, Long by) {
        return jdbc.queryForObject("INSERT INTO funds (account_id, name, normalized_name, kind, scope, owner_participant_id, held_financial_account_id, target_amount, target_date, target_date_precision, "
                + "recurrence_months, expected_amount, notes, idempotency_key, request_hash, created_by, updated_by) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING " + FUND_COLS, FUND,
                accountId, name, normalizedName, kind.name(), scope.name(), owner, held, targetAmount, sql(targetDate), precision.name(), recurrenceMonths, expectedAmount, notes, key, requestHash, by, by);
    }

    @Override
    public Optional<FundRow> findFund(long accountId, long fundId) {
        return jdbc.query("SELECT " + FUND_COLS + " FROM funds WHERE account_id = ? AND id = ?", FUND, accountId, fundId).stream().findFirst();
    }

    @Override
    public Optional<FundRow> fundByKey(long accountId, String key) {
        return jdbc.query("SELECT " + FUND_COLS + " FROM funds WHERE account_id = ? AND idempotency_key = ?", FUND, accountId, key).stream().findFirst();
    }

    @Override
    public List<FundRow> listFunds(long accountId, FundKind kind, FundScope scope, FundState state) {
        return jdbc.query("SELECT " + FUND_COLS + " FROM funds WHERE account_id = ? AND (CAST(? AS varchar) IS NULL OR kind = ?) AND (CAST(? AS varchar) IS NULL OR scope = ?) "
                        + "AND (CAST(? AS varchar) IS NULL OR state = ?) ORDER BY id", FUND, accountId, kind == null ? null : kind.name(), kind == null ? null : kind.name(), scope == null ? null : scope.name(),
                scope == null ? null : scope.name(), state == null ? null : state.name(), state == null ? null : state.name());
    }

    @Override
    public FundRow saveFund(FundRow n, String normalizedName, Long by) {
        return jdbc.queryForObject("UPDATE funds SET name = ?, normalized_name = ?, notes = ?, target_amount = ?, target_date = ?, target_date_precision = ?, recurrence_months = ?, expected_amount = ?, "
                + "card_financial_account_id = ?, state = ?, renewal_count = ?, closed_at = CASE WHEN ? = 'CLOSED' THEN NOW() ELSE NULL END, version = version + 1, updated_at = NOW(), updated_by = ? WHERE account_id = ? AND id = ? RETURNING "
                + FUND_COLS, FUND, n.name(), normalizedName, n.notes(), n.targetAmount(), sql(n.targetDate()), n.precision().name(), n.recurrenceMonths(), n.expectedAmount(), n.cardFinancialAccountId(), n.state().name(), n.renewalCount(),
                n.state().name(), by, n.accountId(), n.id());
    }

    @Override
    public boolean liveNameExists(long accountId, String normalizedName, Long exceptId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM funds WHERE account_id = ? AND normalized_name = ? AND state <> 'ARCHIVED' AND (CAST(? AS bigint) IS NULL OR id <> ?))",
                Boolean.class, accountId, normalizedName, exceptId, exceptId));
    }

    @Override
    public boolean isActiveMember(long accountId, long participantId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM account_participants WHERE account_id = ? AND participant_id = ? AND status = 'ACTIVE')", Boolean.class, accountId, participantId));
    }

    // ------------------------------------------------------------------------------------------------ history
    @Override
    public HistoryRow insertHistory(long accountId, long fundId, String changeType, int sequence, FundRow p, FundRow n, BigDecimal balance, String reason, String key, String requestHash, Long by) {
        return jdbc.queryForObject("INSERT INTO fund_target_history (account_id, fund_id, change_type, sequence_number, previous_target_amount, previous_target_date, previous_target_date_precision, "
                + "previous_expected_amount, previous_recurrence_months, previous_state, new_target_amount, new_target_date, new_target_date_precision, new_expected_amount, new_recurrence_months, "
                + "balance_at_change, reason, idempotency_key, request_hash, changed_by) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id, fund_id, change_type, sequence_number, "
                + "previous_target_amount, previous_target_date, previous_target_date_precision, previous_expected_amount, previous_recurrence_months, previous_state, new_target_amount, new_target_date, "
                + "new_target_date_precision, new_expected_amount, new_recurrence_months, balance_at_change, reason, changed_at, changed_by, request_hash", HISTORY, accountId, fundId, changeType, sequence,
                p.targetAmount(), sql(p.targetDate()), p.precision().name(), p.expectedAmount(), p.recurrenceMonths(), p.state().name(), n.targetAmount(), sql(n.targetDate()), n.precision().name(),
                n.expectedAmount(), n.recurrenceMonths(), balance, reason, key, requestHash, by);
    }

    private static final String HISTORY_COLS = "id, fund_id, change_type, sequence_number, previous_target_amount, previous_target_date, previous_target_date_precision, previous_expected_amount, "
            + "previous_recurrence_months, previous_state, new_target_amount, new_target_date, new_target_date_precision, new_expected_amount, new_recurrence_months, balance_at_change, reason, changed_at, changed_by, request_hash";

    @Override
    public Optional<HistoryRow> historyByKey(long accountId, long fundId, String key) {
        return jdbc.query("SELECT " + HISTORY_COLS + " FROM fund_target_history WHERE account_id = ? AND fund_id = ? AND idempotency_key = ?", HISTORY, accountId, fundId, key).stream().findFirst();
    }

    @Override
    public List<HistoryRow> history(long accountId, long fundId) {
        return jdbc.query("SELECT " + HISTORY_COLS + " FROM fund_target_history WHERE account_id = ? AND fund_id = ? ORDER BY id", HISTORY, accountId, fundId);
    }

    // ------------------------------------------------------------------------------------------------ movements
    @Override
    public MovementRow insertMovement(long accountId, long fundId, MovementType type, BigDecimal amount, LocalDate date, FundingMode mode, Long transferId, Long expenseId, long participantId, String reason,
                                      Long replacesMovementId, String key, String requestHash, Long by, Long cardPaymentTransferId) {
        return jdbc.queryForObject("INSERT INTO fund_movements (account_id, fund_id, movement_type, amount, movement_date, funding_mode, transfer_id, expense_id, participant_id, reason, replaces_movement_id, "
                + "idempotency_key, request_hash, created_by, card_payment_transfer_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING " + MOVEMENT_COLS, MOVEMENT, accountId, fundId, type.name(), amount, sql(date), mode.name(), transferId,
                expenseId, participantId, reason, replacesMovementId, key, requestHash, by, cardPaymentTransferId);
    }

    @Override
    public BigDecimal cardPaymentReferenced(long accountId, long transferId, Long excludeMovementId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM fund_movements WHERE account_id = ? AND card_payment_transfer_id = ? AND status = 'ACTIVE' AND (CAST(? AS bigint) IS NULL OR id <> ?)",
                BigDecimal.class, accountId, transferId, excludeMovementId, excludeMovementId);
    }

    @Override
    public long activeCardWithdrawals(long accountId, long fundId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fund_movements WHERE account_id = ? AND fund_id = ? AND card_payment_transfer_id IS NOT NULL AND status = 'ACTIVE'", Long.class, accountId, fundId);
    }

    @Override
    public Optional<MovementRow> findMovement(long accountId, long fundId, long movementId) {
        return jdbc.query("SELECT " + MOVEMENT_COLS + " FROM fund_movements WHERE account_id = ? AND fund_id = ? AND id = ?", MOVEMENT, accountId, fundId, movementId).stream().findFirst();
    }

    @Override
    public Optional<MovementRow> movementByKey(long accountId, long fundId, String key) {
        return jdbc.query("SELECT " + MOVEMENT_COLS + " FROM fund_movements WHERE account_id = ? AND fund_id = ? AND idempotency_key = ?", MOVEMENT, accountId, fundId, key).stream().findFirst();
    }

    @Override
    public List<MovementRow> listMovements(long accountId, long fundId, String status, int page, int size) {
        return jdbc.query("SELECT " + MOVEMENT_COLS + " FROM fund_movements WHERE account_id = ? AND fund_id = ? AND (CAST(? AS varchar) IS NULL OR status = ?) ORDER BY movement_date DESC, id DESC LIMIT ? OFFSET ?",
                MOVEMENT, accountId, fundId, status, status, size, (long) page * size);
    }

    @Override
    public long countMovements(long accountId, long fundId, String status) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fund_movements WHERE account_id = ? AND fund_id = ? AND (CAST(? AS varchar) IS NULL OR status = ?)", Long.class, accountId, fundId, status, status);
    }

    @Override
    public void cancelMovement(long accountId, long movementId, String reason, Long by) {
        jdbc.update("UPDATE fund_movements SET status = 'CANCELLED', cancel_reason = ?, cancelled_at = NOW(), cancelled_by = ? WHERE account_id = ? AND id = ? AND status = 'ACTIVE'", reason, by, accountId, movementId);
    }

    @Override
    public Optional<MovementRow> activeOpening(long accountId, long fundId) {
        return jdbc.query("SELECT " + MOVEMENT_COLS + " FROM fund_movements WHERE account_id = ? AND fund_id = ? AND movement_type = 'OPENING_BALANCE' AND status = 'ACTIVE'", MOVEMENT, accountId, fundId).stream().findFirst();
    }

    @Override
    public List<Flow> activeFlows(long accountId, long fundId) {
        return jdbc.query("SELECT id, movement_date, CASE WHEN movement_type IN ('OPENING_BALANCE','CONTRIBUTION') THEN amount ELSE -amount END AS signed FROM fund_movements "
                + "WHERE account_id = ? AND fund_id = ? AND status = 'ACTIVE' ORDER BY movement_date, id", (rs, n) -> new Flow(rs.getLong("id"), date(rs, "movement_date"), rs.getBigDecimal("signed")), accountId, fundId);
    }

    @Override
    public Map<Long, BigDecimal> balancesAt(long accountId, LocalDate asOf) {
        Map<Long, BigDecimal> out = new LinkedHashMap<>();
        jdbc.query("SELECT f.id AS fund_id, COALESCE(SUM(CASE WHEN m.movement_type IN ('OPENING_BALANCE','CONTRIBUTION') THEN m.amount ELSE -m.amount END), 0) AS balance FROM funds f "
                + "LEFT JOIN fund_movements m ON m.account_id = f.account_id AND m.fund_id = f.id AND m.status = 'ACTIVE' AND m.movement_date <= ? WHERE f.account_id = ? GROUP BY f.id ORDER BY f.id", rs -> {
            out.put(rs.getLong("fund_id"), rs.getBigDecimal("balance"));
        }, sql(asOf), accountId);
        return out;
    }

    // ------------------------------------------------------------------------------------------------ referenced records
    @Override
    public Optional<FaRow> findFinancialAccount(long accountId, long id) {
        return jdbc.query("SELECT id, name, kind, owner_participant_id, status FROM financial_accounts WHERE account_id = ? AND id = ?",
                (rs, n) -> new FaRow(rs.getLong("id"), rs.getString("name"), rs.getString("kind"), nullableLong(rs, "owner_participant_id"), rs.getString("status")), accountId, id).stream().findFirst();
    }

    @Override
    public Optional<TransferRef> findTransfer(long accountId, long transferId, boolean forUpdate) {
        return jdbc.query("SELECT id, from_financial_account_id, to_financial_account_id, amount, status, transfer_kind FROM account_transfers WHERE account_id = ? AND id = ?" + (forUpdate ? " FOR UPDATE" : ""),
                (rs, n) -> new TransferRef(rs.getLong("id"), rs.getLong("from_financial_account_id"), rs.getLong("to_financial_account_id"), rs.getBigDecimal("amount"), rs.getString("status"), rs.getString("transfer_kind")),
                accountId, transferId).stream().findFirst();
    }

    @Override
    public List<TransferCandidate> activeAssetTransfersInto(long accountId, long toFinancialAccountId) {
        return jdbc.query("SELECT t.id, t.transfer_date, t.amount, t.from_financial_account_id, fa.name AS from_name, t.description FROM account_transfers t "
                + "JOIN financial_accounts fa ON fa.account_id = t.account_id AND fa.id = t.from_financial_account_id "
                + "WHERE t.account_id = ? AND t.to_financial_account_id = ? AND t.status = 'ACTIVE' AND t.transfer_kind = 'ASSET_TRANSFER' ORDER BY t.transfer_date DESC, t.id DESC",
                (rs, n) -> new TransferCandidate(rs.getLong("id"), rs.getDate("transfer_date").toLocalDate(), rs.getBigDecimal("amount"), rs.getLong("from_financial_account_id"), rs.getString("from_name"), rs.getString("description")),
                accountId, toFinancialAccountId);
    }

    @Override
    public List<TransferCandidate> activeLiabilityPaymentsInto(long accountId, long cardFinancialAccountId) {
        return jdbc.query("SELECT t.id, t.transfer_date, t.amount, t.from_financial_account_id, fa.name AS from_name, t.description FROM account_transfers t "
                + "JOIN financial_accounts fa ON fa.account_id = t.account_id AND fa.id = t.from_financial_account_id "
                + "WHERE t.account_id = ? AND t.to_financial_account_id = ? AND t.status = 'ACTIVE' AND t.transfer_kind = 'LIABILITY_PAYMENT' ORDER BY t.transfer_date DESC, t.id DESC",
                (rs, n) -> new TransferCandidate(rs.getLong("id"), rs.getDate("transfer_date").toLocalDate(), rs.getBigDecimal("amount"), rs.getLong("from_financial_account_id"), rs.getString("from_name"), rs.getString("description")),
                accountId, cardFinancialAccountId);
    }

    @Override
    public BigDecimal transferReferenced(long accountId, long transferId, Long excludeMovementId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM fund_movements WHERE account_id = ? AND transfer_id = ? AND status = 'ACTIVE' AND (CAST(? AS bigint) IS NULL OR id <> ?)",
                BigDecimal.class, accountId, transferId, excludeMovementId, excludeMovementId);
    }

    @Override
    public Optional<ExpenseRef> findExpense(long accountId, long expenseId, boolean forUpdate) {
        return jdbc.query("SELECT " + EXPENSE_ACTIVE + " AS active, " + EFFECTIVE + " AS effective FROM expenses e WHERE e.account_id = ? AND e.id = ?" + (forUpdate ? " FOR UPDATE OF e" : ""),
                (rs, n) -> new ExpenseRef(rs.getBoolean("active"), rs.getBigDecimal("effective")), accountId, expenseId).stream().findFirst();
    }

    @Override
    public BigDecimal expenseUtilized(long accountId, long expenseId, Long excludeMovementId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM fund_movements WHERE account_id = ? AND expense_id = ? AND movement_type = 'UTILIZATION' AND status = 'ACTIVE' AND (CAST(? AS bigint) IS NULL OR id <> ?)",
                BigDecimal.class, accountId, expenseId, excludeMovementId, excludeMovementId);
    }

    // ------------------------------------------------------------------------------------------------ warnings and coverage
    @Override
    public List<ReferenceIssue> referenceIssues(long accountId, Collection<Long> fundIds) {
        if (fundIds.isEmpty()) {
            return List.of();
        }
        Long[] ids = fundIds.toArray(Long[]::new);
        List<ReferenceIssue> out = new ArrayList<>();
        // expenses: unavailable (cancelled / not simple / debt payment) or utilizations above the effective amount
        out.addAll(jdbc.query("SELECT m.fund_id, MIN(m.id) AS movement_id, m.expense_id AS record_id, " + EXPENSE_ACTIVE + " AS active, " + EFFECTIVE + " AS effective, "
                + "(SELECT COALESCE(SUM(u.amount), 0) FROM fund_movements u WHERE u.account_id = m.account_id AND u.expense_id = m.expense_id AND u.movement_type = 'UTILIZATION' AND u.status = 'ACTIVE') AS referenced "
                + "FROM fund_movements m JOIN expenses e ON e.account_id = m.account_id AND e.id = m.expense_id WHERE m.account_id = ? AND m.fund_id = ANY (?) AND m.status = 'ACTIVE' "
                + "AND m.movement_type = 'UTILIZATION' AND m.expense_id IS NOT NULL GROUP BY m.fund_id, m.account_id, m.expense_id, e.status, e.expense_type, e.source_type, e.amount, e.account_id, e.id, "
                + "e.reconciled_debt_payment_id, e.reconciliation_difference_treatment ORDER BY m.fund_id, m.expense_id", (rs, n) -> {
            boolean active = rs.getBoolean("active");
            BigDecimal effective = rs.getBigDecimal("effective");
            BigDecimal referenced = rs.getBigDecimal("referenced");
            if (!active) {
                return new ReferenceIssue(rs.getLong("fund_id"), rs.getLong("movement_id"), "EXPENSE", rs.getLong("record_id"), "FUND_REFERENCE_RECORD_UNAVAILABLE", referenced, effective);
            }
            return referenced.compareTo(effective) > 0 ? new ReferenceIssue(rs.getLong("fund_id"), rs.getLong("movement_id"), "EXPENSE", rs.getLong("record_id"), "FUND_REFERENCE_EXCEEDS_RECORD", referenced, effective) : null;
        }, accountId, ids).stream().filter(java.util.Objects::nonNull).toList());
        out.addAll(jdbc.query("SELECT m.fund_id, MIN(m.id) AS movement_id, m.transfer_id AS record_id, t.status, t.amount, f.held_financial_account_id, t.to_financial_account_id, "
                + "(SELECT COALESCE(SUM(u.amount), 0) FROM fund_movements u WHERE u.account_id = m.account_id AND u.transfer_id = m.transfer_id AND u.status = 'ACTIVE') AS referenced "
                + "FROM fund_movements m JOIN account_transfers t ON t.account_id = m.account_id AND t.id = m.transfer_id JOIN funds f ON f.account_id = m.account_id AND f.id = m.fund_id "
                + "WHERE m.account_id = ? AND m.fund_id = ANY (?) AND m.status = 'ACTIVE' AND m.transfer_id IS NOT NULL GROUP BY m.fund_id, m.account_id, m.transfer_id, t.status, t.amount, f.held_financial_account_id, "
                + "t.to_financial_account_id ORDER BY m.fund_id, m.transfer_id", (rs, n) -> {
            BigDecimal referenced = rs.getBigDecimal("referenced");
            BigDecimal amount = rs.getBigDecimal("amount");
            if (!"ACTIVE".equals(rs.getString("status"))) {
                return new ReferenceIssue(rs.getLong("fund_id"), rs.getLong("movement_id"), "TRANSFER", rs.getLong("record_id"), "FUND_REFERENCE_RECORD_UNAVAILABLE", referenced, amount);
            }
            return referenced.compareTo(amount) > 0 ? new ReferenceIssue(rs.getLong("fund_id"), rs.getLong("movement_id"), "TRANSFER", rs.getLong("record_id"), "FUND_REFERENCE_EXCEEDS_RECORD", referenced, amount) : null;
        }, accountId, ids).stream().filter(java.util.Objects::nonNull).toList());
        return out;
    }

    @Override
    public List<CoverageLine> coverageOfExpense(long accountId, long expenseId) {
        return jdbc.query("SELECT f.id AS fund_id, f.name, f.scope, f.owner_participant_id, m.id AS movement_id, m.amount, m.movement_date FROM fund_movements m JOIN funds f ON f.account_id = m.account_id AND f.id = m.fund_id "
                + "WHERE m.account_id = ? AND m.expense_id = ? AND m.movement_type = 'UTILIZATION' AND m.status = 'ACTIVE' ORDER BY m.movement_date, m.id",
                (rs, n) -> new CoverageLine(rs.getLong("fund_id"), rs.getString("name"), FundScope.valueOf(rs.getString("scope")), nullableLong(rs, "owner_participant_id"), rs.getLong("movement_id"),
                        rs.getBigDecimal("amount"), date(rs, "movement_date")), accountId, expenseId);
    }
}
