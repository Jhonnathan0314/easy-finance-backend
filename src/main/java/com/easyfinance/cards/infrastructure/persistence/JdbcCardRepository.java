package com.easyfinance.cards.infrastructure.persistence;

import com.easyfinance.cards.application.port.out.CardRepositoryPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Plain JDBC: the module reads the EF-11 / EF-08 views and writes only its own tables. */
@Repository
public class JdbcCardRepository implements CardRepositoryPort {

    private final JdbcTemplate jdbc;

    public JdbcCardRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Date sql(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static LocalDate local(ResultSet rs, String column) throws SQLException {
        Date d = rs.getDate(column);
        return d == null ? null : d.toLocalDate();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column);
        return rs.wasNull() ? null : v;
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        int v = rs.getInt(column);
        return rs.wasNull() ? null : v;
    }

    @Override
    public void lockIdempotencyKey(long accountId, String scope, String key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('cards_idem:' || ?::text || ':' || ? || ':' || ?, 0))", rs -> {
        }, accountId, scope, key);
    }

    @Override
    public void lockCard(long accountId, long financialAccountId) {
        jdbc.query("SELECT id FROM financial_accounts WHERE account_id = ? AND id = ? FOR UPDATE", rs -> {
        }, accountId, financialAccountId);
    }

    // ------------------------------------------------------------------------------------------------ terms
    private static final String TERMS_COLUMNS = "id, financial_account_id, effective_from, effective_to, credit_limit, cut_rule, cut_day, due_rule, due_days, due_day, ea_rate, monthly_rate, default_rate, note, status, created_at, request_hash";
    private static final RowMapper<TermsRow> TERMS = (rs, n) -> new TermsRow(rs.getLong("id"), rs.getLong("financial_account_id"), local(rs, "effective_from"), local(rs, "effective_to"),
            rs.getBigDecimal("credit_limit"), rs.getString("cut_rule"), nullableInt(rs, "cut_day"), rs.getString("due_rule"), nullableInt(rs, "due_days"), nullableInt(rs, "due_day"),
            rs.getBigDecimal("ea_rate"), rs.getBigDecimal("monthly_rate"), rs.getBigDecimal("default_rate"), rs.getString("note"), rs.getString("status"), rs.getTimestamp("created_at").toInstant(),
            rs.getString("request_hash"));

    @Override
    public TermsRow insertTerms(long accountId, long fa, LocalDate from, BigDecimal limit, String cutRule, Integer cutDay, String dueRule, Integer dueDays, Integer dueDay, BigDecimal ea, BigDecimal monthly,
                                BigDecimal def, String note, String key, String requestHash, Long by) {
        return jdbc.queryForObject("INSERT INTO card_terms (account_id, financial_account_id, effective_from, credit_limit, cut_rule, cut_day, due_rule, due_days, due_day, ea_rate, monthly_rate, default_rate, note, "
                + "idempotency_key, request_hash, created_by) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING " + TERMS_COLUMNS, TERMS, accountId, fa, sql(from), limit, cutRule, cutDay, dueRule, dueDays, dueDay, ea,
                monthly, def, note, key, requestHash, by);
    }

    @Override
    public Optional<TermsRow> termsByKey(long accountId, String key) {
        return jdbc.query("SELECT " + TERMS_COLUMNS + " FROM card_terms WHERE account_id = ? AND idempotency_key = ?", TERMS, accountId, key).stream().findFirst();
    }

    @Override
    public List<TermsRow> listTerms(long accountId, long fa, boolean includeCancelled) {
        return jdbc.query("SELECT " + TERMS_COLUMNS + " FROM card_terms WHERE account_id = ? AND financial_account_id = ?" + (includeCancelled ? "" : " AND status = 'ACTIVE'") + " ORDER BY effective_from, id",
                TERMS, accountId, fa);
    }

    @Override
    public void closeTerms(long accountId, long termsId, LocalDate effectiveTo, Long by) {
        jdbc.update("UPDATE card_terms SET effective_to = ?, closed_at = NOW(), closed_by = ? WHERE account_id = ? AND id = ?", sql(effectiveTo), by, accountId, termsId);
    }

    // ------------------------------------------------------------------------------------------------ composition
    private static final String COMP_COLUMNS = "id, financial_account_id, as_of_date, declared_total, installment_capital, installment_debt_ids::text AS debt_ids, installment_hash, revolving_balance, note, status, created_at, request_hash";
    private static final RowMapper<CompositionRow> COMP = (rs, n) -> new CompositionRow(rs.getLong("id"), rs.getLong("financial_account_id"), local(rs, "as_of_date"), rs.getBigDecimal("declared_total"),
            rs.getBigDecimal("installment_capital"), ids(rs.getString("debt_ids")), rs.getString("installment_hash"), rs.getBigDecimal("revolving_balance"), rs.getString("note"), rs.getString("status"),
            rs.getTimestamp("created_at").toInstant(), rs.getString("request_hash"));

    private static List<Long> ids(String json) {
        List<Long> out = new ArrayList<>();
        String body = json == null ? "" : json.replaceAll("[\\[\\]\\s]", "");
        if (!body.isEmpty()) {
            for (String part : body.split(",")) {
                out.add(Long.parseLong(part));
            }
        }
        return out;
    }

    @Override
    public Optional<CompositionRow> activeComposition(long accountId, long fa) {
        return jdbc.query("SELECT " + COMP_COLUMNS + " FROM card_opening_composition WHERE account_id = ? AND financial_account_id = ? AND status = 'ACTIVE'", COMP, accountId, fa).stream().findFirst();
    }

    @Override
    public Optional<CompositionRow> compositionByKey(long accountId, String key) {
        return jdbc.query("SELECT " + COMP_COLUMNS + " FROM card_opening_composition WHERE account_id = ? AND idempotency_key = ?", COMP, accountId, key).stream().findFirst();
    }

    @Override
    public CompositionRow insertComposition(long accountId, long fa, LocalDate asOf, BigDecimal declaredTotal, BigDecimal installmentCapital, List<Long> debtIds, String hash, String note, String key,
                                            String requestHash, Long by) {
        return jdbc.queryForObject("INSERT INTO card_opening_composition (account_id, financial_account_id, as_of_date, declared_total, installment_capital, installment_debt_ids, installment_hash, revolving_balance, "
                + "note, idempotency_key, request_hash, created_by) VALUES (?,?,?,?,?,?::jsonb,?,?,?,?,?,?) RETURNING " + COMP_COLUMNS, COMP, accountId, fa, sql(asOf), declaredTotal, installmentCapital,
                debtIds.toString(), hash, declaredTotal.subtract(installmentCapital), note, key, requestHash, by);
    }

    @Override
    public void cancelComposition(long accountId, long id, Long by) {
        jdbc.update("UPDATE card_opening_composition SET status = 'CANCELLED', cancelled_at = NOW(), cancelled_by = ? WHERE account_id = ? AND id = ?", by, accountId, id);
    }

    // ------------------------------------------------------------------------------------------------ installment debts
    /**
     * An installment debt belongs to the card when the payment method of its origin purchase is (or ever was) linked to that card account: the link does NOT have to exist on the purchase date
     * (COR-05: purchases older than the link). The caller bounds the purchase date.
     */
    private static final String INSTALLMENT_BASE = "FROM debts d JOIN expenses e ON e.account_id = d.account_id AND e.id = d.origin_expense_id "
            + "WHERE d.account_id = ? AND d.source_type = 'INSTALLMENT_EXPENSE' AND d.state <> 'CANCELLED' AND e.status = 'ACTIVE' "
            + "AND EXISTS (SELECT 1 FROM payment_method_account_links l WHERE l.account_id = e.account_id AND l.payment_method_id = e.payment_method_id AND l.financial_account_id = ?) ";

    @Override
    public List<InstallmentDebt> installmentDebtsAt(long accountId, long fa, LocalDate asOf) {
        return jdbc.query("SELECT d.id, d.name, GREATEST(d.remaining_amount - COALESCE((SELECT SUM(c.delta) FROM v_debt_principal_changes c WHERE c.account_id = d.account_id AND c.debt_id = d.id AND c.change_date > ?), 0), 0) AS principal "
                        + INSTALLMENT_BASE + "AND e.expense_date <= ? ORDER BY d.id",
                (rs, n) -> new InstallmentDebt(rs.getLong("id"), rs.getString("name"), rs.getBigDecimal("principal")), sql(asOf), accountId, fa, sql(asOf)).stream()
                .filter(d -> d.principal().signum() > 0).toList();
    }

    @Override
    public List<InstallmentPayment> installmentPayments(long accountId, long fa, LocalDate from, LocalDate to) {
        return jdbc.query("SELECT p.id, p.debt_id, p.payment_date, p.amount FROM debt_payments p WHERE p.account_id = ? AND p.status = 'ACTIVE' AND p.payment_date >= ? AND p.payment_date <= ? AND p.debt_id IN (SELECT d.id "
                        + INSTALLMENT_BASE + ") ORDER BY p.payment_date, p.id",
                (rs, n) -> new InstallmentPayment(rs.getLong("id"), rs.getLong("debt_id"), local(rs, "payment_date"), rs.getBigDecimal("amount")), accountId, sql(from), sql(to), accountId, fa);
    }

    // ------------------------------------------------------------------------------------------------ statements
    private static final String STATEMENT_COLUMNS = "id, financial_account_id, period_start, cut_date, due_date, previous_balance, purchases, installments, interest, fees, other_charges, credits, payments, statement_total, "
            + "payment_total, minimum_payment, declared_credit_limit, declared_used, declared_available, source_ref, status, replaces_statement_id, cancel_reason, created_at, request_hash";
    private static final RowMapper<StatementRow> STATEMENT = (rs, n) -> new StatementRow(rs.getLong("id"), rs.getLong("financial_account_id"), local(rs, "period_start"), local(rs, "cut_date"), local(rs, "due_date"),
            rs.getBigDecimal("previous_balance"), rs.getBigDecimal("purchases"), rs.getBigDecimal("installments"), rs.getBigDecimal("interest"), rs.getBigDecimal("fees"), rs.getBigDecimal("other_charges"),
            rs.getBigDecimal("credits"), rs.getBigDecimal("payments"), rs.getBigDecimal("statement_total"), rs.getBigDecimal("payment_total"), rs.getBigDecimal("minimum_payment"),
            rs.getBigDecimal("declared_credit_limit"), rs.getBigDecimal("declared_used"), rs.getBigDecimal("declared_available"), rs.getString("source_ref"), rs.getString("status"),
            nullableLong(rs, "replaces_statement_id"), rs.getString("cancel_reason"), rs.getTimestamp("created_at").toInstant(), rs.getString("request_hash"));

    @Override
    public StatementRow insertStatement(long accountId, long fa, NewStatement s, Long replacesId, String key, String requestHash, Long by) {
        return jdbc.queryForObject("INSERT INTO card_statements (account_id, financial_account_id, period_start, cut_date, due_date, previous_balance, purchases, installments, interest, fees, other_charges, credits, payments, "
                + "statement_total, payment_total, minimum_payment, declared_credit_limit, declared_used, declared_available, source_ref, replaces_statement_id, idempotency_key, request_hash, created_by) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING " + STATEMENT_COLUMNS, STATEMENT, accountId, fa, sql(s.periodStart()), sql(s.cutDate()), sql(s.dueDate()), s.previousBalance(),
                s.purchases(), s.installments(), s.interest(), s.fees(), s.otherCharges(), s.credits(), s.payments(), s.statementTotal(), s.paymentTotal(), s.minimumPayment(), s.declaredCreditLimit(),
                s.declaredUsed(), s.declaredAvailable(), s.sourceRef(), replacesId, key, requestHash, by);
    }

    @Override
    public Optional<StatementRow> findStatement(long accountId, long fa, long id) {
        return jdbc.query("SELECT " + STATEMENT_COLUMNS + " FROM card_statements WHERE account_id = ? AND financial_account_id = ? AND id = ?", STATEMENT, accountId, fa, id).stream().findFirst();
    }

    @Override
    public Optional<StatementRow> statementByKey(long accountId, String key) {
        return jdbc.query("SELECT " + STATEMENT_COLUMNS + " FROM card_statements WHERE account_id = ? AND idempotency_key = ?", STATEMENT, accountId, key).stream().findFirst();
    }

    @Override
    public List<StatementRow> listStatements(long accountId, long fa, String status) {
        return jdbc.query("SELECT " + STATEMENT_COLUMNS + " FROM card_statements WHERE account_id = ? AND financial_account_id = ? AND (CAST(? AS varchar) IS NULL OR status = CAST(? AS varchar)) ORDER BY cut_date, id", STATEMENT, accountId, fa,
                status, status);
    }

    @Override
    public void cancelStatement(long accountId, long id, String reason, Long by) {
        jdbc.update("UPDATE card_statements SET status = 'CANCELLED', cancel_reason = ?, cancelled_at = NOW(), cancelled_by = ? WHERE account_id = ? AND id = ?", reason, by, accountId, id);
    }

    @Override
    public boolean statementOverlaps(long accountId, long fa, LocalDate start, LocalDate cut, Long excludeId) {
        return jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM card_statements WHERE account_id = ? AND financial_account_id = ? AND status = 'ACTIVE' AND (CAST(? AS bigint) IS NULL OR id <> CAST(? AS bigint)) AND period_start <= ? AND cut_date >= ?)",
                Boolean.class, accountId, fa, excludeId, excludeId, sql(cut), sql(start));
    }

    // ------------------------------------------------------------------------------------------------ movements
    private static final String MOVEMENT_COLUMNS = "id, financial_account_id, kind, direction, recording_mode, amount, movement_date, expense_id, reversed_kind, statement_id, description, status, cancel_reason, created_at, request_hash";
    private static final RowMapper<MovementRow> MOVEMENT = (rs, n) -> new MovementRow(rs.getLong("id"), rs.getLong("financial_account_id"), rs.getString("kind"), rs.getString("direction"),
            rs.getString("recording_mode"), rs.getBigDecimal("amount"), local(rs, "movement_date"), nullableLong(rs, "expense_id"), rs.getString("reversed_kind"), nullableLong(rs, "statement_id"),
            rs.getString("description"), rs.getString("status"), rs.getString("cancel_reason"), rs.getTimestamp("created_at").toInstant(), rs.getString("request_hash"));

    @Override
    public MovementRow insertMovement(long accountId, long fa, NewMovement m, String key, String requestHash, Long by) {
        return jdbc.queryForObject("INSERT INTO card_movements (account_id, financial_account_id, kind, direction, recording_mode, amount, movement_date, expense_id, reversed_kind, statement_id, description, idempotency_key, "
                + "request_hash, created_by) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING " + MOVEMENT_COLUMNS, MOVEMENT, accountId, fa, m.kind(), m.direction(), m.recordingMode(), m.amount(), sql(m.date()),
                m.expenseId(), m.reversedKind(), m.statementId(), m.description(), key, requestHash, by);
    }

    @Override
    public Optional<MovementRow> findMovement(long accountId, long fa, long id) {
        return jdbc.query("SELECT " + MOVEMENT_COLUMNS + " FROM card_movements WHERE account_id = ? AND financial_account_id = ? AND id = ?", MOVEMENT, accountId, fa, id).stream().findFirst();
    }

    @Override
    public Optional<MovementRow> movementByKey(long accountId, String key) {
        return jdbc.query("SELECT " + MOVEMENT_COLUMNS + " FROM card_movements WHERE account_id = ? AND idempotency_key = ?", MOVEMENT, accountId, key).stream().findFirst();
    }

    private static final String MOVEMENT_FILTER = " WHERE account_id = ? AND financial_account_id = ? AND (CAST(? AS date) IS NULL OR movement_date >= CAST(? AS date)) AND (CAST(? AS date) IS NULL OR movement_date <= CAST(? AS date)) "
            + "AND (CAST(? AS varchar) IS NULL OR kind = CAST(? AS varchar)) AND (CAST(? AS varchar) IS NULL OR status = CAST(? AS varchar))";

    private static Object[] filterArgs(long accountId, long fa, LocalDate from, LocalDate to, String kind, String status) {
        return new Object[]{accountId, fa, sql(from), sql(from), sql(to), sql(to), kind, kind, status, status};
    }

    @Override
    public List<MovementRow> listMovements(long accountId, long fa, LocalDate from, LocalDate to, String kind, String status, int page, int size) {
        List<Object> args = new ArrayList<>(java.util.Arrays.asList(filterArgs(accountId, fa, from, to, kind, status)));
        args.add(size);
        args.add((long) page * size);
        return jdbc.query("SELECT " + MOVEMENT_COLUMNS + " FROM card_movements" + MOVEMENT_FILTER + " ORDER BY movement_date DESC, id DESC LIMIT ? OFFSET ?", MOVEMENT, args.toArray());
    }

    @Override
    public long countMovements(long accountId, long fa, LocalDate from, LocalDate to, String kind, String status) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM card_movements" + MOVEMENT_FILTER, Long.class, filterArgs(accountId, fa, from, to, kind, status));
    }

    @Override
    public void cancelMovement(long accountId, long id, String reason, Long by) {
        jdbc.update("UPDATE card_movements SET status = 'CANCELLED', cancel_reason = ?, cancelled_at = NOW(), cancelled_by = ? WHERE account_id = ? AND id = ?", reason, by, accountId, id);
    }

    @Override
    public List<MovementRow> activeMovements(long accountId, long fa, LocalDate from, LocalDate to) {
        return jdbc.query("SELECT " + MOVEMENT_COLUMNS + " FROM card_movements WHERE account_id = ? AND financial_account_id = ? AND status = 'ACTIVE' AND movement_date >= ? AND movement_date <= ? ORDER BY movement_date, id",
                MOVEMENT, accountId, fa, sql(from), sql(to));
    }

    @Override
    public BigDecimal classifiedFor(long accountId, long expenseId, Long excludeId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM card_movements WHERE account_id = ? AND expense_id = ? AND recording_mode = 'CLASSIFY_EXISTING_EXPENSE' AND status = 'ACTIVE' AND (CAST(? AS bigint) IS NULL OR id <> CAST(? AS bigint))",
                BigDecimal.class, accountId, expenseId, excludeId, excludeId);
    }

    @Override
    public BigDecimal refundedFor(long accountId, long expenseId, Long excludeId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM card_movements WHERE account_id = ? AND expense_id = ? AND kind = 'REFUND' AND status = 'ACTIVE' AND (CAST(? AS bigint) IS NULL OR id <> CAST(? AS bigint))",
                BigDecimal.class, accountId, expenseId, excludeId, excludeId);
    }

    // ------------------------------------------------------------------------------------------------ expense
    @Override
    public Optional<CardExpense> cardExpense(long accountId, long expenseId, boolean forUpdate) {
        if (forUpdate) {
            jdbc.query("SELECT id FROM expenses WHERE account_id = ? AND id = ? FOR UPDATE", rs -> {
            }, accountId, expenseId);
        }
        return jdbc.query("SELECT expense_id, event_date, amount, financial_account_id, paid FROM v_card_expense_charges_v2 WHERE account_id = ? AND expense_id = ?",
                (rs, n) -> new CardExpense(rs.getLong("expense_id"), local(rs, "event_date"), rs.getBigDecimal("amount"), nullableLong(rs, "financial_account_id"), rs.getBoolean("paid")), accountId, expenseId).stream().findFirst();
    }

    @Override
    public boolean expenseReferencedAsLent(long accountId, long expenseId) {
        return jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM v_fe_expense_refs WHERE account_id = ? AND expense_id = ? AND lent > 0)", Boolean.class, accountId, expenseId);
    }

    // ------------------------------------------------------------------------------------------------ reconciliations
    private static final String REC_COLUMNS = "id, financial_account_id, statement_id, comparison_json::text AS comparison, causes_json::text AS causes, total_difference, explained_amount, unexplained, movements_hash, "
            + "completeness, limitations_json::text AS limitations, status, note, created_at, request_hash";
    private static final RowMapper<ReconciliationRow> REC = (rs, n) -> new ReconciliationRow(rs.getLong("id"), rs.getLong("financial_account_id"), rs.getLong("statement_id"), rs.getString("comparison"),
            rs.getString("causes"), rs.getBigDecimal("total_difference"), rs.getBigDecimal("explained_amount"), rs.getBigDecimal("unexplained"), rs.getString("movements_hash"), rs.getString("completeness"),
            rs.getString("limitations"), rs.getString("status"), rs.getString("note"), rs.getTimestamp("created_at").toInstant(), rs.getString("request_hash"));

    @Override
    public ReconciliationRow insertReconciliation(long accountId, long fa, long statementId, String comparisonJson, String causesJson, BigDecimal totalDifference, BigDecimal explained, BigDecimal unexplained,
                                                  String movementsHash, String completeness, String limitationsJson, String status, String note, String key, String requestHash, Long by) {
        return jdbc.queryForObject("INSERT INTO card_statement_reconciliations (account_id, financial_account_id, statement_id, comparison_json, causes_json, total_difference, explained_amount, unexplained, movements_hash, "
                + "completeness, limitations_json, status, note, idempotency_key, request_hash, created_by) VALUES (?,?,?,?::jsonb,?::jsonb,?,?,?,?,?,?::jsonb,?,?,?,?,?) RETURNING " + REC_COLUMNS, REC, accountId, fa, statementId,
                comparisonJson, causesJson, totalDifference, explained, unexplained, movementsHash, completeness, limitationsJson, status, note, key, requestHash, by);
    }

    @Override
    public Optional<ReconciliationRow> reconciliationByKey(long accountId, String key) {
        return jdbc.query("SELECT " + REC_COLUMNS + " FROM card_statement_reconciliations WHERE account_id = ? AND idempotency_key = ?", REC, accountId, key).stream().findFirst();
    }

    @Override
    public List<ReconciliationRow> listReconciliations(long accountId, long fa, long statementId) {
        return jdbc.query("SELECT " + REC_COLUMNS + " FROM card_statement_reconciliations WHERE account_id = ? AND financial_account_id = ? AND statement_id = ? ORDER BY id DESC", REC, accountId, fa, statementId);
    }
}
