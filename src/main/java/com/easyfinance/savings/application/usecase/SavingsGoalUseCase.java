package com.easyfinance.savings.application.usecase;

import com.easyfinance.funds.application.response.FundViews.FundView;
import com.easyfinance.funds.application.port.out.FundRepositoryPort;
import com.easyfinance.funds.application.service.FundAccess;
import com.easyfinance.funds.application.service.FundAccess.Actor;
import com.easyfinance.funds.application.usecase.FundQueryUseCase;
import com.easyfinance.funds.application.usecase.FundUseCase;
import com.easyfinance.funds.application.usecase.FundUseCase.CreateFund;
import com.easyfinance.funds.application.usecase.FundUseCase.UpdateFund;
import com.easyfinance.funds.domain.DatePrecision;
import com.easyfinance.funds.domain.FundKind;
import com.easyfinance.funds.domain.FundScope;
import com.easyfinance.funds.domain.FundState;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.savings.application.response.SavingsGoalViews.GoalHistoryView;
import com.easyfinance.savings.application.response.SavingsGoalViews.SavingsGoalView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class SavingsGoalUseCase {
    public record CreateGoal(String name, String purpose, FundKind kind, FundScope scope, Long ownerParticipantId,
                             Long heldFinancialAccountId, BigDecimal targetAmount, java.time.LocalDate targetDate,
                             DatePrecision targetDatePrecision, String priority, String idempotencyKey) {}
    public record AttachGoal(String purpose, String priority, String idempotencyKey) {}
    public record UpdateGoal(Long version, Long fundVersion, String purpose, String priority, BigDecimal targetAmount,
                             java.time.LocalDate targetDate, DatePrecision targetDatePrecision, Boolean clearTarget,
                             String reason, String idempotencyKey) {}
    private record GoalRow(long id, long accountId, long fundId, String purpose, String priority, String state,
                           Instant achievedAt, Instant closedAt, String closeReason, long version, Instant createdAt,
                           Instant updatedAt, String requestHash) {}
    private record RevisionRow(String requestHash, GoalHistoryView view) {}

    private final JdbcTemplate jdbc;
    private final LiquidityContext ctx;
    private final FundAccess access;
    private final FundUseCase funds;
    private final FundQueryUseCase fundQueries;
    private final FundRepositoryPort fundRepository;

    public SavingsGoalUseCase(JdbcTemplate jdbc, LiquidityContext ctx, FundAccess access, FundUseCase funds, FundQueryUseCase fundQueries, FundRepositoryPort fundRepository) {
        this.jdbc = jdbc; this.ctx = ctx; this.access = access; this.funds = funds; this.fundQueries = fundQueries; this.fundRepository = fundRepository;
    }

    @Transactional
    public SavingsGoalView create(long accountId, CreateGoal c) {
        Actor actor = access.writer(accountId);
        String key = key(c.idempotencyKey());
        validateText(c.name(), "SAVINGS_GOAL_NAME_INVALID", 120);
        validatePurpose(c.purpose());
        String priority = priority(c.priority());
        FundScope scope = c.scope() == null ? FundScope.FAMILY : c.scope();
        FundKind kind = c.kind() == null ? FundKind.FUTURE_EXPENSE : c.kind();
        DatePrecision precision = c.targetDatePrecision() == null ? (c.targetDate() == null ? DatePrecision.NONE : DatePrecision.EXACT) : c.targetDatePrecision();
        ctx.lockAccountShared(accountId);
        fundRepository.lockIdempotencyKey(accountId, "FUND_GOAL", key);
        GoalRow existing = byKey(accountId, key);
        if (existing != null) {
            FundAccess.requireManage(actor, access.visible(accountId, existing.fundId(), actor));
            String existingHash = createHash(c, priority, scope, kind, precision, existing.fundId());
            if (!Objects.equals(existing.requestHash(), existingHash)) throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with different content.");
            return view(accountId, existing, true);
        }
        FundView fund = funds.create(accountId, new CreateFund(c.name(), kind, scope, c.ownerParticipantId(), c.heldFinancialAccountId(), c.targetAmount(), c.targetDate(),
                precision, null, null, c.purpose(), key));
        String hash = createHash(c, priority, scope, kind, precision, fund.id());
        long id = jdbc.queryForObject("INSERT INTO fund_goal_profiles(account_id,fund_id,purpose,priority,goal_state,idempotency_key,request_hash,created_by,updated_by) VALUES(?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, accountId, fund.id(), clean(c.purpose()), priority, "ACTIVE", key, hash, actor.userId(), actor.userId());
        GoalRow row = byId(accountId, id);
        insertRevision(row, "INITIAL", row.purpose(), row.purpose(), row.priority(), row.priority(), row.state(), row.state(), null, key, hash, actor.userId());
        ctx.audit("SAVINGS_GOAL_CREATED", "SAVINGS_GOAL", id, accountId, Map.of("fundId", fund.id(), "priority", priority), null, Map.of("state", "ACTIVE"));
        return view(accountId, row, false);
    }

    private static String createHash(CreateGoal c, String priority, FundScope scope, FundKind kind, DatePrecision precision, long fundId) {
        return hash("CREATE", c.name(), c.purpose(), kind, scope, priority, c.ownerParticipantId(), c.heldFinancialAccountId(), c.targetAmount(), c.targetDate(), precision, fundId);
    }

    @Transactional
    public SavingsGoalView attach(long accountId, long fundId, AttachGoal c) {
        Actor actor = access.writer(accountId); String key = key(c.idempotencyKey());
        ctx.lockAccountShared(accountId);
        fundRepository.lockIdempotencyKey(accountId, "FUND_GOAL", key);
        var fund = access.visibleLocked(accountId, fundId, actor); FundAccess.requireManage(actor, fund);
        GoalRow replay = byKey(accountId, key);
        if (replay != null) {
            String replayHash = hash("ATTACH", fundId, c.purpose(), priority(c.priority()));
            if (!Objects.equals(replay.requestHash(), replayHash)) throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with different content.");
            return view(accountId, replay, true);
        }
        if (byFund(accountId, fundId) != null) throw new ConflictException("SAVINGS_GOAL_ALREADY_EXISTS_FOR_FUND", "The fund already has a savings goal.");
        validatePurpose(c.purpose()); String p = priority(c.priority()); String hash = hash("ATTACH", fundId, c.purpose(), p);
        long id = jdbc.queryForObject("INSERT INTO fund_goal_profiles(account_id,fund_id,purpose,priority,goal_state,idempotency_key,request_hash,created_by,updated_by) VALUES(?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, accountId, fundId, clean(c.purpose()), p, "ACTIVE", key, hash, actor.userId(), actor.userId());
        GoalRow row = byId(accountId, id); insertRevision(row, "INITIAL", row.purpose(), row.purpose(), p, p, "ACTIVE", "ACTIVE", null, key, hash, actor.userId());
        ctx.audit("SAVINGS_GOAL_ATTACHED", "SAVINGS_GOAL", id, accountId, Map.of("fundId", fundId), null, Map.of("state", "ACTIVE"));
        return view(accountId, row, false);
    }

    @Transactional(readOnly = true)
    public List<SavingsGoalView> list(long accountId, String state, String priority) {
        Actor actor = access.reader(accountId);
        String sql = "SELECT id,account_id,fund_id,purpose,priority,goal_state,achieved_at,closed_at,close_reason,version,created_at,updated_at,request_hash FROM fund_goal_profiles WHERE account_id=?";
        List<Object> args = new java.util.ArrayList<>(); args.add(accountId);
        if (state != null) { sql += " AND goal_state=?"; args.add(state); }
        if (priority != null) { sql += " AND priority=?"; args.add(priority); }
        sql += " ORDER BY priority DESC,id";
        return jdbc.query(sql, (rs,n) -> row(rs), args.toArray()).stream().filter(r -> visible(accountId, r, actor)).map(r -> view(accountId, r, false)).toList();
    }

    @Transactional(readOnly = true)
    public SavingsGoalView get(long accountId, long goalId) { Actor actor = access.reader(accountId); GoalRow r = byId(accountId, goalId); if (r == null || !visible(accountId, r, actor)) throw FundAccess.fundNotFound(); return view(accountId, r, false); }

    @Transactional(readOnly = true)
    public FundView fund(long accountId, long goalId) { GoalRow r = byId(accountId, goalId); if (r == null) throw FundAccess.fundNotFound(); get(accountId, goalId); return fundQueries.get(accountId, r.fundId(), null, null); }

    @Transactional(readOnly = true)
    public List<GoalHistoryView> history(long accountId, long goalId) {
        get(accountId, goalId);
        return jdbc.query("SELECT id,change_type,previous_purpose,new_purpose,previous_priority,new_priority,previous_state,new_state,reason,changed_at,changed_by FROM fund_goal_revisions WHERE account_id=? AND goal_id=? ORDER BY id",
                (rs,n) -> new GoalHistoryView(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getString(9),rs.getTimestamp(10).toInstant(),rs.getObject(11,Long.class)), accountId, goalId);
    }

    @Transactional
    public SavingsGoalView update(long accountId, long goalId, UpdateGoal u) {
        Actor actor = access.writer(accountId); String key = key(u.idempotencyKey());
        ctx.lockAccountShared(accountId); GoalRow row = locked(accountId, goalId, actor); FundAccess.requireManage(actor, access.visible(accountId, row.fundId(), actor));
        RevisionRow replay = revisionByKey(accountId, key); if (replay != null) { if (!Objects.equals(replay.requestHash(), hashUpdate(goalId, u))) throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with different content."); return get(accountId, goalId); }
        if (row.version() != u.version()) throw new ConflictException("SAVINGS_GOAL_VERSION_CONFLICT", "The savings goal was modified by someone else.");
        if ("CLOSED".equals(row.state())) throw new BusinessRuleViolationException("SAVINGS_GOAL_STATE_INVALID", "A closed goal must be reopened before editing.");
        validatePurpose(u.purpose()); String p = u.priority() == null ? row.priority() : priority(u.priority());
        FundView current = fundQueries.get(accountId, row.fundId(), null, null);
        if (u.fundVersion() == null || current.version() != u.fundVersion()) throw new ConflictException("FUND_VERSION_CONFLICT", "The fund was modified by someone else.");
        boolean target = u.targetAmount() != null || u.targetDate() != null || u.targetDatePrecision() != null || Boolean.TRUE.equals(u.clearTarget());
        if (target) funds.update(accountId, row.fundId(), new UpdateFund(u.fundVersion(), null, null, u.targetAmount(), u.targetDate(), u.targetDatePrecision(), null, null, u.clearTarget(), null, null));
        String purpose = u.purpose() == null ? row.purpose() : clean(u.purpose()); String hash = hashUpdate(goalId, u);
        jdbc.update("UPDATE fund_goal_profiles SET purpose=?,priority=?,version=version+1,updated_at=NOW(),updated_by=? WHERE account_id=? AND id=?", purpose, p, actor.userId(), accountId, goalId);
        GoalRow next = byId(accountId, goalId); insertRevision(next, "UPDATE", row.purpose(), next.purpose(), row.priority(), next.priority(), row.state(), next.state(), u.reason(), key, hash, actor.userId());
        ctx.audit("SAVINGS_GOAL_UPDATED", "SAVINGS_GOAL", goalId, accountId, Map.of("fundId", row.fundId()), Map.of("version", row.version()), Map.of("version", next.version()));
        return view(accountId, next, false);
    }

    @Transactional
    public SavingsGoalView transition(long accountId, long goalId, String action, String reason, boolean releaseFundBalance, String idempotencyKey) {
        Actor actor = access.writer(accountId); String key = key(idempotencyKey); ctx.lockAccountShared(accountId);
        GoalRow row = locked(accountId, goalId, actor); FundAccess.requireManage(actor, access.visible(accountId, row.fundId(), actor));
        if ("CLOSE".equals(action) && (reason == null || reason.isBlank())) throw new BusinessRuleViolationException("SAVINGS_GOAL_CLOSE_REASON_REQUIRED", "A closing reason is required.");
        String target = switch (action) { case "PAUSE" -> "PAUSED"; case "RESUME", "REOPEN" -> "ACTIVE"; case "ACHIEVE" -> "ACHIEVED"; case "CLOSE" -> "CLOSED"; default -> throw new BusinessRuleViolationException("SAVINGS_GOAL_STATE_INVALID", "Unknown savings goal transition."); };
        RevisionRow replay = revisionByKey(accountId, key); String hash = hash("TRANSITION", goalId, action, reason, releaseFundBalance); if (replay != null) { if (!Objects.equals(replay.requestHash(), hash)) throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with different content."); return get(accountId, goalId); }
        boolean allowed = switch (action) {
            case "PAUSE", "ACHIEVE" -> "ACTIVE".equals(row.state());
            case "RESUME" -> "PAUSED".equals(row.state());
            case "REOPEN" -> "CLOSED".equals(row.state());
            case "CLOSE" -> List.of("ACTIVE", "PAUSED", "ACHIEVED").contains(row.state());
            default -> false;
        };
        if (!allowed) throw new BusinessRuleViolationException("SAVINGS_GOAL_STATE_INVALID", "The savings goal transition is not allowed from its current state.");
        if ("REOPEN".equals(action) && !"CLOSED".equals(row.state())) throw new BusinessRuleViolationException("SAVINGS_GOAL_STATE_INVALID", "Only a closed goal can be reopened.");
        if ("RESUME".equals(action) && !"PAUSED".equals(row.state())) throw new BusinessRuleViolationException("SAVINGS_GOAL_STATE_INVALID", "Only a paused goal can be resumed.");
        if ("RESUME".equals(action) || "REOPEN".equals(action) || "ACHIEVE".equals(action)) {
            FundView f = fundQueries.get(accountId, row.fundId(), null, null);
            if (!"ACTIVE".equals(f.state())) throw new BusinessRuleViolationException("SAVINGS_GOAL_FUND_NOT_ACTIVE", "The linked fund must be active.");
            if ("ACHIEVE".equals(action) && (f.target() == null || f.target().amount() == null || f.balance().compareTo(f.target().amount()) < 0)) throw new BusinessRuleViolationException("SAVINGS_GOAL_REQUIRES_CONFIRMATION", "The current fund balance has not reached the target.");
        }
        if ("CLOSE".equals(action) && releaseFundBalance) funds.changeState(accountId, row.fundId(), "CLOSE", reason, true);
        jdbc.update("UPDATE fund_goal_profiles SET goal_state=?,achieved_at=CASE WHEN ?='ACHIEVED' THEN NOW() ELSE achieved_at END,closed_at=CASE WHEN ?='CLOSED' THEN NOW() ELSE NULL END,close_reason=?,version=version+1,updated_at=NOW(),updated_by=? WHERE account_id=? AND id=?", target, target, target, clean(reason), actor.userId(), accountId, goalId);
        GoalRow next = byId(accountId, goalId); insertRevision(next, action, row.purpose(), next.purpose(), row.priority(), next.priority(), row.state(), next.state(), clean(reason), key, hash, actor.userId());
        ctx.audit("SAVINGS_GOAL_" + action, "SAVINGS_GOAL", goalId, accountId, LiquidityContext.map("fundId", row.fundId(), "reason", clean(reason)), Map.of("state", row.state()), Map.of("state", next.state()));
        return view(accountId, next, false);
    }

    private SavingsGoalView view(long accountId, GoalRow row, boolean replayed) {
        Actor actor = access.reader(accountId); FundView fund = fundQueries.get(accountId, row.fundId(), null, null);
        boolean fulfilled = fund.target() != null && fund.target().amount() != null && fund.balance().compareTo(fund.target().amount()) >= 0;
        String achievement = fulfilled ? "FULFILLED" : "ACHIEVED".equals(row.state()) ? "ACHIEVED_WITHDRAWN" : fund.target() == null || fund.target().amount() == null ? "NO_TARGET" : "IN_PROGRESS";
        if (!List.of("ACTIVE", "ACHIEVED").contains(row.state())) fund = withoutSuggestion(fund);
        BigDecimal progress = fund.coverage();
        List<Map<String,Object>> projects = jdbc.queryForList("SELECT p.id AS project_id,p.name,p.state,fp.planned_amount,fp.status FROM project_financing_plans fp JOIN projects p ON p.account_id=fp.account_id AND p.id=fp.project_id WHERE fp.account_id=? AND fp.fund_id=? ORDER BY p.id", accountId, row.fundId());
        return new SavingsGoalView(row.id(), row.fundId(), row.purpose(), row.priority(), row.state(), achievement, fulfilled, progress, fund, projects, row.createdAt(), row.updatedAt(), replayed, row.version());
    }

    private static FundView withoutSuggestion(FundView f) {
        return new FundView(f.id(), f.name(), f.kind(), f.scope(), f.ownerParticipantId(), f.state(), f.notes(), f.version(), f.renewalCount(), f.heldFinancialAccountId(), f.target(), f.balance(), f.declaredOpeningBalance(), f.shortfall(), f.coverage(), f.overFunded(), null, f.held(), f.dataWarnings(), f.balanceAsOf(), f.createdAt(), f.updatedAt(), f.replayed(), f.cardFinancialAccountId(), f.cardPaymentReserve());
    }

    private GoalRow locked(long accountId, long id, Actor actor) { GoalRow r = jdbc.query("SELECT id,account_id,fund_id,purpose,priority,goal_state,achieved_at,closed_at,close_reason,version,created_at,updated_at,request_hash FROM fund_goal_profiles WHERE account_id=? AND id=? FOR UPDATE", (rs,n)->row(rs), accountId, id).stream().findFirst().orElseThrow(() -> new NotFoundException("SAVINGS_GOAL_NOT_FOUND", "Savings goal was not found.")); if (!visible(accountId, r, actor)) throw FundAccess.fundNotFound(); return r; }
    private GoalRow byId(long accountId, long id) { return jdbc.query("SELECT id,account_id,fund_id,purpose,priority,goal_state,achieved_at,closed_at,close_reason,version,created_at,updated_at,request_hash FROM fund_goal_profiles WHERE account_id=? AND id=?", (rs,n)->row(rs), accountId, id).stream().findFirst().orElse(null); }
    private GoalRow byFund(long accountId, long fundId) { return jdbc.query("SELECT id,account_id,fund_id,purpose,priority,goal_state,achieved_at,closed_at,close_reason,version,created_at,updated_at,request_hash FROM fund_goal_profiles WHERE account_id=? AND fund_id=?", (rs,n)->row(rs), accountId, fundId).stream().findFirst().orElse(null); }
    private GoalRow byKey(long accountId, String key) { return jdbc.query("SELECT id,account_id,fund_id,purpose,priority,goal_state,achieved_at,closed_at,close_reason,version,created_at,updated_at,request_hash FROM fund_goal_profiles WHERE account_id=? AND idempotency_key=?", (rs,n)->row(rs), accountId, key).stream().findFirst().orElse(null); }
    private RevisionRow revisionByKey(long accountId, String key) { return jdbc.query("SELECT request_hash,id,change_type,previous_purpose,new_purpose,previous_priority,new_priority,previous_state,new_state,reason,changed_at,changed_by FROM fund_goal_revisions WHERE account_id=? AND idempotency_key=?", (rs,n)->new RevisionRow(rs.getString(1), new GoalHistoryView(rs.getLong(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getString(9),rs.getString(10),rs.getTimestamp(11).toInstant(),rs.getObject(12,Long.class))), accountId, key).stream().findFirst().orElse(null); }
    private void insertRevision(GoalRow row, String type, String oldPurpose, String newPurpose, String oldPriority, String newPriority, String oldState, String newState, String reason, String key, String hash, long by) { jdbc.update("INSERT INTO fund_goal_revisions(account_id,goal_id,change_type,previous_purpose,new_purpose,previous_priority,new_priority,previous_state,new_state,reason,idempotency_key,request_hash,changed_by) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)", row.accountId(), row.id(), type, oldPurpose, newPurpose, oldPriority, newPriority, oldState, newState, reason, key, hash, by); }
    private boolean visible(long accountId, GoalRow r, Actor actor) { try { access.visible(accountId, r.fundId(), actor); return true; } catch (NotFoundException e) { return false; } }
    private static GoalRow row(java.sql.ResultSet rs) throws java.sql.SQLException { return new GoalRow(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getTimestamp(7)==null?null:rs.getTimestamp(7).toInstant(),rs.getTimestamp(8)==null?null:rs.getTimestamp(8).toInstant(),rs.getString(9),rs.getLong(10),rs.getTimestamp(11).toInstant(),rs.getTimestamp(12).toInstant(),rs.getString(13)); }
    private static String key(String k) { return LiquidityContext.requireKey(k); }
    private static String clean(String s) { return s == null || s.isBlank() ? null : s.trim(); }
    private static void validatePurpose(String p) { if (p != null && p.length() > 500) throw new BusinessRuleViolationException("SAVINGS_GOAL_PURPOSE_INVALID", "purpose cannot exceed 500 characters."); }
    private static void validateText(String s, String code, int max) { if (s == null || s.isBlank() || s.trim().length() > max) throw new BusinessRuleViolationException(code, "name is required and has a maximum length of " + max + "."); }
    private static String priority(String p) { String v = p == null || p.isBlank() ? "MEDIUM" : p.trim().toUpperCase(); if (!List.of("LOW","MEDIUM","HIGH","CRITICAL").contains(v)) throw new BusinessRuleViolationException("SAVINGS_GOAL_PRIORITY_INVALID", "priority is invalid."); return v; }
    private static String hash(Object... values) { try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(java.util.Arrays.stream(values).map(String::valueOf).collect(java.util.stream.Collectors.joining("|")).getBytes(java.nio.charset.StandardCharsets.UTF_8))); } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); } }
    private static String hashUpdate(long id, UpdateGoal u) { return hash("UPDATE", id, u.version(), u.fundVersion(), u.purpose(), u.priority(), u.targetAmount(), u.targetDate(), u.targetDatePrecision(), u.clearTarget(), u.reason()); }
}
