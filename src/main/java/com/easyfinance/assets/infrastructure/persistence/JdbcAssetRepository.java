package com.easyfinance.assets.infrastructure.persistence;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort;
import com.easyfinance.assets.domain.AssetKind;
import com.easyfinance.assets.domain.AssetScope;
import com.easyfinance.assets.domain.AssetState;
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
public class JdbcAssetRepository implements AssetRepositoryPort {

    /** EF-03 net amount of an expense (same expression as v_fe_expense_base / the cash reference guard). */
    private static final String EFFECTIVE = """
            (CASE WHEN e.reconciled_debt_payment_id IS NULL THEN e.amount
                  WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - COALESCE((SELECT p.amount FROM debt_payments p WHERE p.account_id = e.account_id AND p.id = e.reconciled_debt_payment_id), 0)
                  ELSE 0 END)""";
    /** Amount of the expense reclassified by something else than the asset capitalizations (money lent + card classifications + card refunds), parameters: account, expense. */
    private static final String OTHER_CLASSIFIED = """
            (COALESCE((SELECT SUM(r.capital_amount) FROM receivable_movements r WHERE r.account_id = e.account_id AND r.status = 'ACTIVE' AND r.movement_type = 'DISBURSEMENT' AND r.cash_effect = 'NONE'
                         AND r.cash_none_reason = 'ALREADY_RECORDED_ELSEWHERE' AND r.cash_reference_kind = 'EF_EXPENSE' AND r.cash_reference_id = e.id), 0)
             + COALESCE((SELECT SUM(m.amount) FROM card_movements m WHERE m.account_id = e.account_id AND m.expense_id = e.id AND m.status = 'ACTIVE'
                         AND (m.recording_mode = 'CLASSIFY_EXISTING_EXPENSE' OR m.kind = 'REFUND')), 0))""";
    private static final String CAPITALIZED = "COALESCE((SELECT SUM(c.amount) FROM asset_capitalizations c WHERE c.account_id = e.account_id AND c.expense_id = e.id AND c.status = 'ACTIVE' AND c.treatment IN ('ACQUISITION', 'IMPROVEMENT')), 0)";

    private static final String ASSET_COLS = "id, account_id, name, kind, scope, owner_participant_id, acquisition_date, acquisition_date_precision, declared_acquisition_cost, state, notes, version, request_hash, created_at, updated_at";
    private static final String OWNERSHIP_COLS = "id, asset_id, effective_from, percent, origin, disposal_id, reason, status, cancel_reason, replaces_version_id, request_hash, created_at, created_by";
    private static final String VALUATION_COLS = "id, asset_id, valuation_date, amount, method, source_note, status, cancel_reason, replaces_valuation_id, request_hash, created_at, created_by";
    private static final String LINK_COLS = "id, asset_id, debt_id, allocation_percent, status, cancel_reason, request_hash, created_at";
    private static final String CAP_COLS = "id, asset_id, treatment, expense_id, amount, capitalization_date, reason, status, cancel_reason, replaces_capitalization_id, request_hash, created_at, created_by";
    private static final String DISPOSAL_COLS = "id, asset_id, disposal_date, percent_before, disposed_percent, valuation_id, valuation_amount, carrying_value, proceeds_amount, recovery_of_value, gain_loss, notes, status, cancel_reason, request_hash, created_at, created_by";

    private final JdbcTemplate jdbc;

    public JdbcAssetRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Long nullableLong(ResultSet rs, String col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    private static LocalDate date(ResultSet rs, String col) throws SQLException {
        Date d = rs.getDate(col);
        return d == null ? null : d.toLocalDate();
    }

    private static Date sql(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static final RowMapper<AssetRow> ASSET = (rs, n) -> new AssetRow(rs.getLong("id"), rs.getLong("account_id"), rs.getString("name"), AssetKind.valueOf(rs.getString("kind")), AssetScope.valueOf(rs.getString("scope")),
            nullableLong(rs, "owner_participant_id"), date(rs, "acquisition_date"), rs.getString("acquisition_date_precision"), rs.getBigDecimal("declared_acquisition_cost"), AssetState.valueOf(rs.getString("state")),
            rs.getString("notes"), rs.getLong("version"), rs.getString("request_hash"), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    private static final RowMapper<OwnershipRow> OWNERSHIP = (rs, n) -> new OwnershipRow(rs.getLong("id"), rs.getLong("asset_id"), date(rs, "effective_from"), rs.getBigDecimal("percent"), rs.getString("origin"),
            nullableLong(rs, "disposal_id"), rs.getString("reason"), rs.getString("status"), rs.getString("cancel_reason"), nullableLong(rs, "replaces_version_id"), rs.getString("request_hash"),
            rs.getTimestamp("created_at").toInstant(), nullableLong(rs, "created_by"));
    private static final RowMapper<ValuationRow> VALUATION = (rs, n) -> new ValuationRow(rs.getLong("id"), rs.getLong("asset_id"), date(rs, "valuation_date"), rs.getBigDecimal("amount"), rs.getString("method"),
            rs.getString("source_note"), rs.getString("status"), rs.getString("cancel_reason"), nullableLong(rs, "replaces_valuation_id"), rs.getString("request_hash"), rs.getTimestamp("created_at").toInstant(),
            nullableLong(rs, "created_by"));
    private static final RowMapper<DebtLinkRow> LINK = (rs, n) -> new DebtLinkRow(rs.getLong("id"), rs.getLong("asset_id"), rs.getLong("debt_id"), rs.getBigDecimal("allocation_percent"), rs.getString("status"), rs.getString("cancel_reason"),
            rs.getString("request_hash"), rs.getTimestamp("created_at").toInstant());
    private static final RowMapper<CapitalizationRow> CAP = (rs, n) -> new CapitalizationRow(rs.getLong("id"), rs.getLong("asset_id"), rs.getString("treatment"), rs.getLong("expense_id"), rs.getBigDecimal("amount"),
            date(rs, "capitalization_date"), rs.getString("reason"), rs.getString("status"), rs.getString("cancel_reason"), nullableLong(rs, "replaces_capitalization_id"), rs.getString("request_hash"),
            rs.getTimestamp("created_at").toInstant(), nullableLong(rs, "created_by"));
    private static final RowMapper<DisposalRow> DISPOSAL = (rs, n) -> new DisposalRow(rs.getLong("id"), rs.getLong("asset_id"), date(rs, "disposal_date"), rs.getBigDecimal("percent_before"), rs.getBigDecimal("disposed_percent"),
            rs.getLong("valuation_id"), rs.getBigDecimal("valuation_amount"), rs.getBigDecimal("carrying_value"), rs.getBigDecimal("proceeds_amount"), rs.getBigDecimal("recovery_of_value"), rs.getBigDecimal("gain_loss"),
            rs.getString("notes"), rs.getString("status"), rs.getString("cancel_reason"), rs.getString("request_hash"), rs.getTimestamp("created_at").toInstant(), nullableLong(rs, "created_by"));

    // ------------------------------------------------------------------------------------------------ locks / lookups
    @Override
    public void lockIdempotencyKey(long accountId, String scope, String key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('assets_idem:' || ?::text || ':' || ? || ':' || ?, 0))", rs -> {
        }, accountId, scope, key);
    }

    @Override
    public boolean isActiveMember(long accountId, long participantId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM account_participants WHERE account_id = ? AND participant_id = ? AND status = 'ACTIVE')", Boolean.class, accountId, participantId));
    }

    @Override
    public Optional<ExpenseRef> findExpense(long accountId, long expenseId, boolean forUpdate) {
        return jdbc.query("SELECT e.id, e.status, e.expense_type, e.source_type, (e.reconciled_debt_payment_id IS NOT NULL) AS reconciled, e.expense_date, e.amount, " + EFFECTIVE + " AS effective, e.participant_id, e.category_id, "
                + "e.payment_method_id, e.description FROM expenses e WHERE e.account_id = ? AND e.id = ?" + (forUpdate ? " FOR UPDATE OF e" : ""),
                (rs, n) -> new ExpenseRef(rs.getLong("id"), rs.getString("status"), rs.getString("expense_type"), rs.getString("source_type"), rs.getBoolean("reconciled"), date(rs, "expense_date"), rs.getBigDecimal("amount"),
                        rs.getBigDecimal("effective"), rs.getLong("participant_id"), nullableLong(rs, "category_id"), nullableLong(rs, "payment_method_id"), rs.getString("description")), accountId, expenseId).stream().findFirst();
    }

    @Override
    public Optional<IncomeRef> findIncome(long accountId, long incomeId, boolean forUpdate) {
        return jdbc.query("SELECT id, status, amount, income_date FROM incomes WHERE account_id = ? AND id = ?" + (forUpdate ? " FOR UPDATE" : ""),
                (rs, n) -> new IncomeRef(rs.getLong("id"), rs.getString("status"), rs.getBigDecimal("amount"), date(rs, "income_date")), accountId, incomeId).stream().findFirst();
    }

    @Override
    public Optional<DebtRef> findDebt(long accountId, long debtId, boolean forShare) {
        return jdbc.query("SELECT id, name, state, remaining_amount FROM debts WHERE account_id = ? AND id = ?" + (forShare ? " FOR SHARE" : ""),
                (rs, n) -> new DebtRef(rs.getLong("id"), rs.getString("name"), rs.getString("state"), rs.getBigDecimal("remaining_amount")), accountId, debtId).stream().findFirst();
    }

    // ------------------------------------------------------------------------------------------------ assets
    @Override
    public AssetRow insertAsset(long accountId, String name, String normalizedName, AssetKind kind, AssetScope scope, Long owner, LocalDate acquisitionDate, String precision, BigDecimal declaredCost, String notes,
                                String key, String hash, Long by) {
        return jdbc.queryForObject("INSERT INTO assets (account_id, name, normalized_name, kind, scope, owner_participant_id, acquisition_date, acquisition_date_precision, declared_acquisition_cost, notes, idempotency_key, "
                + "request_hash, created_by, updated_by) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING " + ASSET_COLS, ASSET, accountId, name, normalizedName, kind.name(), scope.name(), owner, sql(acquisitionDate), precision,
                declaredCost, notes, key, hash, by, by);
    }

    @Override
    public Optional<AssetRow> findAsset(long accountId, long assetId) {
        return jdbc.query("SELECT " + ASSET_COLS + " FROM assets WHERE account_id = ? AND id = ?", ASSET, accountId, assetId).stream().findFirst();
    }

    @Override
    public Optional<AssetRow> lockAsset(long accountId, long assetId) {
        return jdbc.query("SELECT " + ASSET_COLS + " FROM assets WHERE account_id = ? AND id = ? FOR UPDATE", ASSET, accountId, assetId).stream().findFirst();
    }

    @Override
    public Optional<AssetRow> assetByKey(long accountId, String key) {
        return jdbc.query("SELECT " + ASSET_COLS + " FROM assets WHERE account_id = ? AND idempotency_key = ?", ASSET, accountId, key).stream().findFirst();
    }

    @Override
    public List<AssetRow> listAssets(long accountId, AssetKind kind, AssetState state, AssetScope scope) {
        return jdbc.query("SELECT " + ASSET_COLS + " FROM assets WHERE account_id = ? AND (CAST(? AS varchar) IS NULL OR kind = ?) AND (CAST(? AS varchar) IS NULL OR scope = ?) "
                + "AND ((CAST(? AS varchar) IS NULL AND state <> 'ARCHIVED') OR state = ?) ORDER BY name, id", ASSET, accountId, kind == null ? null : kind.name(), kind == null ? null : kind.name(),
                scope == null ? null : scope.name(), scope == null ? null : scope.name(), state == null ? null : state.name(), state == null ? null : state.name());
    }

    @Override
    public List<AssetRow> listAssetsAnyState(long accountId) {
        return jdbc.query("SELECT " + ASSET_COLS + " FROM assets WHERE account_id = ? ORDER BY id", ASSET, accountId);
    }

    @Override
    public boolean liveNameExists(long accountId, String normalizedName, Long excludeAssetId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM assets WHERE account_id = ? AND normalized_name = ? AND state <> 'ARCHIVED' AND (CAST(? AS bigint) IS NULL OR id <> CAST(? AS bigint)))",
                Boolean.class, accountId, normalizedName, excludeAssetId, excludeAssetId));
    }

    @Override
    public AssetRow saveAsset(AssetRow n, String normalizedName, Long by) {
        return jdbc.queryForObject("UPDATE assets SET name = ?, normalized_name = ?, acquisition_date = ?, acquisition_date_precision = ?, declared_acquisition_cost = ?, state = ?, notes = ?, version = version + 1, "
                + "updated_at = NOW(), updated_by = ? WHERE account_id = ? AND id = ? RETURNING " + ASSET_COLS, ASSET, n.name(), normalizedName, sql(n.acquisitionDate()), n.acquisitionPrecision(), n.declaredAcquisitionCost(),
                n.state().name(), n.notes(), by, n.accountId(), n.id());
    }

    // ------------------------------------------------------------------------------------------------ ownership
    @Override
    public OwnershipRow insertOwnership(long accountId, long assetId, LocalDate from, BigDecimal percent, String origin, Long disposalId, String reason, Long replaces, String key, String hash, Long by) {
        return jdbc.queryForObject("INSERT INTO asset_ownership_versions (account_id, asset_id, effective_from, percent, origin, disposal_id, reason, replaces_version_id, idempotency_key, request_hash, created_by) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING " + OWNERSHIP_COLS, OWNERSHIP, accountId, assetId, sql(from), percent, origin, disposalId, reason, replaces, key, hash, by);
    }

    @Override
    public List<OwnershipRow> ownership(long accountId, long assetId, String status) {
        return jdbc.query("SELECT " + OWNERSHIP_COLS + " FROM asset_ownership_versions WHERE account_id = ? AND asset_id = ? AND (CAST(? AS varchar) IS NULL OR status = ?) ORDER BY effective_from, id", OWNERSHIP,
                accountId, assetId, status, status);
    }

    @Override
    public Optional<OwnershipRow> findOwnership(long accountId, long assetId, long id) {
        return jdbc.query("SELECT " + OWNERSHIP_COLS + " FROM asset_ownership_versions WHERE account_id = ? AND asset_id = ? AND id = ?", OWNERSHIP, accountId, assetId, id).stream().findFirst();
    }

    @Override
    public Optional<OwnershipRow> ownershipByKey(long accountId, long assetId, String key) {
        return jdbc.query("SELECT " + OWNERSHIP_COLS + " FROM asset_ownership_versions WHERE account_id = ? AND asset_id = ? AND idempotency_key = ?", OWNERSHIP, accountId, assetId, key).stream().findFirst();
    }

    @Override
    public void cancelOwnership(long accountId, long id, String reason, Long by) {
        jdbc.update("UPDATE asset_ownership_versions SET status = 'CANCELLED', cancel_reason = ?, cancelled_at = NOW(), cancelled_by = ? WHERE account_id = ? AND id = ?", reason, by, accountId, id);
    }

    // ------------------------------------------------------------------------------------------------ valuations
    @Override
    public ValuationRow insertValuation(long accountId, long assetId, LocalDate date, BigDecimal amount, String method, String sourceNote, Long replaces, String key, String hash, Long by) {
        return jdbc.queryForObject("INSERT INTO asset_valuations (account_id, asset_id, valuation_date, amount, method, source_note, replaces_valuation_id, idempotency_key, request_hash, created_by) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING " + VALUATION_COLS, VALUATION, accountId, assetId, sql(date), amount, method, sourceNote, replaces, key, hash, by);
    }

    @Override
    public List<ValuationRow> valuations(long accountId, long assetId, String status) {
        return jdbc.query("SELECT " + VALUATION_COLS + " FROM asset_valuations WHERE account_id = ? AND asset_id = ? AND (CAST(? AS varchar) IS NULL OR status = ?) ORDER BY valuation_date, id", VALUATION,
                accountId, assetId, status, status);
    }

    @Override
    public Optional<ValuationRow> findValuation(long accountId, long assetId, long id) {
        return jdbc.query("SELECT " + VALUATION_COLS + " FROM asset_valuations WHERE account_id = ? AND asset_id = ? AND id = ?", VALUATION, accountId, assetId, id).stream().findFirst();
    }

    @Override
    public Optional<ValuationRow> valuationByKey(long accountId, long assetId, String key) {
        return jdbc.query("SELECT " + VALUATION_COLS + " FROM asset_valuations WHERE account_id = ? AND asset_id = ? AND idempotency_key = ?", VALUATION, accountId, assetId, key).stream().findFirst();
    }

    @Override
    public void cancelValuation(long accountId, long id, String reason, Long by) {
        jdbc.update("UPDATE asset_valuations SET status = 'CANCELLED', cancel_reason = ?, cancelled_at = NOW(), cancelled_by = ? WHERE account_id = ? AND id = ?", reason, by, accountId, id);
    }

    // ------------------------------------------------------------------------------------------------ debt links
    @Override
    public DebtLinkRow insertDebtLink(long accountId, long assetId, long debtId, BigDecimal allocationPercent, String key, String hash, Long by) {
        return jdbc.queryForObject("INSERT INTO asset_debt_links (account_id, asset_id, debt_id, allocation_percent, idempotency_key, request_hash, created_by) VALUES (?,?,?,?,?,?,?) RETURNING " + LINK_COLS, LINK, accountId, assetId, debtId, allocationPercent, key, hash, by);
    }

    @Override
    public BigDecimal activeDebtAllocationPercent(long accountId, long debtId, Long excludingLinkId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(allocation_percent), 0) FROM asset_debt_links WHERE account_id = ? AND debt_id = ? AND status = 'ACTIVE' AND (CAST(? AS bigint) IS NULL OR id <> ?)",
                BigDecimal.class, accountId, debtId, excludingLinkId, excludingLinkId);
    }

    @Override
    public List<DebtAllocationRow> debtAllocationOptions(long accountId, Long excludingAssetId) {
        return jdbc.query("SELECT d.id, d.name, d.state, d.total_amount, d.remaining_amount, COALESCE(SUM(l.allocation_percent), 0) AS allocated_percent "
                        + "FROM debts d LEFT JOIN asset_debt_links l ON l.account_id = d.account_id AND l.debt_id = d.id AND l.status = 'ACTIVE' "
                        + "AND (CAST(? AS bigint) IS NULL OR l.asset_id <> ?) WHERE d.account_id = ? AND d.state <> 'CANCELLED' GROUP BY d.id, d.name, d.state, d.total_amount, d.remaining_amount ORDER BY d.start_date DESC, d.id DESC",
                (rs, n) -> new DebtAllocationRow(rs.getLong("id"), rs.getString("name"), rs.getString("state"), rs.getBigDecimal("total_amount"), rs.getBigDecimal("remaining_amount"), rs.getBigDecimal("allocated_percent")), excludingAssetId, excludingAssetId, accountId);
    }

    @Override
    public List<DebtLinkRow> debtLinks(long accountId, long assetId, String status) {
        return jdbc.query("SELECT " + LINK_COLS + " FROM asset_debt_links WHERE account_id = ? AND asset_id = ? AND (CAST(? AS varchar) IS NULL OR status = ?) ORDER BY id", LINK, accountId, assetId, status, status);
    }

    @Override
    public Optional<DebtLinkRow> findDebtLink(long accountId, long assetId, long id) {
        return jdbc.query("SELECT " + LINK_COLS + " FROM asset_debt_links WHERE account_id = ? AND asset_id = ? AND id = ?", LINK, accountId, assetId, id).stream().findFirst();
    }

    @Override
    public Optional<DebtLinkRow> debtLinkByKey(long accountId, long assetId, String key) {
        return jdbc.query("SELECT " + LINK_COLS + " FROM asset_debt_links WHERE account_id = ? AND asset_id = ? AND idempotency_key = ?", LINK, accountId, assetId, key).stream().findFirst();
    }

    @Override
    public boolean debtLinkedElsewhere(long accountId, long debtId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM asset_debt_links WHERE account_id = ? AND debt_id = ? AND status = 'ACTIVE')", Boolean.class, accountId, debtId));
    }

    @Override
    public void cancelDebtLink(long accountId, long id, String reason, Long by) {
        jdbc.update("UPDATE asset_debt_links SET status = 'CANCELLED', cancel_reason = ?, cancelled_at = NOW(), cancelled_by = ? WHERE account_id = ? AND id = ?", reason, by, accountId, id);
    }

    // ------------------------------------------------------------------------------------------------ capitalizations
    @Override
    public CapitalizationRow insertCapitalization(long accountId, long assetId, String treatment, long expenseId, BigDecimal amount, LocalDate date, String reason, Long replaces, String key, String hash, Long by) {
        return jdbc.queryForObject("INSERT INTO asset_capitalizations (account_id, asset_id, treatment, expense_id, amount, capitalization_date, reason, replaces_capitalization_id, idempotency_key, request_hash, created_by) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING " + CAP_COLS, CAP, accountId, assetId, treatment, expenseId, amount, sql(date), reason, replaces, key, hash, by);
    }

    @Override
    public List<CapitalizationRow> capitalizations(long accountId, long assetId, String status) {
        return jdbc.query("SELECT " + CAP_COLS + " FROM asset_capitalizations WHERE account_id = ? AND asset_id = ? AND (CAST(? AS varchar) IS NULL OR status = ?) ORDER BY capitalization_date, id", CAP, accountId, assetId, status, status);
    }

    @Override
    public Optional<CapitalizationRow> findCapitalization(long accountId, long assetId, long id) {
        return jdbc.query("SELECT " + CAP_COLS + " FROM asset_capitalizations WHERE account_id = ? AND asset_id = ? AND id = ?", CAP, accountId, assetId, id).stream().findFirst();
    }

    @Override
    public Optional<CapitalizationRow> capitalizationByKey(long accountId, long assetId, String key) {
        return jdbc.query("SELECT " + CAP_COLS + " FROM asset_capitalizations WHERE account_id = ? AND asset_id = ? AND idempotency_key = ?", CAP, accountId, assetId, key).stream().findFirst();
    }

    @Override
    public void cancelCapitalization(long accountId, long id, String reason, Long by) {
        jdbc.update("UPDATE asset_capitalizations SET status = 'CANCELLED', cancel_reason = ?, cancelled_at = NOW(), cancelled_by = ? WHERE account_id = ? AND id = ?", reason, by, accountId, id);
    }

    @Override
    public BigDecimal expenseClassified(long accountId, long expenseId, Long excludeCapitalizationId) {
        return jdbc.queryForObject("SELECT COALESCE((SELECT SUM(c.amount) FROM asset_capitalizations c WHERE c.account_id = e.account_id AND c.expense_id = e.id AND c.status = 'ACTIVE' "
                + "AND c.treatment IN ('ACQUISITION', 'IMPROVEMENT') AND (CAST(? AS bigint) IS NULL OR c.id <> CAST(? AS bigint))), 0) + " + OTHER_CLASSIFIED + " FROM expenses e WHERE e.account_id = ? AND e.id = ?",
                BigDecimal.class, excludeCapitalizationId, excludeCapitalizationId, accountId, expenseId);
    }

    private static final String CANDIDATE_FROM = " FROM expenses e CROSS JOIN LATERAL (SELECT " + EFFECTIVE + " AS amount) eff CROSS JOIN LATERAL (SELECT " + CAPITALIZED + " + " + OTHER_CLASSIFIED + " AS amount) cl "
            + "WHERE e.account_id = ? AND e.status = 'ACTIVE' AND e.source_type <> 'DEBT_PAYMENT' AND e.reconciled_debt_payment_id IS NULL AND e.expense_type IN ('SIMPLE', 'INSTALLMENT') "
            + "AND (CAST(? AS date) IS NULL OR e.expense_date >= CAST(? AS date)) AND (CAST(? AS date) IS NULL OR e.expense_date <= CAST(? AS date)) AND (CAST(? AS numeric) IS NULL OR e.amount >= CAST(? AS numeric)) "
            + "AND (CAST(? AS bigint) IS NULL OR e.category_id = CAST(? AS bigint)) AND eff.amount - cl.amount > 0";

    private static Object[] candidateArgs(long accountId, LocalDate from, LocalDate to, BigDecimal min, Long category) {
        return new Object[]{accountId, sql(from), sql(from), sql(to), sql(to), min, min, category, category};
    }

    @Override
    public List<Candidate> candidates(long accountId, LocalDate from, LocalDate to, BigDecimal minAmount, Long categoryId, int page, int size) {
        List<Object> args = new ArrayList<>(java.util.Arrays.asList(candidateArgs(accountId, from, to, minAmount, categoryId)));
        args.add(size);
        args.add((long) page * size);
        return jdbc.query("SELECT e.id, e.expense_date, e.description, e.amount, eff.amount AS effective, (eff.amount - cl.amount) AS unclassified, "
                + "EXISTS (SELECT 1 FROM asset_capitalizations c WHERE c.account_id = e.account_id AND c.expense_id = e.id AND c.status = 'ACTIVE') AS associated, e.category_id, e.payment_method_id, e.participant_id, e.expense_type"
                + CANDIDATE_FROM + " ORDER BY e.expense_date DESC, e.id DESC LIMIT ? OFFSET ?", (rs, n) -> new Candidate(rs.getLong("id"), date(rs, "expense_date"), rs.getString("description"), rs.getBigDecimal("amount"),
                rs.getBigDecimal("effective"), rs.getBigDecimal("unclassified"), rs.getBoolean("associated"), nullableLong(rs, "category_id"), nullableLong(rs, "payment_method_id"), rs.getLong("participant_id"),
                rs.getString("expense_type")), args.toArray());
    }

    @Override
    public long countCandidates(long accountId, LocalDate from, LocalDate to, BigDecimal minAmount, Long categoryId) {
        Long n = jdbc.queryForObject("SELECT COUNT(*)" + CANDIDATE_FROM, Long.class, candidateArgs(accountId, from, to, minAmount, categoryId));
        return n == null ? 0 : n;
    }

    // ------------------------------------------------------------------------------------------------ disposals
    @Override
    public DisposalRow insertDisposal(long accountId, long assetId, LocalDate date, BigDecimal percentBefore, BigDecimal disposedPercent, long valuationId, BigDecimal valuationAmount, BigDecimal carrying,
                                      BigDecimal proceeds, BigDecimal recovery, BigDecimal gainLoss, String notes, String key, String hash, Long by) {
        return jdbc.queryForObject("INSERT INTO asset_disposals (account_id, asset_id, disposal_date, percent_before, disposed_percent, valuation_id, valuation_amount, carrying_value, proceeds_amount, recovery_of_value, "
                + "gain_loss, notes, idempotency_key, request_hash, created_by) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING " + DISPOSAL_COLS, DISPOSAL, accountId, assetId, sql(date), percentBefore, disposedPercent,
                valuationId, valuationAmount, carrying, proceeds, recovery, gainLoss, notes, key, hash, by);
    }

    @Override
    public void insertDisposalIncome(long accountId, long disposalId, long incomeId, BigDecimal amount) {
        jdbc.update("INSERT INTO asset_disposal_incomes (account_id, disposal_id, income_id, amount) VALUES (?,?,?,?)", accountId, disposalId, incomeId, amount);
    }

    @Override
    public List<DisposalRow> disposals(long accountId, long assetId, String status) {
        return jdbc.query("SELECT " + DISPOSAL_COLS + " FROM asset_disposals WHERE account_id = ? AND asset_id = ? AND (CAST(? AS varchar) IS NULL OR status = ?) ORDER BY disposal_date, id", DISPOSAL, accountId, assetId, status, status);
    }

    @Override
    public Optional<DisposalRow> findDisposal(long accountId, long assetId, long id) {
        return jdbc.query("SELECT " + DISPOSAL_COLS + " FROM asset_disposals WHERE account_id = ? AND asset_id = ? AND id = ?", DISPOSAL, accountId, assetId, id).stream().findFirst();
    }

    @Override
    public Optional<DisposalRow> disposalByKey(long accountId, long assetId, String key) {
        return jdbc.query("SELECT " + DISPOSAL_COLS + " FROM asset_disposals WHERE account_id = ? AND asset_id = ? AND idempotency_key = ?", DISPOSAL, accountId, assetId, key).stream().findFirst();
    }

    @Override
    public List<DisposalIncomeRow> disposalIncomes(long accountId, Collection<Long> disposalIds) {
        if (disposalIds.isEmpty()) {
            return List.of();
        }
        String in = String.join(",", disposalIds.stream().map(x -> "?").toList());
        List<Object> args = new ArrayList<>();
        args.add(accountId);
        args.addAll(disposalIds);
        return jdbc.query("SELECT disposal_id, income_id, amount FROM asset_disposal_incomes WHERE account_id = ? AND disposal_id IN (" + in + ") ORDER BY disposal_id, income_id",
                (rs, n) -> new DisposalIncomeRow(rs.getLong("disposal_id"), rs.getLong("income_id"), rs.getBigDecimal("amount")), args.toArray());
    }

    @Override
    public void cancelDisposal(long accountId, long id, String reason, Long by) {
        jdbc.update("UPDATE asset_disposals SET status = 'CANCELLED', cancel_reason = ?, cancelled_at = NOW(), cancelled_by = ? WHERE account_id = ? AND id = ?", reason, by, accountId, id);
    }

    @Override
    public BigDecimal incomeClassified(long accountId, long incomeId, Long excludeDisposalId) {
        return jdbc.queryForObject("SELECT COALESCE((SELECT SUM(di.amount) FROM asset_disposal_incomes di JOIN asset_disposals d ON d.account_id = di.account_id AND d.id = di.disposal_id "
                + "WHERE di.account_id = ? AND di.income_id = ? AND d.status = 'ACTIVE' AND (CAST(? AS bigint) IS NULL OR d.id <> CAST(? AS bigint))), 0) "
                + "+ COALESCE((SELECT r.loan + r.recovered + r.interest FROM v_fe_income_refs r WHERE r.account_id = ? AND r.income_id = ?), 0)", BigDecimal.class,
                accountId, incomeId, excludeDisposalId, excludeDisposalId, accountId, incomeId);
    }

    // ------------------------------------------------------------------------------------------------ bulk reads
    @Override
    public Map<Long, List<ValuationRow>> activeValuationsByAsset(long accountId) {
        Map<Long, List<ValuationRow>> out = new LinkedHashMap<>();
        jdbc.query("SELECT " + VALUATION_COLS + " FROM asset_valuations WHERE account_id = ? AND status = 'ACTIVE' ORDER BY asset_id, valuation_date", VALUATION, accountId)
                .forEach(v -> out.computeIfAbsent(v.assetId(), k -> new ArrayList<>()).add(v));
        return out;
    }

    @Override
    public Map<Long, List<OwnershipRow>> activeOwnershipByAsset(long accountId) {
        Map<Long, List<OwnershipRow>> out = new LinkedHashMap<>();
        jdbc.query("SELECT " + OWNERSHIP_COLS + " FROM asset_ownership_versions WHERE account_id = ? AND status = 'ACTIVE' ORDER BY asset_id, effective_from", OWNERSHIP, accountId)
                .forEach(v -> out.computeIfAbsent(v.assetId(), k -> new ArrayList<>()).add(v));
        return out;
    }

    @Override
    public Map<Long, List<CapitalizationRow>> activeCapitalizationsByAsset(long accountId) {
        Map<Long, List<CapitalizationRow>> out = new LinkedHashMap<>();
        jdbc.query("SELECT " + CAP_COLS + " FROM asset_capitalizations WHERE account_id = ? AND status = 'ACTIVE' ORDER BY asset_id, capitalization_date, id", CAP, accountId)
                .forEach(v -> out.computeIfAbsent(v.assetId(), k -> new ArrayList<>()).add(v));
        return out;
    }

    @Override
    public Map<Long, DebtLinkRow> activeDebtLinkByAsset(long accountId) {
        Map<Long, DebtLinkRow> out = new LinkedHashMap<>();
        jdbc.query("SELECT " + LINK_COLS + " FROM asset_debt_links WHERE account_id = ? AND status = 'ACTIVE' ORDER BY id", LINK, accountId).forEach(l -> out.putIfAbsent(l.assetId(), l));
        return out;
    }

    @Override
    public Map<Long, List<LinkedDebtRow>> activeLinkedDebtsByAsset(long accountId) {
        Map<Long, List<LinkedDebtRow>> out = new LinkedHashMap<>();
        jdbc.query("SELECT l.asset_id, d.id, d.name, d.state, d.total_amount, d.remaining_amount, l.allocation_percent, "
                        + "COALESCE((SELECT SUM(m.amount) FROM debt_capital_movements m WHERE m.account_id = d.account_id AND m.debt_id = d.id AND m.status = 'ACTIVE'), 0) AS capital_movement_principal, "
                        + "(SELECT COUNT(*) FROM debt_capital_movements m WHERE m.account_id = d.account_id AND m.debt_id = d.id AND m.status = 'ACTIVE') AS capital_movement_count "
                        + "FROM asset_debt_links l JOIN debts d ON d.account_id = l.account_id AND d.id = l.debt_id "
                        + "WHERE l.account_id = ? AND l.status = 'ACTIVE' AND d.state <> 'CANCELLED' ORDER BY l.asset_id, d.id",
                (rs, n) -> new Object[]{rs.getLong("asset_id"), new LinkedDebtRow(rs.getLong("id"), rs.getString("name"), rs.getString("state"),
                        rs.getBigDecimal("total_amount"), rs.getBigDecimal("remaining_amount"), rs.getBigDecimal("allocation_percent"), rs.getBigDecimal("capital_movement_principal"), rs.getLong("capital_movement_count"))}, accountId)
                .forEach(row -> out.computeIfAbsent((Long) row[0], ignored -> new ArrayList<>()).add((LinkedDebtRow) row[1]));
        return out;
    }

    @Override
    public Map<Long, DebtRef> debtsByIds(long accountId, Collection<Long> debtIds) {
        Map<Long, DebtRef> out = new LinkedHashMap<>();
        if (debtIds.isEmpty()) {
            return out;
        }
        List<Object> args = new ArrayList<>();
        args.add(accountId);
        args.addAll(debtIds);
        jdbc.query("SELECT id, name, state, remaining_amount FROM debts WHERE account_id = ? AND id IN (" + String.join(",", debtIds.stream().map(x -> "?").toList()) + ")",
                (rs, n) -> new DebtRef(rs.getLong("id"), rs.getString("name"), rs.getString("state"), rs.getBigDecimal("remaining_amount")), args.toArray()).forEach(d -> out.put(d.id(), d));
        return out;
    }

    @Override
    public List<LinkedDebtRow> activeLinkedDebts(long accountId, long assetId) {
        return jdbc.query("SELECT d.id, d.name, d.state, d.total_amount, d.remaining_amount, l.allocation_percent, "
                        + "COALESCE((SELECT SUM(m.amount) FROM debt_capital_movements m WHERE m.account_id = d.account_id AND m.debt_id = d.id AND m.status = 'ACTIVE'), 0) AS capital_movement_principal, "
                        + "(SELECT COUNT(*) FROM debt_capital_movements m WHERE m.account_id = d.account_id AND m.debt_id = d.id AND m.status = 'ACTIVE') AS capital_movement_count "
                        + "FROM asset_debt_links l JOIN debts d ON d.account_id = l.account_id AND d.id = l.debt_id "
                        + "WHERE l.account_id = ? AND l.asset_id = ? AND l.status = 'ACTIVE' AND d.state <> 'CANCELLED' ORDER BY d.id",
                (rs, n) -> new LinkedDebtRow(rs.getLong("id"), rs.getString("name"), rs.getString("state"), rs.getBigDecimal("total_amount"), rs.getBigDecimal("remaining_amount"), rs.getBigDecimal("allocation_percent"),
                        rs.getBigDecimal("capital_movement_principal"), rs.getLong("capital_movement_count")),
                accountId, assetId);
    }

    @Override
    public List<DebtPaymentRef> activeDebtPayments(long accountId, Collection<Long> debtIds) {
        if (debtIds.isEmpty()) return List.of();
        String placeholders = String.join(",", debtIds.stream().map(x -> "?").toList());
        List<Object> args = new ArrayList<>();
        args.add(accountId);
        args.addAll(debtIds);
        return jdbc.query("SELECT id, debt_id, payment_date, status, amount, capital_amount, interest_amount FROM debt_payments "
                        + "WHERE account_id = ? AND status = 'ACTIVE' AND debt_id IN (" + placeholders + ") ORDER BY payment_date, id",
                (rs, n) -> new DebtPaymentRef(rs.getLong("id"), rs.getLong("debt_id"), rs.getObject("payment_date", LocalDate.class), rs.getString("status"),
                        rs.getBigDecimal("amount"), rs.getBigDecimal("capital_amount"), rs.getBigDecimal("interest_amount")), args.toArray());
    }

    @Override
    public List<PaymentExpenseRef> paymentExpenses(long accountId, Collection<Long> paymentIds) {
        if (paymentIds.isEmpty()) return List.of();
        String placeholders = String.join(",", paymentIds.stream().map(x -> "?").toList());
        List<Object> args = new ArrayList<>();
        args.add(accountId);
        args.addAll(paymentIds);
        return jdbc.query("SELECT e.id, e.description, e.source_debt_payment_id, e.reconciled_debt_payment_id, e.source_type, "
                        + "CASE WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' "
                        + "THEN GREATEST(e.amount - COALESCE(p.amount, 0), 0) ELSE 0 END AS excess_amount "
                        + "FROM expenses e LEFT JOIN debt_payments p ON p.account_id = e.account_id AND p.id = e.reconciled_debt_payment_id "
                        + "WHERE e.account_id = ? AND e.status = 'ACTIVE' AND (e.source_debt_payment_id IN (" + placeholders + ") OR e.reconciled_debt_payment_id IN (" + placeholders + ")) ORDER BY e.id",
                (rs, n) -> {
                    Long source = rs.getObject("source_debt_payment_id", Long.class);
                    Long reconciled = rs.getObject("reconciled_debt_payment_id", Long.class);
                    return new PaymentExpenseRef(reconciled != null ? reconciled : source, rs.getLong("id"), rs.getString("description"), source != null, reconciled != null, rs.getBigDecimal("excess_amount"));
                }, concat(args, paymentIds));
    }

    private static Object[] concat(List<Object> first, Collection<Long> second) {
        List<Object> all = new ArrayList<>(first);
        all.addAll(second);
        return all.toArray();
    }

    @Override
    public Map<Long, BigDecimal> debtPrincipalAt(long accountId, LocalDate asOf) {
        Map<Long, BigDecimal> out = new LinkedHashMap<>();
        jdbc.query("SELECT d.id, d.remaining_amount - COALESCE((SELECT SUM(c.delta) FROM v_debt_principal_changes c WHERE c.account_id = d.account_id AND c.debt_id = d.id AND c.change_date > ?), 0) AS principal "
                + "FROM debts d WHERE d.account_id = ? AND d.state <> 'CANCELLED'", rs -> {
            out.put(rs.getLong("id"), rs.getBigDecimal("principal"));
        }, sql(asOf), accountId);
        return out;
    }

    @Override
    public boolean anyAsset(long accountId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM assets WHERE account_id = ?)", Boolean.class, accountId));
    }
}
