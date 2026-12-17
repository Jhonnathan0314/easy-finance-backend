package com.easyfinance.liquidity.infrastructure.persistence;

import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.domain.FinancialAccountKind;
import com.easyfinance.liquidity.domain.ReconciliationRules.MovementKey;
import com.easyfinance.shared.domain.ConflictException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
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
import java.util.TreeSet;

/** Plain JDBC: the module reads the EF-08 views and writes only its own tables. View names are constants, never user input. */
@Repository
public class JdbcLiquidityRepository implements LiquidityRepositoryPort {

    private static final String LIQUIDITY_VIEW = "v_liquidity_movements_v2";
    private static final String CARD_VIEW = com.easyfinance.liquidity.domain.BalanceMath.CARD_LIABILITY_VIEW;

    private final JdbcTemplate jdbc;

    public JdbcLiquidityRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static String view(String domain) {
        return "CARD".equals(domain) ? CARD_VIEW : LIQUIDITY_VIEW;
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

    // ------------------------------------------------------------------------------------------------ locks

    @Override
    public void lockIdempotencyKey(long accountId, String scope, String key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('liquidity_idem:' || ?::text || ':' || ? || ':' || ?, 0))", rs -> {
        }, accountId, scope, key);
    }

    @Override
    public void lockFinancialAccounts(long accountId, Collection<Long> ids) {
        if (ids.isEmpty()) {
            return;
        }
        jdbc.query("SELECT id FROM financial_accounts WHERE account_id = ? AND id = ANY (?) ORDER BY id FOR UPDATE", rs -> {
        }, accountId, ids.stream().distinct().sorted().toArray(Long[]::new));
    }

    @Override
    public void lockFinancialAccountShared(long accountId, long id) {
        jdbc.query("SELECT id FROM financial_accounts WHERE account_id = ? AND id = ? FOR SHARE", rs -> {
        }, accountId, id);
    }

    @Override
    public void lockPaymentMethod(long accountId, long paymentMethodId) {
        jdbc.query("SELECT id FROM payment_methods WHERE account_id = ? AND id = ? FOR NO KEY UPDATE", rs -> {
        }, accountId, paymentMethodId);
    }

    // ------------------------------------------------------------------------------------------------ financial accounts

    private static final String FA_COLUMNS = "id, account_id, name, kind, owner_participant_id, status, created_at, updated_at";
    private static final RowMapper<FaRow> FA = (rs, n) -> new FaRow(rs.getLong("id"), rs.getLong("account_id"), rs.getString("name"), FinancialAccountKind.valueOf(rs.getString("kind")),
            nullableLong(rs, "owner_participant_id"), rs.getString("status"), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());

    @Override
    public FaRow insertFinancialAccount(long accountId, String name, String normalizedName, FinancialAccountKind kind, Long ownerParticipantId, Long by) {
        try {
            return jdbc.queryForObject("INSERT INTO financial_accounts (account_id, name, normalized_name, kind, owner_participant_id, created_by, updated_by) VALUES (?,?,?,?,?,?,?) RETURNING " + FA_COLUMNS,
                    FA, accountId, name, normalizedName, kind.name(), ownerParticipantId, by, by);
        } catch (DuplicateKeyException ex) {
            throw nameDuplicated();
        }
    }

    @Override
    public Optional<FaRow> findFinancialAccount(long accountId, long id) {
        return jdbc.query("SELECT " + FA_COLUMNS + " FROM financial_accounts WHERE account_id = ? AND id = ?", FA, accountId, id).stream().findFirst();
    }

    @Override
    public List<FaRow> listFinancialAccounts(long accountId, String status, FinancialAccountKind kind) {
        return jdbc.query("SELECT " + FA_COLUMNS + " FROM financial_accounts WHERE account_id = ? AND (?::text IS NULL OR status = ?) AND (?::text IS NULL OR kind = ?) ORDER BY id",
                FA, accountId, status, status, kind == null ? null : kind.name(), kind == null ? null : kind.name());
    }

    @Override
    public FaRow updateFinancialAccount(long accountId, long id, String name, String normalizedName, Long ownerParticipantId, String status, Long by) {
        try {
            return jdbc.queryForObject("UPDATE financial_accounts SET name = ?, normalized_name = ?, owner_participant_id = ?, status = ?, updated_at = NOW(), updated_by = ? "
                    + "WHERE account_id = ? AND id = ? RETURNING " + FA_COLUMNS, FA, name, normalizedName, ownerParticipantId, status, by, accountId, id);
        } catch (DuplicateKeyException ex) {
            throw nameDuplicated();
        }
    }

    private static ConflictException nameDuplicated() {
        return new ConflictException("FINANCIAL_ACCOUNT_NAME_DUPLICATED", "An active financial account with that name already exists.");
    }

    @Override
    public boolean isActiveMember(long accountId, long participantId) {
        return jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM account_participants WHERE account_id = ? AND participant_id = ? AND status = 'ACTIVE')", Boolean.class, accountId, participantId);
    }

    @Override
    public boolean activeNameExists(long accountId, String normalizedName, Long exceptId) {
        return jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM financial_accounts WHERE account_id = ? AND normalized_name = ? AND status = 'ACTIVE' AND (?::bigint IS NULL OR id <> ?))",
                Boolean.class, accountId, normalizedName, exceptId, exceptId);
    }

    @Override
    public int countOpenLinks(long accountId, long financialAccountId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM payment_method_account_links l JOIN payment_methods pm ON pm.account_id = l.account_id AND pm.id = l.payment_method_id "
                + "WHERE l.account_id = ? AND l.financial_account_id = ? AND l.status = 'ACTIVE' AND l.effective_to IS NULL AND pm.status = 'ACTIVE'", Integer.class, accountId, financialAccountId);
    }

    @Override
    public int countOpenReconciliations(long accountId, long financialAccountId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM balance_reconciliations WHERE account_id = ? AND financial_account_id = ? AND status = 'DIFFERENCE_OPEN'", Integer.class, accountId, financialAccountId);
    }

    // ------------------------------------------------------------------------------------------------ opening balances

    private static final String OPENING_COLUMNS = "id, financial_account_id, balance_date, amount, note, status, created_at, request_hash";
    private static final RowMapper<OpeningRow> OPENING = (rs, n) -> new OpeningRow(rs.getLong("id"), rs.getLong("financial_account_id"), local(rs, "balance_date"), rs.getBigDecimal("amount"),
            rs.getString("note"), rs.getString("status"), rs.getTimestamp("created_at").toInstant(), rs.getString("request_hash"));

    @Override
    public Optional<OpeningRow> activeOpening(long accountId, long financialAccountId) {
        return jdbc.query("SELECT " + OPENING_COLUMNS + " FROM financial_account_opening_balances WHERE account_id = ? AND financial_account_id = ? AND status = 'ACTIVE'", OPENING, accountId, financialAccountId)
                .stream().findFirst();
    }

    @Override
    public Map<Long, OpeningRow> activeOpenings(long accountId) {
        Map<Long, OpeningRow> out = new LinkedHashMap<>();
        jdbc.query("SELECT " + OPENING_COLUMNS + " FROM financial_account_opening_balances WHERE account_id = ? AND status = 'ACTIVE' ORDER BY financial_account_id", OPENING, accountId)
                .forEach(o -> out.put(o.financialAccountId(), o));
        return out;
    }

    @Override
    public Optional<OpeningRow> openingByKey(long accountId, String key) {
        return jdbc.query("SELECT " + OPENING_COLUMNS + " FROM financial_account_opening_balances WHERE account_id = ? AND idempotency_key = ?", OPENING, accountId, key).stream().findFirst();
    }

    @Override
    public OpeningRow insertOpening(long accountId, long financialAccountId, LocalDate balanceDate, BigDecimal amount, String note, String key, String requestHash, Long by) {
        return jdbc.queryForObject("INSERT INTO financial_account_opening_balances (account_id, financial_account_id, balance_date, amount, note, idempotency_key, request_hash, created_by) "
                + "VALUES (?,?,?,?,?,?,?,?) RETURNING " + OPENING_COLUMNS, OPENING, accountId, financialAccountId, sql(balanceDate), amount, note, key, requestHash, by);
    }

    @Override
    public void cancelOpening(long accountId, long openingId, Long by) {
        jdbc.update("UPDATE financial_account_opening_balances SET status = 'CANCELLED', cancelled_at = NOW(), cancelled_by = ? WHERE account_id = ? AND id = ?", by, accountId, openingId);
    }

    @Override
    public int countActiveTransfersBetween(long accountId, long financialAccountId, LocalDate afterExclusive, LocalDate toInclusive) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM account_transfers WHERE account_id = ? AND status = 'ACTIVE' AND (from_financial_account_id = ? OR to_financial_account_id = ?) "
                + "AND transfer_date > ? AND transfer_date <= ?", Integer.class, accountId, financialAccountId, financialAccountId, sql(afterExclusive), sql(toInclusive));
    }

    // ------------------------------------------------------------------------------------------------ links

    private static final String LINK_COLUMNS = "id, payment_method_id, financial_account_id, effective_from, effective_to, status, backdated, created_at";
    private static final RowMapper<LinkRow> LINK = (rs, n) -> new LinkRow(rs.getLong("id"), rs.getLong("payment_method_id"), rs.getLong("financial_account_id"), local(rs, "effective_from"),
            local(rs, "effective_to"), rs.getString("status"), rs.getBoolean("backdated"), rs.getTimestamp("created_at").toInstant());

    @Override
    public Optional<PmRow> findPaymentMethod(long accountId, long paymentMethodId) {
        return jdbc.query("SELECT id, name, type, status FROM payment_methods WHERE account_id = ? AND id = ?",
                (rs, n) -> new PmRow(rs.getLong("id"), rs.getString("name"), rs.getString("type"), rs.getString("status")), accountId, paymentMethodId).stream().findFirst();
    }

    @Override
    public Optional<LinkRow> openLink(long accountId, long paymentMethodId) {
        return jdbc.query("SELECT " + LINK_COLUMNS + " FROM payment_method_account_links WHERE account_id = ? AND payment_method_id = ? AND status = 'ACTIVE' AND effective_to IS NULL",
                LINK, accountId, paymentMethodId).stream().findFirst();
    }

    @Override
    public List<LinkRow> linkHistory(long accountId, long paymentMethodId) {
        return jdbc.query("SELECT " + LINK_COLUMNS + " FROM payment_method_account_links WHERE account_id = ? AND payment_method_id = ? ORDER BY effective_from, id", LINK, accountId, paymentMethodId);
    }

    @Override
    public LinkRow insertLink(long accountId, long paymentMethodId, long financialAccountId, LocalDate effectiveFrom, boolean backdated, Long by) {
        try {
            return jdbc.queryForObject("INSERT INTO payment_method_account_links (account_id, payment_method_id, financial_account_id, effective_from, backdated, created_by) VALUES (?,?,?,?,?,?) RETURNING " + LINK_COLUMNS,
                    LINK, accountId, paymentMethodId, financialAccountId, sql(effectiveFrom), backdated, by);
        } catch (DataAccessException ex) {
            if (String.valueOf(ex.getMostSpecificCause().getMessage()).contains("ex_pm_links_no_overlap") || ex instanceof DuplicateKeyException) {
                throw new ConflictException("PAYMENT_METHOD_LINK_OVERLAP", "The link range overlaps another link of the payment method.");
            }
            throw ex;
        }
    }

    @Override
    public void closeLink(long accountId, long linkId, LocalDate effectiveTo, Long by) {
        jdbc.update("UPDATE payment_method_account_links SET effective_to = ?, closed_at = NOW(), closed_by = ? WHERE account_id = ? AND id = ?", sql(effectiveTo), by, accountId, linkId);
    }

    // ------------------------------------------------------------------------------------------------ movements

    @Override
    public Map<String, BigDecimal> totals(long accountId, long financialAccountId, String domain, LocalDate afterExclusive, LocalDate toInclusive) {
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        jdbc.query("SELECT source_type, SUM(signed_amount) AS total FROM " + view(domain) + " WHERE account_id = ? AND financial_account_id = ? AND movement_date > ? AND movement_date <= ? GROUP BY source_type",
                rs -> {
                    out.put(rs.getString("source_type"), rs.getBigDecimal("total"));
                }, accountId, financialAccountId, sql(afterExclusive), sql(toInclusive));
        return out;
    }

    @Override
    public Map<Long, Map<String, BigDecimal>> totalsPerAccount(long accountId, String domain, LocalDate toInclusive) {
        Map<Long, Map<String, BigDecimal>> out = new LinkedHashMap<>();
        jdbc.query("SELECT m.financial_account_id AS fa, m.source_type AS source_type, SUM(m.signed_amount) AS total FROM " + view(domain) + " m "
                        + "JOIN financial_account_opening_balances o ON o.account_id = m.account_id AND o.financial_account_id = m.financial_account_id AND o.status = 'ACTIVE' "
                        + "WHERE m.account_id = ? AND m.movement_date > o.balance_date AND m.movement_date <= ? GROUP BY m.financial_account_id, m.source_type",
                rs -> {
                    out.computeIfAbsent(rs.getLong("fa"), k -> new LinkedHashMap<>()).put(rs.getString("source_type"), rs.getBigDecimal("total"));
                }, accountId, sql(toInclusive));
        return out;
    }

    @Override
    public List<MovementKey> movementKeys(long accountId, long financialAccountId, String domain, LocalDate afterExclusive, LocalDate toInclusive) {
        return jdbc.query("SELECT movement_date, source_type, source_id, signed_amount FROM " + view(domain) + " WHERE account_id = ? AND financial_account_id = ? AND movement_date > ? AND movement_date <= ? "
                        + "ORDER BY movement_date, source_type, source_id",
                (rs, n) -> new MovementKey(local(rs, "movement_date"), rs.getString("source_type"), rs.getLong("source_id"), rs.getBigDecimal("signed_amount")),
                accountId, financialAccountId, sql(afterExclusive), sql(toInclusive));
    }

    @Override
    public UnassignedAgg unassigned(long accountId, String domain, LocalDate afterExclusive, LocalDate toInclusive) {
        return jdbc.queryForObject("SELECT COUNT(*) AS n, COALESCE(SUM(signed_amount), 0) AS net, COALESCE(SUM(CASE WHEN signed_amount > 0 THEN signed_amount ELSE 0 END), 0) AS inflows, "
                        + "COALESCE(SUM(CASE WHEN signed_amount < 0 THEN -signed_amount ELSE 0 END), 0) AS outflows FROM " + view(domain)
                        + " WHERE account_id = ? AND financial_account_id IS NULL AND movement_date > ? AND movement_date <= ?",
                (rs, n) -> new UnassignedAgg(rs.getLong("n"), rs.getBigDecimal("net"), rs.getBigDecimal("inflows"), rs.getBigDecimal("outflows")), accountId, sql(afterExclusive), sql(toInclusive));
    }

    private static final String DESCRIPTION_JOINS = " LEFT JOIN incomes di ON f.source_type = 'INCOME' AND di.account_id = f.account_id AND di.id = f.source_id "
            + "LEFT JOIN expenses de ON f.source_type IN ('EXPENSE', 'EXPENSE_CHARGE') AND de.account_id = f.account_id AND de.id = f.source_id "
            + "LEFT JOIN debt_payments dd ON f.source_type IN ('DEBT_PAYMENT', 'DEBT_PAYMENT_CHARGE') AND dd.account_id = f.account_id AND dd.id = f.source_id "
            + "LEFT JOIN debts ddebt ON ddebt.account_id = dd.account_id AND ddebt.id = dd.debt_id "
            + "LEFT JOIN account_transfers dt ON f.source_type IN ('TRANSFER_OUT', 'TRANSFER_IN', 'CARD_PAYMENT') AND dt.account_id = f.account_id AND dt.id = f.source_id "
            + "LEFT JOIN debt_capital_movements dm ON f.source_type IN ('LOAN_DISBURSEMENT', 'LOAN_DISBURSEMENT_PAYMENT') AND dm.account_id = f.account_id AND dm.id = f.source_id "
            + "LEFT JOIN debts dmdebt ON dmdebt.account_id = dm.account_id AND dmdebt.id = dm.debt_id "
            + "LEFT JOIN receivable_movements rm ON f.source_type IN ('RECEIVABLE_DISBURSEMENT', 'RECEIVABLE_COLLECTION', 'RECEIVABLE_DISBURSEMENT_CHARGE', 'RECEIVABLE_COLLECTION_PAYMENT') AND rm.account_id = f.account_id AND rm.id = f.source_id "
            + "LEFT JOIN receivables rmr ON rmr.account_id = rm.account_id AND rmr.id = rm.receivable_id "
            + "LEFT JOIN card_movements dcm ON f.source_type IN ('CARD_MOVEMENT_CHARGE', 'CARD_MOVEMENT_CREDIT') AND dcm.account_id = f.account_id AND dcm.id = f.source_id "
            + "LEFT JOIN card_settlements dcs ON f.source_type = 'CARD_SETTLEMENT' AND dcs.account_id = f.account_id AND dcs.id = f.source_id ";
    private static final String DESCRIPTION = "COALESCE(di.description, de.description, CASE WHEN dd.id IS NOT NULL THEN 'Debt payment: ' || ddebt.name END, dt.description, CASE WHEN dcs.id IS NOT NULL THEN 'Card closing: ' || dcs.amount END, "
            + "CASE WHEN dm.id IS NOT NULL THEN 'Loan received: ' || dmdebt.name END, "
            + "CASE WHEN rm.id IS NOT NULL THEN (CASE rm.movement_type WHEN 'DISBURSEMENT' THEN 'Money lent: ' ELSE 'Collection: ' END) || rmr.name END, "
            + "CASE WHEN dcm.id IS NOT NULL THEN 'Card ' || lower(dcm.kind) || COALESCE(': ' || dcm.description, '') END) AS description";

    @Override
    public List<UnassignedRow> unassignedRows(long accountId, LocalDate afterExclusive, LocalDate toInclusive, int limit) {
        String sql = "SELECT f.movement_date, f.domain, f.source_type, f.source_id, f.signed_amount, f.payment_method_id, " + DESCRIPTION + " FROM ("
                + "SELECT account_id, movement_date, 'LIQUIDITY' AS domain, source_type, source_id, signed_amount, payment_method_id FROM " + LIQUIDITY_VIEW + " WHERE financial_account_id IS NULL "
                + "UNION ALL SELECT account_id, movement_date, 'CARD', source_type, source_id, signed_amount, payment_method_id FROM " + CARD_VIEW + " WHERE financial_account_id IS NULL) f"
                + DESCRIPTION_JOINS + " WHERE f.account_id = ? AND f.movement_date > ? AND f.movement_date <= ? ORDER BY f.movement_date, f.source_type, f.source_id LIMIT ?";
        return jdbc.query(sql, (rs, n) -> new UnassignedRow(local(rs, "movement_date"), rs.getString("domain"), rs.getString("source_type"), rs.getLong("source_id"), rs.getString("description"),
                rs.getBigDecimal("signed_amount"), nullableLong(rs, "payment_method_id")), accountId, sql(afterExclusive), sql(toInclusive), limit);
    }

    @Override
    public LedgerSlice ledger(long accountId, long financialAccountId, String domain, BigDecimal openingAmount, LocalDate afterExclusive, LocalDate from, LocalDate to, int page, int size) {
        String cte = "WITH m AS (SELECT v.account_id, v.movement_date, v.source_type, v.source_id, v.signed_amount, v.payment_method_id, "
                + "? + SUM(v.signed_amount) OVER (ORDER BY v.movement_date, v.source_type, v.source_id) AS running FROM " + view(domain)
                + " v WHERE v.account_id = ? AND v.financial_account_id = ? AND v.movement_date > ? AND v.movement_date <= ?), "
                + "f AS (SELECT * FROM m WHERE movement_date >= ?) ";
        long total = jdbc.queryForObject(cte + "SELECT COUNT(*) FROM f", Long.class, openingAmount, accountId, financialAccountId, sql(afterExclusive), sql(to), sql(from));
        List<LedgerRow> rows = jdbc.query(cte + "SELECT f.movement_date, f.source_type, f.source_id, f.signed_amount, f.running, f.payment_method_id, " + DESCRIPTION + " FROM f" + DESCRIPTION_JOINS
                        + "ORDER BY f.movement_date, f.source_type, f.source_id LIMIT ? OFFSET ?",
                (rs, n) -> new LedgerRow(local(rs, "movement_date"), rs.getString("source_type"), rs.getLong("source_id"), rs.getString("description"), rs.getBigDecimal("signed_amount"),
                        rs.getBigDecimal("running"), nullableLong(rs, "payment_method_id")),
                openingAmount, accountId, financialAccountId, sql(afterExclusive), sql(to), sql(from), size, (long) page * size);
        return new LedgerSlice(rows, total);
    }

    @Override
    public List<UnassignedGroup> unassignedBySource(long accountId, String domain, LocalDate afterExclusive, LocalDate toInclusive) {
        return jdbc.query("SELECT source_type, COUNT(*) AS n, COALESCE(SUM(signed_amount), 0) AS net FROM " + view(domain)
                        + " WHERE account_id = ? AND financial_account_id IS NULL AND movement_date > ? AND movement_date <= ? GROUP BY source_type ORDER BY source_type",
                (rs, n) -> new UnassignedGroup(rs.getString("source_type"), rs.getLong("n"), rs.getBigDecimal("net")), accountId, sql(afterExclusive), sql(toInclusive));
    }

    @Override
    public FinancingGaps financingGaps(long accountId, LocalDate afterExclusive, LocalDate toInclusive) {
        // debts: a capital movement WITHOUT cash effect and WITHOUT a declared reason (NON_CASH / HISTORICAL_PRE_REGISTRATION / ALREADY_RECORDED_ELSEWHERE) that may be a loan received
        // after the cutoff: dated after it (up to asOf), or an additional disbursement with no date at all. Initial principals without a date (and anything dated up to the cutoff) are history.
        String undated = "SELECT COUNT(*) AS n, COALESCE(SUM(m.amount), 0) AS total FROM debt_capital_movements m JOIN debts d ON d.account_id = m.account_id AND d.id = m.debt_id "
                + "WHERE m.account_id = ? AND m.status = 'ACTIVE' AND d.state <> 'CANCELLED' AND m.cash_effect = 'NONE' AND m.cash_none_reason IS NULL "
                + "AND ((m.movement_date > ? AND m.movement_date <= ?) OR (m.movement_date IS NULL AND m.movement_type = 'ADDITIONAL_DISBURSEMENT'))";
        long[] count = new long[2];
        BigDecimal[] amount = {BigDecimal.ZERO, BigDecimal.ZERO};
        jdbc.query(undated, rs -> {
            count[0] = rs.getLong("n");
            amount[0] = rs.getBigDecimal("total");
        }, accountId, sql(afterExclusive), sql(toInclusive));
        String unresolved = "SELECT COUNT(*) AS n, COALESCE(SUM(x.amount), 0) AS total FROM ("
                + "SELECT m.amount AS amount FROM debt_capital_movements m WHERE m.account_id = ? AND m.status = 'ACTIVE' AND m.cash_effect = 'NONE' AND m.cash_none_reason = 'ALREADY_RECORDED_ELSEWHERE' "
                + "AND m.movement_date > ? AND m.movement_date <= ? AND NOT EXISTS (SELECT 1 FROM incomes i WHERE i.account_id = m.account_id AND i.id = m.cash_reference_id AND i.status = 'ACTIVE') "
                + "UNION ALL SELECT r.capital_amount + r.interest_amount FROM receivable_movements r WHERE r.account_id = ? AND r.status = 'ACTIVE' AND r.cash_effect = 'NONE' AND r.cash_none_reason = 'ALREADY_RECORDED_ELSEWHERE' "
                + "AND r.movement_date > ? AND r.movement_date <= ? AND ((r.cash_reference_kind = 'EF_EXPENSE' AND NOT EXISTS (SELECT 1 FROM expenses e WHERE e.account_id = r.account_id AND e.id = r.cash_reference_id AND e.status = 'ACTIVE')) "
                + "OR (r.cash_reference_kind = 'EF_INCOME' AND NOT EXISTS (SELECT 1 FROM incomes i WHERE i.account_id = r.account_id AND i.id = r.cash_reference_id AND i.status = 'ACTIVE')))) x";
        jdbc.query(unresolved, rs -> {
            count[1] = rs.getLong("n");
            amount[1] = rs.getBigDecimal("total");
        }, accountId, sql(afterExclusive), sql(toInclusive), accountId, sql(afterExclusive), sql(toInclusive));
        return new FinancingGaps(count[0], amount[0], count[1], amount[1]);
    }

    // ------------------------------------------------------------------------------------------------ data quality

    @Override
    public List<UnlinkedMethodRow> unlinkedPaymentMethods(long accountId) {
        return jdbc.query("SELECT pm.id, pm.name, pm.type FROM payment_methods pm WHERE pm.account_id = ? AND pm.status = 'ACTIVE' AND NOT EXISTS ("
                        + "SELECT 1 FROM payment_method_account_links l WHERE l.account_id = pm.account_id AND l.payment_method_id = pm.id AND l.status = 'ACTIVE' AND l.effective_to IS NULL) ORDER BY pm.id",
                (rs, n) -> new UnlinkedMethodRow(rs.getLong("id"), rs.getString("name"), rs.getString("type")), accountId);
    }

    @Override
    public IncomeAgg incomesWithoutDestination(long accountId, LocalDate afterExclusive, LocalDate toInclusive) {
        return jdbc.queryForObject("SELECT COUNT(*) AS n, COALESCE(SUM(amount), 0) AS total FROM incomes WHERE account_id = ? AND status = 'ACTIVE' AND financial_account_id IS NULL AND income_date > ? AND income_date <= ?",
                (rs, n) -> new IncomeAgg(rs.getLong("n"), rs.getBigDecimal("total")), accountId, sql(afterExclusive), sql(toInclusive));
    }

    @Override
    public List<WithdrawalCandidate> expenseCandidates(long accountId, LocalDate afterExclusive, LocalDate toInclusive) {
        return jdbc.query("SELECT e.id, e.expense_date, e.amount, e.description, e.payment_method_id, pm.type FROM expenses e JOIN payment_methods pm ON pm.account_id = e.account_id AND pm.id = e.payment_method_id "
                        + "WHERE e.account_id = ? AND e.status = 'ACTIVE' AND e.expense_type = 'SIMPLE' AND e.payment_state = 'PAID' AND e.source_type <> 'DEBT_PAYMENT' AND e.expense_date > ? AND e.expense_date <= ? "
                        + "AND e.description ~* '(retiro|retire|retir|cajero|atm|withdraw|avance)' ORDER BY e.expense_date, e.id",
                (rs, n) -> new WithdrawalCandidate(rs.getLong("id"), local(rs, "expense_date"), rs.getBigDecimal("amount"), rs.getString("description"), rs.getLong("payment_method_id"), rs.getString("type")),
                accountId, sql(afterExclusive), sql(toInclusive));
    }

    // ------------------------------------------------------------------------------------------------ transfers

    private static final String TRANSFER_COLUMNS = "id, from_financial_account_id, to_financial_account_id, amount, transfer_date, transfer_kind, transfer_subtype, description, status, cancel_reason, created_at, request_hash";
    private static final RowMapper<TransferRow> TRANSFER = (rs, n) -> new TransferRow(rs.getLong("id"), rs.getLong("from_financial_account_id"), rs.getLong("to_financial_account_id"),
            rs.getBigDecimal("amount"), local(rs, "transfer_date"), rs.getString("transfer_kind"), rs.getString("transfer_subtype"), rs.getString("description"), rs.getString("status"),
            rs.getString("cancel_reason"), rs.getTimestamp("created_at").toInstant(), rs.getString("request_hash"));

    @Override
    public TransferRow insertTransfer(long accountId, long fromId, long toId, BigDecimal amount, LocalDate date, String kind, String subtype, String description, String key, String requestHash, Long by) {
        return jdbc.queryForObject("INSERT INTO account_transfers (account_id, from_financial_account_id, to_financial_account_id, amount, transfer_date, transfer_kind, transfer_subtype, description, idempotency_key, request_hash, created_by) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING " + TRANSFER_COLUMNS, TRANSFER, accountId, fromId, toId, amount, sql(date), kind, subtype, description, key, requestHash, by);
    }

    @Override
    public Optional<TransferRow> findTransfer(long accountId, long id) {
        return jdbc.query("SELECT " + TRANSFER_COLUMNS + " FROM account_transfers WHERE account_id = ? AND id = ?", TRANSFER, accountId, id).stream().findFirst();
    }

    @Override
    public Optional<TransferRow> transferByKey(long accountId, String key) {
        return jdbc.query("SELECT " + TRANSFER_COLUMNS + " FROM account_transfers WHERE account_id = ? AND idempotency_key = ?", TRANSFER, accountId, key).stream().findFirst();
    }

    private static final String TRANSFER_FILTER = " WHERE account_id = ? AND (?::date IS NULL OR transfer_date >= ?) AND (?::date IS NULL OR transfer_date <= ?) "
            + "AND (?::bigint IS NULL OR from_financial_account_id = ? OR to_financial_account_id = ?) AND (?::text IS NULL OR transfer_kind = ?) AND (?::text IS NULL OR status = ?)";

    private Object[] filterArgs(long accountId, LocalDate from, LocalDate to, Long fa, String kind, String status) {
        return new Object[]{accountId, sql(from), sql(from), sql(to), sql(to), fa, fa, fa, kind, kind, status, status};
    }

    @Override
    public List<TransferRow> listTransfers(long accountId, LocalDate from, LocalDate to, Long financialAccountId, String kind, String status, int page, int size) {
        List<Object> args = new ArrayList<>(java.util.Arrays.asList(filterArgs(accountId, from, to, financialAccountId, kind, status)));
        args.add(size);
        args.add((long) page * size);
        return jdbc.query("SELECT " + TRANSFER_COLUMNS + " FROM account_transfers" + TRANSFER_FILTER + " ORDER BY transfer_date DESC, id DESC LIMIT ? OFFSET ?", TRANSFER, args.toArray());
    }

    @Override
    public long countTransfers(long accountId, LocalDate from, LocalDate to, Long financialAccountId, String kind, String status) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM account_transfers" + TRANSFER_FILTER, Long.class, filterArgs(accountId, from, to, financialAccountId, kind, status));
    }

    @Override
    public void cancelTransfer(long accountId, long id, String reason, Long by) {
        jdbc.update("UPDATE account_transfers SET status = 'CANCELLED', cancel_reason = ?, cancelled_at = NOW(), cancelled_by = ? WHERE account_id = ? AND id = ? AND status = 'ACTIVE'", reason, by, accountId, id);
    }

    // ------------------------------------------------------------------------------------------------ reconciliations

    private static final String RECON_COLUMNS = "id, financial_account_id, as_of_date, declared_balance, computed_balance, difference, unassigned_count, unassigned_amount, movements_hash, plan_hash, completeness, "
            + "structural_warnings_json::text AS structural, data_warnings_json::text AS data, limitations_json::text AS limitations, status, cause_code, note, created_at, request_hash";
    private static final RowMapper<ReconRow> RECON = (rs, n) -> new ReconRow(rs.getLong("id"), rs.getLong("financial_account_id"), local(rs, "as_of_date"), rs.getBigDecimal("declared_balance"),
            rs.getBigDecimal("computed_balance"), rs.getBigDecimal("difference"), rs.getLong("unassigned_count"), rs.getBigDecimal("unassigned_amount"), rs.getString("movements_hash"),
            rs.getString("plan_hash"), rs.getString("completeness"), rs.getString("structural"), rs.getString("data"), rs.getString("limitations"), rs.getString("status"), rs.getString("cause_code"), rs.getString("note"),
            rs.getTimestamp("created_at").toInstant(), rs.getString("request_hash"));

    @Override
    public ReconRow insertReconciliation(long accountId, long financialAccountId, LocalDate asOf, BigDecimal declared, BigDecimal computed, long unassignedCount, BigDecimal unassignedAmount,
                                         String movementsHash, String planHash, String completeness, String structuralJson, String dataJson, String limitationsJson, String status, String key, String requestHash, Long by) {
        return jdbc.queryForObject("INSERT INTO balance_reconciliations (account_id, financial_account_id, as_of_date, declared_balance, computed_balance, difference, unassigned_count, unassigned_amount, "
                + "movements_hash, plan_hash, completeness, structural_warnings_json, data_warnings_json, limitations_json, status, idempotency_key, request_hash, created_by) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,CAST(? AS jsonb),CAST(? AS jsonb),CAST(? AS jsonb),?,?,?,?) RETURNING " + RECON_COLUMNS, RECON, accountId, financialAccountId, sql(asOf), declared, computed,
                declared.subtract(computed), unassignedCount, unassignedAmount, movementsHash, planHash, completeness, structuralJson, dataJson, limitationsJson, status, key, requestHash, by);
    }

    @Override
    public Optional<ReconRow> findReconciliation(long accountId, long financialAccountId, long id) {
        return jdbc.query("SELECT " + RECON_COLUMNS + " FROM balance_reconciliations WHERE account_id = ? AND financial_account_id = ? AND id = ?", RECON, accountId, financialAccountId, id).stream().findFirst();
    }

    @Override
    public Optional<ReconRow> reconciliationByKey(long accountId, String key) {
        return jdbc.query("SELECT " + RECON_COLUMNS + " FROM balance_reconciliations WHERE account_id = ? AND idempotency_key = ?", RECON, accountId, key).stream().findFirst();
    }

    @Override
    public List<ReconRow> listReconciliations(long accountId, long financialAccountId) {
        return jdbc.query("SELECT " + RECON_COLUMNS + " FROM balance_reconciliations WHERE account_id = ? AND financial_account_id = ? ORDER BY as_of_date DESC, id DESC", RECON, accountId, financialAccountId);
    }

    @Override
    public void explainReconciliation(long accountId, long id, String cause, String note, Long by) {
        jdbc.update("UPDATE balance_reconciliations SET status = 'DIFFERENCE_EXPLAINED', cause_code = ?, note = ?, explained_at = NOW(), explained_by = ? WHERE account_id = ? AND id = ?", cause, note, by, accountId, id);
    }

    @Override
    public void cancelReconciliation(long accountId, long id, String reason, Long by) {
        jdbc.update("UPDATE balance_reconciliations SET status = 'CANCELLED', cancel_reason = ?, cancelled_at = NOW(), cancelled_by = ? WHERE account_id = ? AND id = ?", reason, by, accountId, id);
    }
}
