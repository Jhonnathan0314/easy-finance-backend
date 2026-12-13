package com.easyfinance.projects.application.usecase;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** EF-13 application service. Project records are references and plans; they never post financial events. */
@Service
public class ProjectUseCase {
    private static final String ECONOMIC_COST = "(CASE WHEN e.reconciled_debt_payment_id IS NULL THEN e.amount WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - COALESCE((SELECT p.amount FROM debt_payments p WHERE p.account_id=e.account_id AND p.id=e.reconciled_debt_payment_id),0) ELSE 0 END)";
    private final JdbcTemplate jdbc;
    private final LiquidityContext ctx;

    public ProjectUseCase(JdbcTemplate jdbc, LiquidityContext ctx) { this.jdbc = jdbc; this.ctx = ctx; }

    public record ProjectView(Long id, String name, String description, String state, String scope, Long ownerParticipantId,
                              LocalDate plannedStartDate, LocalDate plannedEndDate, Long version) {}
    public record ProjectSummary(BigDecimal original, BigDecimal current, BigDecimal executed, BigDecimal paid, BigDecimal pendingPayment,
                          BigDecimal committed, BigDecimal balanceToCommit, BigDecimal overspent, BigDecimal variancePercent) {}
    public record ProjectDetail(ProjectView project, ProjectSummary summary) {}
    public record CreateProject(String name, String description, String state, String scope, Long ownerParticipantId,
                                LocalDate plannedStartDate, LocalDate plannedEndDate, String idempotencyKey) {}
    public record BudgetLine(String name, Long stageId, Long categoryId, String lineType, BigDecimal plannedAmount, String reason, String idempotencyKey) {}
    public record Stage(String name, int sequenceNumber, LocalDate plannedStartDate, LocalDate plannedEndDate, String idempotencyKey) {}
    public record Allocation(Long stageId, Long budgetLineId, Long expenseId, BigDecimal amount, String reason, String idempotencyKey) {}
    public record Commitment(Long stageId, Long budgetLineId, String description, BigDecimal expectedAmount, LocalDate expectedDate, String idempotencyKey) {}
    public record Financing(String sourceKind, Long fundId, Long debtId, BigDecimal plannedAmount, String idempotencyKey) {}
    public record AssetLink(Long stageId, Long assetId, String role, String reason, String idempotencyKey) {}

    private static String hash(Object... values) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Object v : values) md.update(String.valueOf(v).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String key(String value) {
        return LiquidityContext.requireKey(value);
    }

    private AccountAccess writeAccess(long accountId) { return ctx.writer(accountId); }
    private void requireAdminOrOwner(AccountAccess access, Long owner) {
        if (access.membership().role() != AccountParticipantRole.ACCOUNT_ADMIN && !Long.valueOf(access.membership().participantId()).equals(owner))
            throw new ForbiddenOperationException("PROJECT_OPERATION_NOT_ALLOWED", "Only an account administrator or project owner may modify this project.");
    }
    private ProjectView project(long accountId, long id, boolean lock) {
        String sql = "SELECT id,name,description,state,scope,owner_participant_id,planned_start_date,planned_end_date,version FROM projects WHERE account_id=? AND id=?" + (lock ? " FOR UPDATE" : "");
        return jdbc.query(sql, (rs,n) -> new ProjectView(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getObject(6,Long.class),
                rs.getObject(7,LocalDate.class),rs.getObject(8,LocalDate.class),rs.getLong(9)), accountId,id).stream().findFirst().orElseThrow(() -> new NotFoundException("PROJECT_NOT_FOUND", "Project was not found."));
    }
    private void lockKey(long accountId, String scope, String idempotencyKey) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('projects_idem:' || ?::text || ':' || ? || ':' || ?,0))", rs -> {}, accountId, scope, idempotencyKey);
    }
    private void checkProjectAccount(long accountId, Long id) { project(accountId,id,false); }

    @Transactional
    public ProjectView create(long accountId, CreateProject c) {
        AccountAccess access = writeAccess(accountId);
        ctx.lockAccountShared(accountId);
        String k = key(c.idempotencyKey()); lockKey(accountId,"PROJECT",k);
        var existing = jdbc.query("SELECT id,name,description,state,scope,owner_participant_id,planned_start_date,planned_end_date,version,request_hash FROM projects WHERE account_id=? AND idempotency_key=?",
                (rs,n) -> new Object[]{new ProjectView(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getObject(6,Long.class),rs.getObject(7,LocalDate.class),rs.getObject(8,LocalDate.class),rs.getLong(9)),rs.getString(10)},accountId,k);
        if (!existing.isEmpty()) { if (!existing.get(0)[1].equals(hash(c.name(),c.description(),c.scope(),c.ownerParticipantId(),c.plannedStartDate(),c.plannedEndDate()))) throw new ConflictException("IDEMPOTENCY_KEY_REUSED","The idempotency key was already used with different content."); return (ProjectView) existing.get(0)[0]; }
        String scope = c.scope()==null ? "FAMILY" : c.scope();
        Long owner = c.ownerParticipantId();
        if ("INDIVIDUAL".equals(scope) && owner == null) owner = (long) access.membership().participantId();
        if ("INDIVIDUAL".equals(scope) && !access.membership().role().equals(AccountParticipantRole.ACCOUNT_ADMIN) && !Long.valueOf(access.membership().participantId()).equals(owner)) throw new ForbiddenOperationException("PROJECT_OPERATION_NOT_ALLOWED","An individual project must belong to the current participant.");
        if ("FAMILY".equals(scope)) requireAdminOrOwner(access,null);
        String h=hash(c.name(),c.description(),scope,owner,c.plannedStartDate(),c.plannedEndDate());
        Long id=jdbc.queryForObject("INSERT INTO projects(account_id,name,description,state,scope,owner_participant_id,planned_start_date,planned_end_date,idempotency_key,request_hash,created_by,updated_by) VALUES(?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class,accountId,c.name(),c.description(),c.state()==null?"DRAFT":c.state(),scope,owner,c.plannedStartDate(),c.plannedEndDate(),k,h,ctx.user().userId(),ctx.user().userId());
        ctx.audit("PROJECT_CREATED","PROJECT",id,accountId,LiquidityContext.map("scope",scope),null,Map.of("state",c.state()==null?"DRAFT":c.state()));
        return project(accountId,id,false);
    }

    public List<ProjectView> list(long accountId, String state) {
        ctx.reader(accountId);
        return jdbc.query("SELECT id,name,description,state,scope,owner_participant_id,planned_start_date,planned_end_date,version FROM projects WHERE account_id=? AND (? IS NULL OR state=?) ORDER BY id",
                (rs,n)->new ProjectView(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getObject(6,Long.class),rs.getObject(7,LocalDate.class),rs.getObject(8,LocalDate.class),rs.getLong(9)),accountId,state,state);
    }

    public ProjectDetail get(long accountId,long projectId) { ctx.reader(accountId); return new ProjectDetail(project(accountId,projectId,false), summary(accountId,projectId)); }

    private void mutableProject(long accountId,long projectId) {
        AccountAccess access=writeAccess(accountId); ctx.lockAccountShared(accountId); ProjectView p=project(accountId,projectId,true); requireAdminOrOwner(access,p.ownerParticipantId());
        if ("ARCHIVED".equals(p.state())) throw new BusinessRuleViolationException("PROJECT_RECORD_NOT_ACTIVE","Archived projects are read-only.");
    }

    @Transactional
    public void addBudgetLine(long accountId,long projectId,BudgetLine b) {
        mutableProject(accountId,projectId); String k=key(b.idempotencyKey()); lockKey(accountId,"BUDGET_LINE:"+projectId,k);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM project_budget_lines WHERE account_id=? AND project_id=? AND idempotency_key=?",Long.class,accountId,projectId,k)>0) return;
        if (b.stageId()!=null && jdbc.queryForObject("SELECT COUNT(*) FROM project_stages WHERE account_id=? AND project_id=? AND id=? AND state<>'CANCELLED'",Long.class,accountId,projectId,b.stageId())==0) throw new NotFoundException("PROJECT_STAGE_NOT_FOUND","Stage was not found in this project.");
        BigDecimal amount=LiquidityContext.scale2(b.plannedAmount(),"PROJECT_BUDGET_LINE_INVALID","plannedAmount must have at most two decimals.");
        Long id=jdbc.queryForObject("INSERT INTO project_budget_lines(account_id,project_id,stage_id,category_id,name,line_type,planned_amount,reason,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?,?,?) RETURNING id",Long.class,
                accountId,projectId,b.stageId(),b.categoryId(),b.name(),b.lineType()==null?"DIRECT":b.lineType(),amount,b.reason(),k,hash(b.name(),amount),ctx.user().userId());
        jdbc.update("INSERT INTO project_budget_revisions(account_id,project_id,budget_line_id,revision_type,previous_amount,new_amount,reason,idempotency_key,created_by) VALUES(?,?,?,?,?,?,?,?,?)",accountId,projectId,id,"INITIAL",null,amount,b.reason()==null?"initial budget":b.reason(),k,ctx.user().userId());
        ctx.audit("PROJECT_BUDGET_LINE_CREATED","PROJECT",projectId,accountId,Map.of("budgetLineId",id),null,Map.of("amount",amount.toString()));
    }

    @Transactional
    public void addStage(long accountId, long projectId, Stage s) {
        mutableProject(accountId, projectId); String k=key(s.idempotencyKey()); lockKey(accountId,"STAGE:"+projectId,k);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM project_stages WHERE account_id=? AND project_id=? AND idempotency_key=?",Long.class,accountId,projectId,k)>0) return;
        if (s.sequenceNumber() < 1) throw new BusinessRuleViolationException("PROJECT_STAGE_INVALID","sequenceNumber must be positive.");
        jdbc.update("INSERT INTO project_stages(account_id,project_id,name,sequence_number,planned_start_date,planned_end_date,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?)",accountId,projectId,s.name(),s.sequenceNumber(),s.plannedStartDate(),s.plannedEndDate(),k,hash(s.name(),s.sequenceNumber(),s.plannedStartDate(),s.plannedEndDate()),ctx.user().userId());
    }

    @Transactional
    public void allocate(long accountId,long projectId,Allocation a) {
        mutableProject(accountId,projectId); String k=key(a.idempotencyKey()); lockKey(accountId,"ALLOCATION:"+projectId,k);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM project_expense_allocations WHERE account_id=? AND project_id=? AND idempotency_key=?",Long.class,accountId,projectId,k)>0) return;
        BigDecimal amount=LiquidityContext.scale2(a.amount(),"PROJECT_EXPENSE_ALLOCATION_INVALID","amount must have at most two decimals.");
        var expense=jdbc.query("SELECT id,status,"+ECONOMIC_COST+" AS economic_cost FROM expenses e WHERE e.account_id=? AND e.id=? FOR UPDATE",(rs,n)->new Object[]{rs.getString(2),rs.getBigDecimal(3)},accountId,a.expenseId()).stream().findFirst().orElseThrow(()->new NotFoundException("PROJECT_EXPENSE_NOT_FOUND","Expense was not found."));
        if (!"ACTIVE".equals(expense[0])) throw new BusinessRuleViolationException("PROJECT_EXPENSE_REFERENCE_UNAVAILABLE","Only active expenses may be allocated.");
        if (a.budgetLineId()!=null && jdbc.queryForObject("SELECT COUNT(*) FROM project_budget_lines WHERE account_id=? AND project_id=? AND id=? AND status='ACTIVE'",Long.class,accountId,projectId,a.budgetLineId())==0) throw new NotFoundException("PROJECT_BUDGET_LINE_INVALID","Budget line was not found in this project.");
        BigDecimal used=jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM project_expense_allocations WHERE account_id=? AND expense_id=? AND status='ACTIVE'",BigDecimal.class,accountId,a.expenseId());
        if (used.add(amount).compareTo((BigDecimal)expense[1])>0) throw new ConflictException("PROJECT_EXPENSE_ALLOCATION_EXCEEDS_RECORD","Active allocations exceed the expense economic cost.");
        jdbc.update("INSERT INTO project_expense_allocations(account_id,project_id,stage_id,budget_line_id,expense_id,amount,reason,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?,?)",accountId,projectId,a.stageId(),a.budgetLineId(),a.expenseId(),amount,a.reason(),k,hash(a.expenseId(),amount),ctx.user().userId());
        ctx.audit("PROJECT_EXPENSE_ALLOCATED","PROJECT",projectId,accountId,Map.of("expenseId",a.expenseId(),"amount",amount.toString()),null,null);
    }

    @Transactional
    public void addCommitment(long accountId,long projectId,Commitment c) {
        mutableProject(accountId,projectId); String k=key(c.idempotencyKey()); lockKey(accountId,"COMMITMENT:"+projectId,k);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM project_commitments WHERE account_id=? AND project_id=? AND idempotency_key=?",Long.class,accountId,projectId,k)>0)return;
        jdbc.update("INSERT INTO project_commitments(account_id,project_id,stage_id,budget_line_id,description,expected_amount,expected_date,status,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?,?,?)",accountId,projectId,c.stageId(),c.budgetLineId(),c.description(),LiquidityContext.scale2(c.expectedAmount(),"PROJECT_COMMITMENT_INVALID","expectedAmount must have at most two decimals."),c.expectedDate(),"COMMITTED",k,hash(c.description(),c.expectedAmount(),c.expectedDate()),ctx.user().userId());
    }

    @Transactional
    public void realize(long accountId,long projectId,long commitmentId,long expenseId) {
        mutableProject(accountId,projectId); jdbc.query("SELECT id FROM project_commitments WHERE account_id=? AND project_id=? AND id=? FOR UPDATE",rs->{},accountId,projectId,commitmentId);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM project_commitments WHERE account_id=? AND project_id=? AND id=? AND status IN ('PLANNED','COMMITTED')",Long.class,accountId,projectId,commitmentId)==0) throw new ConflictException("PROJECT_COMMITMENT_INVALID","Commitment is already realized or cancelled.");
        jdbc.update("UPDATE project_commitments SET status='REALIZED',expense_id=?,updated_at=NOW() WHERE account_id=? AND project_id=? AND id=?",expenseId,accountId,projectId,commitmentId);
    }

    @Transactional
    public void addFinancing(long accountId,long projectId,Financing f) {
        mutableProject(accountId,projectId); String k=key(f.idempotencyKey()); lockKey(accountId,"FINANCING:"+projectId,k);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM project_financing_plans WHERE account_id=? AND project_id=? AND idempotency_key=?",Long.class,accountId,projectId,k)>0)return;
        if ("FUND".equals(f.sourceKind()) && jdbc.queryForObject("SELECT COUNT(*) FROM funds WHERE account_id=? AND id=? AND state='ACTIVE'",Long.class,accountId,f.fundId())==0) throw new NotFoundException("PROJECT_FUND_NOT_FOUND","Active fund was not found.");
        if ("DEBT".equals(f.sourceKind()) && jdbc.queryForObject("SELECT COUNT(*) FROM debts WHERE account_id=? AND id=? AND state='ACTIVE'",Long.class,accountId,f.debtId())==0) throw new NotFoundException("PROJECT_DEBT_NOT_FOUND","Active debt was not found.");
        if (!"OWN_FUNDS".equals(f.sourceKind()) && !"FUND".equals(f.sourceKind()) && !"DEBT".equals(f.sourceKind())) throw new BusinessRuleViolationException("PROJECT_FINANCING_SOURCE_INVALID","sourceKind must be OWN_FUNDS, FUND or DEBT.");
        jdbc.update("INSERT INTO project_financing_plans(account_id,project_id,source_kind,fund_id,debt_id,planned_amount,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?)",accountId,projectId,f.sourceKind(),f.fundId(),f.debtId(),LiquidityContext.scale2(f.plannedAmount(),"PROJECT_FINANCING_SOURCE_INVALID","plannedAmount must have at most two decimals."),k,hash(f.sourceKind(),f.fundId(),f.debtId(),f.plannedAmount()),ctx.user().userId());
    }

    @Transactional
    public void linkAsset(long accountId,long projectId,AssetLink a) {
        mutableProject(accountId,projectId); String k=key(a.idempotencyKey()); lockKey(accountId,"ASSET_LINK:"+projectId,k);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM project_asset_links WHERE account_id=? AND project_id=? AND idempotency_key=?",Long.class,accountId,projectId,k)>0)return;
        if (jdbc.queryForObject("SELECT COUNT(*) FROM assets WHERE account_id=? AND id=? AND state='ACTIVE'",Long.class,accountId,a.assetId())==0) throw new NotFoundException("PROJECT_ASSET_NOT_FOUND","Active asset was not found.");
        jdbc.update("INSERT INTO project_asset_links(account_id,project_id,stage_id,asset_id,role,reason,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?)",accountId,projectId,a.stageId(),a.assetId(),a.role(),a.reason(),k,hash(a.assetId(),a.role()),ctx.user().userId());
    }

    public ProjectSummary summary(long accountId,long projectId) {
        ctx.reader(accountId); checkProjectAccount(accountId,projectId);
        BigDecimal current=jdbc.queryForObject("SELECT COALESCE(SUM(planned_amount),0) FROM project_budget_lines WHERE account_id=? AND project_id=? AND status='ACTIVE'",BigDecimal.class,accountId,projectId);
        BigDecimal original=jdbc.queryForObject("SELECT COALESCE(SUM(new_amount),0) FROM project_budget_revisions r WHERE r.account_id=? AND r.project_id=? AND r.revision_type='INITIAL'",BigDecimal.class,accountId,projectId);
        BigDecimal executed=jdbc.queryForObject("SELECT COALESCE(SUM(ea.amount),0) FROM project_expense_allocations ea JOIN expenses e ON e.account_id=ea.account_id AND e.id=ea.expense_id WHERE ea.account_id=? AND ea.project_id=? AND ea.status='ACTIVE' AND e.status='ACTIVE'",BigDecimal.class,accountId,projectId);
        BigDecimal paid=jdbc.queryForObject("SELECT COALESCE(SUM(ea.amount),0) FROM project_expense_allocations ea JOIN expenses e ON e.account_id=ea.account_id AND e.id=ea.expense_id WHERE ea.account_id=? AND ea.project_id=? AND ea.status='ACTIVE' AND e.status='ACTIVE' AND e.payment_state='PAID'",BigDecimal.class,accountId,projectId);
        BigDecimal committed=jdbc.queryForObject("SELECT COALESCE(SUM(expected_amount),0) FROM project_commitments WHERE account_id=? AND project_id=? AND status IN ('PLANNED','COMMITTED')",BigDecimal.class,accountId,projectId);
        BigDecimal balance=current.subtract(executed).subtract(committed); BigDecimal over=balance.signum()<0?balance.negate():BigDecimal.ZERO;
        BigDecimal variance=current.signum()==0?BigDecimal.ZERO:executed.add(committed).subtract(current).multiply(BigDecimal.valueOf(100)).divide(current,2,java.math.RoundingMode.HALF_UP);
        return new ProjectSummary(original,current,executed,paid,executed.subtract(paid),committed,balance,over,variance);
    }

    @Transactional
    public ProjectView close(long accountId,long projectId,String reason,boolean confirm) { return transition(accountId,projectId,"CLOSED",reason,confirm); }
    @Transactional
    public ProjectView reopen(long accountId,long projectId,String reason) { return transition(accountId,projectId,"ACTIVE",reason,true); }
    private ProjectView transition(long accountId,long projectId,String state,String reason,boolean confirm) {
        mutableProject(accountId,projectId); ProjectView p=project(accountId,projectId,true); ProjectSummary s=summaryWithoutAccess(accountId,projectId);
        long open=jdbc.queryForObject("SELECT COUNT(*) FROM project_commitments WHERE account_id=? AND project_id=? AND status IN ('PLANNED','COMMITTED')",Long.class,accountId,projectId);
        if ("CLOSED".equals(state) && (open>0 || s.balanceToCommit().signum()<0) && (!confirm || reason==null || reason.isBlank())) throw new BusinessRuleViolationException("PROJECT_CLOSE_REQUIRES_CONFIRMATION","Closing with open commitments or deviation requires confirmation and justification.");
        jdbc.update("UPDATE projects SET state=?,actual_end_date=CASE WHEN ?='CLOSED' THEN COALESCE(actual_end_date,?) ELSE actual_end_date END,version=version+1,updated_at=NOW(),updated_by=? WHERE account_id=? AND id=?",state,state,ctx.today(),ctx.user().userId(),accountId,projectId);
        ctx.audit("PROJECT_"+state,"PROJECT",projectId,accountId,LiquidityContext.map("reason",reason,"openCommitments",open),Map.of("state",p.state()),Map.of("state",state));
        return project(accountId,projectId,false);
    }
    private ProjectSummary summaryWithoutAccess(long accountId,long projectId) { // called only after a writer lock
        BigDecimal current=jdbc.queryForObject("SELECT COALESCE(SUM(planned_amount),0) FROM project_budget_lines WHERE account_id=? AND project_id=? AND status='ACTIVE'",BigDecimal.class,accountId,projectId);
        BigDecimal executed=jdbc.queryForObject("SELECT COALESCE(SUM(ea.amount),0) FROM project_expense_allocations ea JOIN expenses e ON e.account_id=ea.account_id AND e.id=ea.expense_id WHERE ea.account_id=? AND ea.project_id=? AND ea.status='ACTIVE' AND e.status='ACTIVE'",BigDecimal.class,accountId,projectId);
        BigDecimal committed=jdbc.queryForObject("SELECT COALESCE(SUM(expected_amount),0) FROM project_commitments WHERE account_id=? AND project_id=? AND status IN ('PLANNED','COMMITTED')",BigDecimal.class,accountId,projectId);
        BigDecimal balance=current.subtract(executed).subtract(committed); return new ProjectSummary(BigDecimal.ZERO,current,executed,BigDecimal.ZERO,executed,committed,balance,balance.signum()<0?balance.negate():BigDecimal.ZERO,BigDecimal.ZERO);
    }
}
