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
import java.util.Objects;

/** EF-13 application service. Project records are references and plans; they never post financial events. */
@Service
public class ProjectUseCase {
    private static final String ECONOMIC_COST = "(CASE WHEN e.source_type = 'DEBT_PAYMENT' THEN 0 WHEN e.reconciled_debt_payment_id IS NULL THEN CASE WHEN e.expense_type = 'INSTALLMENT' THEN COALESCE((SELECT d0.total_amount FROM debts d0 WHERE d0.account_id=e.account_id AND d0.origin_expense_id=e.id AND d0.state<>'CANCELLED'),e.amount) ELSE e.amount END WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - COALESCE((SELECT p.amount FROM debt_payments p WHERE p.account_id=e.account_id AND p.id=e.reconciled_debt_payment_id),0) ELSE 0 END)";
    private final JdbcTemplate jdbc;
    private final LiquidityContext ctx;

    public ProjectUseCase(JdbcTemplate jdbc, LiquidityContext ctx) { this.jdbc = jdbc; this.ctx = ctx; }

    public record ProjectView(Long id, String name, String description, String state, String scope, Long ownerParticipantId,
                              LocalDate plannedStartDate, LocalDate plannedEndDate, Long version) {}
    public record ProjectSummary(BigDecimal original, BigDecimal current, BigDecimal executed, BigDecimal paid, BigDecimal pendingPayment,
                          BigDecimal committed, BigDecimal balanceToCommit, BigDecimal overspent, BigDecimal variancePercent,
                          BigDecimal capitalPaid, BigDecimal capitalPending) {}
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
    private boolean replay(String table, long accountId, long projectId, String key, String requestHash) {
        List<String> hashes = jdbc.query("SELECT request_hash FROM " + table + " WHERE account_id=? AND project_id=? AND idempotency_key=?", (rs,n) -> rs.getString(1), accountId, projectId, key);
        if (hashes.isEmpty()) return false;
        if (!requestHash.equals(hashes.get(0))) throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotency key was already used with different content.");
        return true;
    }
    private void checkProjectAccount(long accountId, Long id) { project(accountId,id,false); }

    @Transactional
    public ProjectView create(long accountId, CreateProject c) {
        AccountAccess access = writeAccess(accountId);
        ctx.lockAccountShared(accountId);
        String k = key(c.idempotencyKey()); lockKey(accountId,"PROJECT",k);
        var existing = jdbc.query("SELECT id,name,description,state,scope,owner_participant_id,planned_start_date,planned_end_date,version,request_hash FROM projects WHERE account_id=? AND idempotency_key=?",
                (rs,n) -> new Object[]{new ProjectView(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getObject(6,Long.class),rs.getObject(7,LocalDate.class),rs.getObject(8,LocalDate.class),rs.getLong(9)),rs.getString(10)},accountId,k);
        if (!existing.isEmpty()) { String scope = c.scope()==null ? "FAMILY" : c.scope(); Long owner = c.ownerParticipantId(); if ("INDIVIDUAL".equals(scope) && owner == null) owner = (long) access.membership().participantId(); if (!existing.get(0)[1].equals(hash(c.name(),c.description(),scope,owner,c.plannedStartDate(),c.plannedEndDate()))) throw new ConflictException("IDEMPOTENCY_KEY_REUSED","The idempotency key was already used with different content."); return (ProjectView) existing.get(0)[0]; }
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
        String select = "SELECT id,name,description,state,scope,owner_participant_id,planned_start_date,planned_end_date,version FROM projects WHERE account_id=?";
        String order = " ORDER BY id";
        var mapper = (org.springframework.jdbc.core.RowMapper<ProjectView>) (rs,n) -> new ProjectView(
                rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),
                rs.getObject(6,Long.class),rs.getObject(7,LocalDate.class),rs.getObject(8,LocalDate.class),rs.getLong(9));
        if (state == null) return jdbc.query(select + order, mapper, accountId);
        return jdbc.query(select + " AND state=?" + order, mapper, accountId, state);
    }

    public ProjectDetail get(long accountId,long projectId) { ctx.reader(accountId); return new ProjectDetail(project(accountId,projectId,false), summary(accountId,projectId)); }

    public List<Map<String,Object>> stages(long accountId,long projectId) { ctx.reader(accountId); checkProjectAccount(accountId,projectId); return jdbc.queryForList("SELECT id,name,sequence_number,state,planned_start_date,planned_end_date,actual_start_date,actual_end_date,version FROM project_stages WHERE account_id=? AND project_id=? ORDER BY sequence_number,id",accountId,projectId); }
    public List<Map<String,Object>> budgetLines(long accountId,long projectId) { ctx.reader(accountId); checkProjectAccount(accountId,projectId); return jdbc.queryForList("SELECT id,stage_id,category_id,name,line_type,planned_amount,status,reason FROM project_budget_lines WHERE account_id=? AND project_id=? ORDER BY id",accountId,projectId); }
    public List<Map<String,Object>> budgetRevisions(long accountId,long projectId,long lineId) { ctx.reader(accountId); checkProjectAccount(accountId,projectId); return jdbc.queryForList("SELECT id,budget_line_id,revision_type,previous_amount,new_amount,reason,idempotency_key,created_at,created_by FROM project_budget_revisions WHERE account_id=? AND project_id=? AND budget_line_id=? ORDER BY id",accountId,projectId,lineId); }
    public List<Map<String,Object>> allocations(long accountId,long projectId) { ctx.reader(accountId); checkProjectAccount(accountId,projectId); return jdbc.queryForList("SELECT id,stage_id,budget_line_id,expense_id,amount,status,reason,replaces_allocation_id,created_at FROM project_expense_allocations WHERE account_id=? AND project_id=? ORDER BY id",accountId,projectId); }
    public List<Map<String,Object>> commitments(long accountId,long projectId) { ctx.reader(accountId); checkProjectAccount(accountId,projectId); return jdbc.queryForList("SELECT c.id,c.stage_id,c.budget_line_id,c.description,c.expected_amount,c.realized_amount,(c.expected_amount-c.realized_amount) AS pending_amount,c.expected_date,c.status,c.expense_id,c.reason,c.created_at,(SELECT ca.id FROM project_commitment_allocations ca WHERE ca.account_id=c.account_id AND ca.commitment_id=c.id AND ca.reversed_at IS NULL ORDER BY ca.id DESC LIMIT 1) AS commitment_allocation_id FROM project_commitments c WHERE c.account_id=? AND c.project_id=? ORDER BY c.id",accountId,projectId); }
    public List<Map<String,Object>> financing(long accountId,long projectId) { ctx.reader(accountId); checkProjectAccount(accountId,projectId); return jdbc.queryForList("SELECT id,source_kind,fund_id,debt_id,planned_amount,status,created_at FROM project_financing_plans WHERE account_id=? AND project_id=? ORDER BY id",accountId,projectId); }
    public List<Map<String,Object>> assets(long accountId,long projectId) { ctx.reader(accountId); checkProjectAccount(accountId,projectId); return jdbc.queryForList("SELECT id,stage_id,asset_id,role,status,reason,created_at FROM project_asset_links WHERE account_id=? AND project_id=? ORDER BY id",accountId,projectId); }
    public List<Map<String,Object>> deviations(long accountId,long projectId) { ctx.reader(accountId); checkProjectAccount(accountId,projectId); return jdbc.queryForList("SELECT COALESCE(stage_id,0) AS stage_id,COALESCE(budget_line_id,0) AS budget_line_id,COALESCE(SUM(planned_amount),0) AS planned,COALESCE(SUM(executed),0) AS executed,COALESCE(SUM(committed),0) AS committed,COALESCE(SUM(planned_amount-executed-committed),0) AS balance_to_commit FROM (SELECT pl.stage_id,pl.id AS budget_line_id,pl.planned_amount,COALESCE((SELECT SUM(ea.amount) FROM project_expense_allocations ea JOIN expenses e ON e.account_id=ea.account_id AND e.id=ea.expense_id WHERE ea.account_id=pl.account_id AND ea.budget_line_id=pl.id AND ea.status='ACTIVE' AND e.status='ACTIVE' AND e.source_type<>'DEBT_PAYMENT'),0) AS executed,COALESCE((SELECT SUM(c.expected_amount-c.realized_amount) FROM project_commitments c WHERE c.account_id=pl.account_id AND c.project_id=pl.project_id AND c.budget_line_id=pl.id AND c.status IN ('PLANNED','COMMITTED')),0) AS committed FROM project_budget_lines pl WHERE pl.account_id=? AND pl.project_id=? AND pl.status='ACTIVE') x GROUP BY stage_id,budget_line_id ORDER BY stage_id,budget_line_id",accountId,projectId); }

    private void mutableProject(long accountId,long projectId) {
        AccountAccess access=writeAccess(accountId); ctx.lockAccountShared(accountId); ProjectView p=project(accountId,projectId,true); requireAdminOrOwner(access,p.ownerParticipantId());
        if ("ARCHIVED".equals(p.state())) throw new BusinessRuleViolationException("PROJECT_RECORD_NOT_ACTIVE","Archived projects are read-only.");
    }

    @Transactional
    public void addBudgetLine(long accountId,long projectId,BudgetLine b) {
        mutableProject(accountId,projectId); String k=key(b.idempotencyKey()); lockKey(accountId,"BUDGET_LINE:"+projectId,k);
        BigDecimal amount=LiquidityContext.scale2(b.plannedAmount(),"PROJECT_BUDGET_LINE_INVALID","plannedAmount must have at most two decimals.");
        if (replay("project_budget_lines",accountId,projectId,k,hash(b.name(),amount,b.stageId(),b.categoryId(),b.lineType(),b.reason()))) return;
        if (b.stageId()!=null && jdbc.queryForObject("SELECT COUNT(*) FROM project_stages WHERE account_id=? AND project_id=? AND id=? AND state<>'CANCELLED'",Long.class,accountId,projectId,b.stageId())==0) throw new NotFoundException("PROJECT_STAGE_NOT_FOUND","Stage was not found in this project.");
        Long id=jdbc.queryForObject("INSERT INTO project_budget_lines(account_id,project_id,stage_id,category_id,name,line_type,planned_amount,reason,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?,?,?) RETURNING id",Long.class,
                accountId,projectId,b.stageId(),b.categoryId(),b.name(),b.lineType()==null?"DIRECT":b.lineType(),amount,b.reason(),k,hash(b.name(),amount,b.stageId(),b.categoryId(),b.lineType(),b.reason()),ctx.user().userId());
        jdbc.update("INSERT INTO project_budget_revisions(account_id,project_id,budget_line_id,revision_type,previous_amount,new_amount,reason,idempotency_key,created_by) VALUES(?,?,?,?,?,?,?,?,?)",accountId,projectId,id,"INITIAL",null,amount,b.reason()==null?"initial budget":b.reason(),k,ctx.user().userId());
        ctx.audit("PROJECT_BUDGET_LINE_CREATED","PROJECT",projectId,accountId,Map.of("budgetLineId",id),null,Map.of("amount",amount.toString()));
    }

    @Transactional
    public void addStage(long accountId, long projectId, Stage s) {
        mutableProject(accountId, projectId); String k=key(s.idempotencyKey()); lockKey(accountId,"STAGE:"+projectId,k);
        if (replay("project_stages",accountId,projectId,k,hash(s.name(),s.sequenceNumber(),s.plannedStartDate(),s.plannedEndDate()))) return;
        if (s.sequenceNumber() < 1) throw new BusinessRuleViolationException("PROJECT_STAGE_INVALID","sequenceNumber must be positive.");
        jdbc.update("INSERT INTO project_stages(account_id,project_id,name,sequence_number,planned_start_date,planned_end_date,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?)",accountId,projectId,s.name(),s.sequenceNumber(),s.plannedStartDate(),s.plannedEndDate(),k,hash(s.name(),s.sequenceNumber(),s.plannedStartDate(),s.plannedEndDate()),ctx.user().userId());
    }

    private void validateProjectStageLine(long accountId, long projectId, Long stageId, Long lineId) {
        if (stageId != null && jdbc.queryForObject("SELECT COUNT(*) FROM project_stages WHERE account_id=? AND project_id=? AND id=? AND state<>'CANCELLED'",Long.class,accountId,projectId,stageId)==0)
            throw new NotFoundException("PROJECT_STAGE_NOT_FOUND","Stage was not found in this project.");
        if (lineId != null && jdbc.queryForObject("SELECT COUNT(*) FROM project_budget_lines WHERE account_id=? AND project_id=? AND id=? AND status='ACTIVE'",Long.class,accountId,projectId,lineId)==0)
            throw new NotFoundException("PROJECT_BUDGET_LINE_INVALID","Budget line was not found in this project.");
    }

    @Transactional
    public void reviseBudgetLine(long accountId, long projectId, long lineId, BigDecimal plannedAmount, String reason, String idempotencyKey) {
        mutableProject(accountId,projectId); String k=key(idempotencyKey); lockKey(accountId,"BUDGET_REVISION:"+lineId,k);
        BigDecimal amount=LiquidityContext.scale2(plannedAmount,"PROJECT_BUDGET_LINE_INVALID","plannedAmount must have at most two decimals."); String rh=hash(lineId,amount,reason);
        if (replay("project_budget_revisions",accountId,projectId,k,rh)) return;
        Object[] line=jdbc.query("SELECT planned_amount,status FROM project_budget_lines WHERE account_id=? AND project_id=? AND id=? FOR UPDATE",(rs,n)->new Object[]{rs.getBigDecimal(1),rs.getString(2)},accountId,projectId,lineId).stream().findFirst().orElseThrow(()->new NotFoundException("PROJECT_BUDGET_LINE_INVALID","Budget line was not found in this project."));
        if (!"ACTIVE".equals(line[1])) throw new BusinessRuleViolationException("PROJECT_BUDGET_LINE_INVALID","Cancelled budget lines cannot be revised.");
        jdbc.update("UPDATE project_budget_lines SET planned_amount=?,reason=? WHERE account_id=? AND project_id=? AND id=?",amount,reason,accountId,projectId,lineId);
        String type=amount.compareTo((BigDecimal)line[0])>0?"INCREASE":amount.compareTo((BigDecimal)line[0])<0?"DECREASE":"REALLOCATION";
        jdbc.update("INSERT INTO project_budget_revisions(account_id,project_id,budget_line_id,revision_type,previous_amount,new_amount,reason,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?,?)",accountId,projectId,lineId,type,line[0],amount,reason,k,rh,ctx.user().userId());
        ctx.audit("PROJECT_BUDGET_REVISED","PROJECT",projectId,accountId,Map.of("budgetLineId",lineId,"reason",reason==null?"":reason),Map.of("amount",line[0].toString()),Map.of("amount",amount.toString()));
    }

    @Transactional
    public void allocate(long accountId,long projectId,Allocation a) {
        mutableProject(accountId,projectId); String k=key(a.idempotencyKey()); lockKey(accountId,"ALLOCATION:"+projectId,k);
        BigDecimal amount=LiquidityContext.scale2(a.amount(),"PROJECT_EXPENSE_ALLOCATION_INVALID","amount must have at most two decimals.");
        if (replay("project_expense_allocations",accountId,projectId,k,hash(a.expenseId(),amount,a.stageId(),a.budgetLineId(),a.reason()))) return;
        var expense=jdbc.query("SELECT e.id,e.status,"+ECONOMIC_COST+" AS economic_cost FROM expenses e WHERE e.account_id=? AND e.id=? FOR UPDATE",(rs,n)->new Object[]{rs.getString(2),rs.getBigDecimal(3)},accountId,a.expenseId()).stream().findFirst().orElseThrow(()->new NotFoundException("PROJECT_EXPENSE_NOT_FOUND","Expense was not found."));
        if (!"ACTIVE".equals(expense[0])) throw new BusinessRuleViolationException("PROJECT_EXPENSE_REFERENCE_UNAVAILABLE","Only active expenses may be allocated.");
        if (a.budgetLineId()!=null && jdbc.queryForObject("SELECT COUNT(*) FROM project_budget_lines WHERE account_id=? AND project_id=? AND id=? AND status='ACTIVE'",Long.class,accountId,projectId,a.budgetLineId())==0) throw new NotFoundException("PROJECT_BUDGET_LINE_INVALID","Budget line was not found in this project.");
        BigDecimal used=jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM project_expense_allocations WHERE account_id=? AND expense_id=? AND status='ACTIVE'",BigDecimal.class,accountId,a.expenseId());
        if (used.add(amount).compareTo((BigDecimal)expense[1])>0) throw new ConflictException("PROJECT_EXPENSE_ALLOCATION_EXCEEDS_RECORD","Active allocations exceed the expense economic cost.");
        validateProjectStageLine(accountId,projectId,a.stageId(),a.budgetLineId());
        jdbc.update("INSERT INTO project_expense_allocations(account_id,project_id,stage_id,budget_line_id,expense_id,amount,reason,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?,?)",accountId,projectId,a.stageId(),a.budgetLineId(),a.expenseId(),amount,a.reason(),k,hash(a.expenseId(),amount,a.stageId(),a.budgetLineId(),a.reason()),ctx.user().userId());
        ctx.audit("PROJECT_EXPENSE_ALLOCATED","PROJECT",projectId,accountId,Map.of("expenseId",a.expenseId(),"amount",amount.toString()),null,null);
    }

    @Transactional
    public void cancelAllocation(long accountId,long projectId,long allocationId,String reason) {
        mutableProject(accountId,projectId);
        Object[] row=jdbc.query("SELECT amount,status FROM project_expense_allocations WHERE account_id=? AND project_id=? AND id=? FOR UPDATE",(rs,n)->new Object[]{rs.getBigDecimal(1),rs.getString(2)},accountId,projectId,allocationId).stream().findFirst().orElseThrow(()->new NotFoundException("PROJECT_ALLOCATION_NOT_FOUND","Allocation was not found."));
        if (!"ACTIVE".equals(row[1])) return;
        assertNotLinkedToActiveCommitment(accountId, projectId, allocationId);
        jdbc.update("UPDATE project_expense_allocations SET status='CANCELLED',reason=? WHERE account_id=? AND project_id=? AND id=?",reason,accountId,projectId,allocationId);
        ctx.audit("PROJECT_EXPENSE_ALLOCATION_CANCELLED","PROJECT",projectId,accountId,Map.of("allocationId",allocationId,"reason",reason),Map.of("amount",row[0].toString()),null);
    }

    @Transactional
    public void replaceAllocation(long accountId,long projectId,long allocationId,Allocation replacement) {
        mutableProject(accountId,projectId); String k=key(replacement.idempotencyKey()); lockKey(accountId,"ALLOCATION_REPLACE:"+allocationId,k);
        Object[] old=jdbc.query("SELECT expense_id,amount,status FROM project_expense_allocations WHERE account_id=? AND project_id=? AND id=? FOR UPDATE",(rs,n)->new Object[]{rs.getLong(1),rs.getBigDecimal(2),rs.getString(3)},accountId,projectId,allocationId).stream().findFirst().orElseThrow(()->new NotFoundException("PROJECT_ALLOCATION_NOT_FOUND","Allocation was not found."));
        if (!"ACTIVE".equals(old[2])) throw new ConflictException("PROJECT_ALLOCATION_INVALID","Only active allocations can be replaced.");
        assertNotLinkedToActiveCommitment(accountId, projectId, allocationId);
        if (!Objects.equals(replacement.expenseId(), (Long)old[0])) throw new BusinessRuleViolationException("PROJECT_ALLOCATION_REPLACEMENT_INVALID","Replacement must keep the original expense.");
        BigDecimal amount=LiquidityContext.scale2(replacement.amount(),"PROJECT_EXPENSE_ALLOCATION_INVALID","amount must have at most two decimals.");
        var expense=jdbc.query("SELECT e.status,"+ECONOMIC_COST+" FROM expenses e WHERE e.account_id=? AND e.id=? FOR UPDATE",(rs,n)->new Object[]{rs.getString(1),rs.getBigDecimal(2)},accountId,replacement.expenseId()).stream().findFirst().orElseThrow(()->new NotFoundException("PROJECT_EXPENSE_NOT_FOUND","Expense was not found."));
        BigDecimal used=jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM project_expense_allocations WHERE account_id=? AND expense_id=? AND status='ACTIVE' AND id<>?",BigDecimal.class,accountId,replacement.expenseId(),allocationId);
        if (used.add(amount).compareTo((BigDecimal)expense[1])>0) throw new ConflictException("PROJECT_EXPENSE_ALLOCATION_EXCEEDS_RECORD","Active allocations exceed the expense economic cost.");
        validateProjectStageLine(accountId,projectId,replacement.stageId(),replacement.budgetLineId());
        String rh=hash(replacement.expenseId(),amount,replacement.stageId(),replacement.budgetLineId(),replacement.reason());
        Long newId=jdbc.queryForObject("INSERT INTO project_expense_allocations(account_id,project_id,stage_id,budget_line_id,expense_id,amount,status,reason,replaces_allocation_id,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,'ACTIVE',?,?,?,?,?) RETURNING id",Long.class,accountId,projectId,replacement.stageId(),replacement.budgetLineId(),replacement.expenseId(),amount,replacement.reason(),allocationId,k,rh,ctx.user().userId());
        jdbc.update("UPDATE project_expense_allocations SET status='CANCELLED',reason=? WHERE account_id=? AND project_id=? AND id=?",replacement.reason(),accountId,projectId,allocationId);
        ctx.audit("PROJECT_EXPENSE_ALLOCATION_REPLACED","PROJECT",projectId,accountId,Map.of("oldAllocationId",allocationId,"newAllocationId",newId),Map.of("amount",old[1].toString()),Map.of("amount",amount.toString()));
    }

    private void assertNotLinkedToActiveCommitment(long accountId, long projectId, long allocationId) {
        if (jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM project_commitment_allocations ca WHERE ca.account_id=? AND ca.project_id=? AND ca.expense_allocation_id=? AND ca.reversed_at IS NULL)", Boolean.class, accountId, projectId, allocationId))
            throw new ConflictException("PROJECT_COMMITMENT_ALLOCATION_REQUIRES_REVERSAL", "Reverse the commitment realization before cancelling or replacing its expense association.");
    }

    @Transactional
    public void addCommitment(long accountId,long projectId,Commitment c) {
        mutableProject(accountId,projectId); String k=key(c.idempotencyKey()); lockKey(accountId,"COMMITMENT:"+projectId,k);
        BigDecimal expected=LiquidityContext.scale2(c.expectedAmount(),"PROJECT_COMMITMENT_INVALID","expectedAmount must have at most two decimals.");
        String requestHash=hash(c.description(),expected,c.expectedDate(),c.stageId(),c.budgetLineId());
        if (replay("project_commitments",accountId,projectId,k,requestHash))return;
        validateProjectStageLine(accountId,projectId,c.stageId(),c.budgetLineId());
        jdbc.update("INSERT INTO project_commitments(account_id,project_id,stage_id,budget_line_id,description,expected_amount,expected_date,status,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?,?,?)",accountId,projectId,c.stageId(),c.budgetLineId(),c.description(),expected,c.expectedDate(),"COMMITTED",k,requestHash,ctx.user().userId());
    }

    @Transactional
    public void adjustFinancing(long accountId,long projectId,long planId,BigDecimal newAmount,String reason,String idempotencyKey) {
        mutableProject(accountId,projectId); String k=key(idempotencyKey); BigDecimal amount=LiquidityContext.scale2(newAmount,"PROJECT_FINANCING_SOURCE_INVALID","plannedAmount must have at most two decimals."); String rh=hash(planId,amount,reason);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM project_financing_operations WHERE account_id=? AND project_id=? AND idempotency_key=? AND request_hash=?",Long.class,accountId,projectId,k,rh)>0) return;
        Object[] plan=jdbc.query("SELECT fund_id,planned_amount,status FROM project_financing_plans WHERE account_id=? AND project_id=? AND id=? FOR UPDATE",(rs,n)->new Object[]{rs.getObject(1,Long.class),rs.getBigDecimal(2),rs.getString(3)},accountId,projectId,planId).stream().findFirst().orElseThrow(()->new NotFoundException("PROJECT_FINANCING_PLAN_NOT_FOUND","Financing plan was not found."));
        if (!"ACTIVE".equals(plan[2]) || amount.compareTo((BigDecimal)plan[1])>0) throw new ConflictException("PROJECT_FINANCING_REDUCTION_INVALID","Only reductions of active financing plans are allowed.");
        if (plan[0]!=null) { jdbc.query("SELECT id FROM funds WHERE account_id=? AND id=? FOR UPDATE",rs->{},accountId,plan[0]); BigDecimal other=jdbc.queryForObject("SELECT COALESCE(SUM(planned_amount),0) FROM project_financing_plans WHERE account_id=? AND fund_id=? AND status='ACTIVE' AND id<>?",BigDecimal.class,accountId,plan[0],planId); BigDecimal balance=jdbc.queryForObject("SELECT COALESCE(SUM(CASE WHEN movement_type IN ('OPENING_BALANCE','CONTRIBUTION') THEN amount ELSE -amount END),0) FROM fund_movements WHERE account_id=? AND fund_id=? AND status='ACTIVE'",BigDecimal.class,accountId,plan[0]); if (other.add(amount).compareTo(balance)>0) throw new ConflictException("PROJECT_FUND_RESERVATION_EXCEEDS_BALANCE","Shared fund reservations exceed the fund balance."); }
        jdbc.update("INSERT INTO project_financing_operations(account_id,project_id,financing_plan_id,operation_type,new_planned_amount,reason,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?)",accountId,projectId,planId,amount.signum()==0?"RELEASE":"REDUCE",amount,reason,k,rh,ctx.user().userId());
        jdbc.update("UPDATE project_financing_plans SET planned_amount=?,status=? WHERE account_id=? AND project_id=? AND id=?",amount.signum()==0?plan[1]:amount,amount.signum()==0?"CANCELLED":"ACTIVE",accountId,projectId,planId);
        ctx.audit("PROJECT_FINANCING_"+(amount.signum()==0?"RELEASED":"REDUCED"),"PROJECT",projectId,accountId,Map.of("financingPlanId",planId,"reason",reason),Map.of("amount",plan[1].toString()),Map.of("amount",amount.toString()));
    }

    @Transactional
    public void realize(long accountId,long projectId,long commitmentId,long expenseId, BigDecimal amount, String idempotencyKey) {
        mutableProject(accountId,projectId); String k=key(idempotencyKey); lockKey(accountId,"COMMITMENT_REALIZE:"+commitmentId,k); BigDecimal realized=LiquidityContext.scale2(amount,"PROJECT_COMMITMENT_INVALID","amount must have at most two decimals."); String rh=hash(commitmentId,expenseId,realized);
        if (replay("project_commitment_allocations",accountId,projectId,k,rh)) return;
        var commitment=jdbc.query("SELECT expected_amount,realized_amount,status,stage_id,budget_line_id FROM project_commitments WHERE account_id=? AND project_id=? AND id=? FOR UPDATE",(rs,n)->new Object[]{rs.getBigDecimal(1),rs.getBigDecimal(2),rs.getString(3),rs.getObject(4,Long.class),rs.getObject(5,Long.class)},accountId,projectId,commitmentId).stream().findFirst().orElseThrow(()->new NotFoundException("PROJECT_COMMITMENT_NOT_FOUND","Commitment was not found."));
        if ("CANCELLED".equals(commitment[2]) || "REALIZED".equals(commitment[2])) throw new ConflictException("PROJECT_COMMITMENT_INVALID","Commitment has no pending balance.");
        BigDecimal pending=((BigDecimal)commitment[0]).subtract((BigDecimal)commitment[1]); if (realized.compareTo(pending)>0) throw new ConflictException("PROJECT_COMMITMENT_EXCEEDS_BALANCE","Realization exceeds the commitment pending balance.");
        var expense=jdbc.query("SELECT e.status,"+ECONOMIC_COST+" FROM expenses e WHERE e.account_id=? AND e.id=? FOR UPDATE",(rs,n)->new Object[]{rs.getString(1),rs.getBigDecimal(2)},accountId,expenseId).stream().findFirst().orElseThrow(()->new NotFoundException("PROJECT_EXPENSE_NOT_FOUND","Expense was not found."));
        if (!"ACTIVE".equals(expense[0])) throw new BusinessRuleViolationException("PROJECT_EXPENSE_REFERENCE_UNAVAILABLE","Only active expenses may be allocated.");
        BigDecimal used=jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM project_expense_allocations WHERE account_id=? AND expense_id=? AND status='ACTIVE'",BigDecimal.class,accountId,expenseId);
        if (used.add(realized).compareTo((BigDecimal)expense[1])>0) throw new ConflictException("PROJECT_EXPENSE_ALLOCATION_EXCEEDS_RECORD","Active allocations exceed the expense economic cost.");
        validateProjectStageLine(accountId,projectId,(Long)commitment[3],(Long)commitment[4]);
        Long allocationId=jdbc.queryForObject("INSERT INTO project_expense_allocations(account_id,project_id,stage_id,budget_line_id,expense_id,amount,reason,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?,?) RETURNING id",Long.class,accountId,projectId,commitment[3],commitment[4],expenseId,realized,"commitment-realization",k,rh,ctx.user().userId());
        jdbc.update("INSERT INTO project_commitment_allocations(account_id,project_id,commitment_id,expense_id,expense_allocation_id,amount,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?)",accountId,projectId,commitmentId,expenseId,allocationId,realized,k,rh,ctx.user().userId());
        BigDecimal newRealized=((BigDecimal)commitment[1]).add(realized); jdbc.update("UPDATE project_commitments SET realized_amount=?,status=?,expense_id=?,updated_at=NOW() WHERE account_id=? AND project_id=? AND id=?",newRealized,newRealized.compareTo((BigDecimal)commitment[0])==0?"REALIZED":"COMMITTED",expenseId,accountId,projectId,commitmentId);
        ctx.audit("PROJECT_COMMITMENT_REALIZED","PROJECT",projectId,accountId,Map.of("commitmentId",commitmentId,"expenseId",expenseId,"amount",realized.toString()),null,null);
    }

    @Transactional
    public void reverseRealization(long accountId, long projectId, long commitmentAllocationId, String reason, String idempotencyKey) {
        mutableProject(accountId, projectId);
        String k = key(idempotencyKey);
        lockKey(accountId, "COMMITMENT_REVERSAL:" + commitmentAllocationId, k);
        String requestHash = hash(commitmentAllocationId, reason);
        List<Object[]> replay = jdbc.query("SELECT reversed_at,reversal_request_hash FROM project_commitment_allocations WHERE account_id=? AND project_id=? AND reversal_idempotency_key=?", (rs,n) -> new Object[]{rs.getObject(1),rs.getString(2)}, accountId, projectId, k);
        if (!replay.isEmpty()) {
            if (!requestHash.equals(replay.get(0)[1])) throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotency key was already used with different content.");
            return;
        }
        Object[] link = jdbc.query("SELECT commitment_id,expense_id,expense_allocation_id,amount,reversed_at FROM project_commitment_allocations WHERE account_id=? AND project_id=? AND id=? FOR UPDATE", (rs,n) -> new Object[]{rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getBigDecimal(4),rs.getObject(5)}, accountId, projectId, commitmentAllocationId).stream().findFirst().orElseThrow(() -> new NotFoundException("PROJECT_COMMITMENT_ALLOCATION_NOT_FOUND", "Commitment realization was not found."));
        if (link[4] != null) throw new ConflictException("PROJECT_COMMITMENT_ALLOCATION_ALREADY_REVERSED", "The commitment realization was already reversed.");
        Object[] commitment = jdbc.query("SELECT realized_amount,expected_amount,status FROM project_commitments WHERE account_id=? AND project_id=? AND id=? FOR UPDATE", (rs,n) -> new Object[]{rs.getBigDecimal(1),rs.getBigDecimal(2),rs.getString(3)}, accountId, projectId, link[0]).stream().findFirst().orElseThrow(() -> new NotFoundException("PROJECT_COMMITMENT_NOT_FOUND", "Commitment was not found."));
        BigDecimal newRealized = ((BigDecimal) commitment[0]).subtract((BigDecimal) link[3]);
        if (newRealized.signum() < 0) throw new ConflictException("PROJECT_COMMITMENT_INVALID", "The commitment realized amount is inconsistent with its allocation history.");
        jdbc.update("UPDATE project_expense_allocations SET status='CANCELLED',reason=? WHERE account_id=? AND project_id=? AND id=? AND status='ACTIVE'", reason, accountId, projectId, link[2]);
        jdbc.update("UPDATE project_commitment_allocations SET reversed_at=NOW(),reversal_reason=?,reversal_idempotency_key=?,reversal_request_hash=? WHERE account_id=? AND project_id=? AND id=?", reason, k, requestHash, accountId, projectId, commitmentAllocationId);
        jdbc.update("UPDATE project_commitments SET realized_amount=?,status='COMMITTED',updated_at=NOW() WHERE account_id=? AND project_id=? AND id=?", newRealized, accountId, projectId, link[0]);
        ctx.audit("PROJECT_COMMITMENT_REALIZATION_REVERSED", "PROJECT", projectId, accountId, Map.of("commitmentId", link[0], "commitmentAllocationId", commitmentAllocationId, "reason", reason), Map.of("realizedAmount", commitment[0].toString()), Map.of("realizedAmount", newRealized.toString()));
    }

    @Transactional
    public void addFinancing(long accountId,long projectId,Financing f) {
        mutableProject(accountId,projectId); String k=key(f.idempotencyKey()); lockKey(accountId,"FINANCING:"+projectId,k);
        BigDecimal planned=LiquidityContext.scale2(f.plannedAmount(),"PROJECT_FINANCING_SOURCE_INVALID","plannedAmount must have at most two decimals."); String rh=hash(f.sourceKind(),f.fundId(),f.debtId(),planned);
        if (replay("project_financing_plans",accountId,projectId,k,rh))return;
        if ("FUND".equals(f.sourceKind()) && jdbc.queryForObject("SELECT COUNT(*) FROM funds WHERE account_id=? AND id=? AND state='ACTIVE'",Long.class,accountId,f.fundId())==0) throw new NotFoundException("PROJECT_FUND_NOT_FOUND","Active fund was not found.");
        if ("DEBT".equals(f.sourceKind()) && jdbc.queryForObject("SELECT COUNT(*) FROM debts WHERE account_id=? AND id=? AND state='ACTIVE'",Long.class,accountId,f.debtId())==0) throw new NotFoundException("PROJECT_DEBT_NOT_FOUND","Active debt was not found.");
        if (!"OWN_FUNDS".equals(f.sourceKind()) && !"FUND".equals(f.sourceKind()) && !"DEBT".equals(f.sourceKind())) throw new BusinessRuleViolationException("PROJECT_FINANCING_SOURCE_INVALID","sourceKind must be OWN_FUNDS, FUND or DEBT.");
        if ("FUND".equals(f.sourceKind())) { jdbc.query("SELECT id FROM funds WHERE account_id=? AND id=? AND state='ACTIVE' FOR UPDATE",rs->{},accountId,f.fundId()); BigDecimal reserved=jdbc.queryForObject("SELECT COALESCE(SUM(planned_amount),0) FROM project_financing_plans WHERE account_id=? AND fund_id=? AND status='ACTIVE'",BigDecimal.class,accountId,f.fundId()); BigDecimal balance=jdbc.queryForObject("SELECT COALESCE(SUM(CASE WHEN movement_type IN ('OPENING_BALANCE','CONTRIBUTION') THEN amount ELSE -amount END),0) FROM fund_movements WHERE account_id=? AND fund_id=? AND status='ACTIVE'",BigDecimal.class,accountId,f.fundId()); if (reserved.add(planned).compareTo(balance)>0) throw new ConflictException("PROJECT_FUND_RESERVATION_EXCEEDS_BALANCE","Shared fund reservations exceed the fund balance."); }
        jdbc.update("INSERT INTO project_financing_plans(account_id,project_id,source_kind,fund_id,debt_id,planned_amount,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?)",accountId,projectId,f.sourceKind(),f.fundId(),f.debtId(),planned,k,rh,ctx.user().userId());
    }

    @Transactional
    public void linkAsset(long accountId,long projectId,AssetLink a) {
        mutableProject(accountId,projectId); String k=key(a.idempotencyKey()); lockKey(accountId,"ASSET_LINK:"+projectId,k);
        String rh=hash(a.assetId(),a.role(),a.stageId(),a.reason()); if (replay("project_asset_links",accountId,projectId,k,rh))return;
        if (a.stageId()!=null && jdbc.queryForObject("SELECT COUNT(*) FROM project_stages WHERE account_id=? AND project_id=? AND id=? AND state<>'CANCELLED'",Long.class,accountId,projectId,a.stageId())==0) throw new NotFoundException("PROJECT_STAGE_NOT_FOUND","Stage was not found in this project.");
        if (jdbc.queryForObject("SELECT COUNT(*) FROM assets WHERE account_id=? AND id=? AND state='ACTIVE'",Long.class,accountId,a.assetId())==0) throw new NotFoundException("PROJECT_ASSET_NOT_FOUND","Active asset was not found.");
        jdbc.update("INSERT INTO project_asset_links(account_id,project_id,stage_id,asset_id,role,reason,idempotency_key,request_hash,created_by) VALUES(?,?,?,?,?,?,?,?,?)",accountId,projectId,a.stageId(),a.assetId(),a.role(),a.reason(),k,rh,ctx.user().userId());
    }

    public ProjectSummary summary(long accountId,long projectId) {
        ctx.reader(accountId); checkProjectAccount(accountId,projectId);
        BigDecimal current=jdbc.queryForObject("SELECT COALESCE(SUM(planned_amount),0) FROM project_budget_lines WHERE account_id=? AND project_id=? AND status='ACTIVE'",BigDecimal.class,accountId,projectId);
        BigDecimal original=jdbc.queryForObject("SELECT COALESCE(SUM(new_amount),0) FROM project_budget_revisions r WHERE r.account_id=? AND r.project_id=? AND r.revision_type='INITIAL'",BigDecimal.class,accountId,projectId);
        String assigned="FROM project_expense_allocations ea JOIN expenses e ON e.account_id=ea.account_id AND e.id=ea.expense_id LEFT JOIN debts d ON d.account_id=e.account_id AND d.origin_expense_id=e.id AND d.state<>'CANCELLED' WHERE ea.account_id=? AND ea.project_id=? AND ea.status='ACTIVE' AND e.status='ACTIVE' AND e.source_type <> 'DEBT_PAYMENT'";
        BigDecimal executed=jdbc.queryForObject("SELECT COALESCE(SUM(ea.amount),0) "+assigned,BigDecimal.class,accountId,projectId);
        BigDecimal committed=jdbc.queryForObject("SELECT COALESCE(SUM(expected_amount-realized_amount),0) FROM project_commitments WHERE account_id=? AND project_id=? AND status IN ('PLANNED','COMMITTED')",BigDecimal.class,accountId,projectId);
        BigDecimal balance=current.subtract(executed).subtract(committed); BigDecimal over=balance.signum()<0?balance.negate():BigDecimal.ZERO;
        BigDecimal variance=current.signum()==0?BigDecimal.ZERO:executed.add(committed).subtract(current).multiply(BigDecimal.valueOf(100)).divide(current,2,java.math.RoundingMode.HALF_UP);
        BigDecimal capitalPaid=jdbc.queryForObject("SELECT COALESCE(SUM(CASE WHEN e.expense_type='INSTALLMENT' THEN ea.amount * (d.total_amount-d.remaining_amount)/NULLIF(d.total_amount,0) ELSE CASE WHEN e.payment_state='PAID' THEN ea.amount ELSE 0 END END),0) "+assigned,BigDecimal.class,accountId,projectId);
        BigDecimal capitalPending=jdbc.queryForObject("SELECT COALESCE(SUM(CASE WHEN e.expense_type='INSTALLMENT' THEN ea.amount * d.remaining_amount/NULLIF(d.total_amount,0) ELSE 0 END),0) "+assigned,BigDecimal.class,accountId,projectId);
        return new ProjectSummary(original,current,executed,capitalPaid,executed.subtract(capitalPaid),committed,balance,over,variance,capitalPaid,capitalPending);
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
        BigDecimal executed=jdbc.queryForObject("SELECT COALESCE(SUM(ea.amount),0) FROM project_expense_allocations ea JOIN expenses e ON e.account_id=ea.account_id AND e.id=ea.expense_id WHERE ea.account_id=? AND ea.project_id=? AND ea.status='ACTIVE' AND e.status='ACTIVE' AND e.source_type <> 'DEBT_PAYMENT'",BigDecimal.class,accountId,projectId);
        BigDecimal committed=jdbc.queryForObject("SELECT COALESCE(SUM(expected_amount-realized_amount),0) FROM project_commitments WHERE account_id=? AND project_id=? AND status IN ('PLANNED','COMMITTED')",BigDecimal.class,accountId,projectId);
        BigDecimal balance=current.subtract(executed).subtract(committed); return new ProjectSummary(BigDecimal.ZERO,current,executed,BigDecimal.ZERO,executed,committed,balance,balance.signum()<0?balance.negate():BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO);
    }
}
