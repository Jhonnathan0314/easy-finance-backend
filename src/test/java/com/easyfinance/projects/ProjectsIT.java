package com.easyfinance.projects;

import com.easyfinance.funds.FundsITSupport;
import com.easyfinance.shared.application.ProjectReferenceGuardPort;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-13 focused integration checks over synthetic PostgreSQL data. */
class ProjectsIT extends FundsITSupport {

    @Autowired ProjectReferenceGuardPort projectReferenceGuard;

    private static String projects(long accountId) { return api(accountId) + "/projects"; }
    private static String key(String prefix) { return prefix + "-" + System.nanoTime(); }

    private long createProject(Actor actor, long accountId, String name) throws Exception {
        Reply r = httpPost(actor, projects(accountId), "{\"name\":\"" + name + "\",\"scope\":\"FAMILY\",\"idempotencyKey\":\"" + key("project") + "\"}");
        assertThat(r.status()).as(r.body().toString()).isIn(201, 200);
        return r.body().get("id").asLong();
    }

    @Test
    void emptyProjectListWithoutStateFilterReturnsEmptyArray() throws Exception {
        Fx fx = fixture();
        Reply response = httpGet(fx.admin(), projects(fx.accountId()));
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).isEmpty();
    }

    @Test
    void projectListWithoutStateFilterReturnsCreatedProjects() throws Exception {
        Fx fx = fixture();
        createProject(fx.admin(), fx.accountId(), "First project");
        createProject(fx.admin(), fx.accountId(), "Second project");

        Reply response = httpGet(fx.admin(), projects(fx.accountId()));
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).hasSize(2);
        assertThat(response.body().findValuesAsText("name")).containsExactly("First project", "Second project");
    }

    @Test
    void projectListFiltersByState() throws Exception {
        Fx fx = fixture();
        createProject(fx.admin(), fx.accountId(), "Draft project");
        Reply active = httpPost(fx.admin(), projects(fx.accountId()), "{\"name\":\"Active project\",\"state\":\"ACTIVE\",\"scope\":\"FAMILY\",\"idempotencyKey\":\"" + key("project") + "\"}");
        assertThat(active.status()).isEqualTo(201);

        Reply response = httpGet(fx.admin(), projects(fx.accountId()) + "?state=ACTIVE");
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).hasSize(1);
        assertThat(response.body().get(0).get("name").asText()).isEqualTo("Active project");
        assertThat(response.body().get(0).get("state").asText()).isEqualTo("ACTIVE");
    }

    @Test
    void concurrentPartialAllocationsNeverExceedEconomicCost() throws Exception {
        Fx fx = fixture(); long accountId = fx.accountId();
        long categoryId = category(accountId, "EXPENSE"); long paymentMethodId = method(accountId, "DEBIT_CARD");
        long expenseId = expense(accountId, categoryId, paymentMethodId, fx.admin().participantId(), 100, "2026-12-18", "PAID", "SIMPLE", "ACTIVE");
        long projectId = createProject(fx.admin(), accountId, "Concurrent allocations");

        try (var pool = Executors.newFixedThreadPool(2)) {
            List<Callable<Reply>> calls = List.of(
                    () -> httpPost(fx.admin(), projects(accountId) + "/" + projectId + "/expense-allocations", "{\"expenseId\":" + expenseId + ",\"amount\":60,\"idempotencyKey\":\"" + key("alloc") + "\"}"),
                    () -> httpPost(fx.admin(), projects(accountId) + "/" + projectId + "/expense-allocations", "{\"expenseId\":" + expenseId + ",\"amount\":60,\"idempotencyKey\":\"" + key("alloc") + "\"}")
            );
            var results = pool.invokeAll(calls).stream().map(f -> {
                try { return f.get(); } catch (Exception e) { throw new RuntimeException(e); }
            }).toList();
            assertThat(results.stream().filter(r -> r.status() == 201).count()).isEqualTo(1);
            assertThat(results.stream().filter(r -> r.code().equals("PROJECT_EXPENSE_ALLOCATION_EXCEEDS_RECORD")).count()).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM project_expense_allocations WHERE account_id=? AND expense_id=? AND status='ACTIVE'", java.math.BigDecimal.class, accountId, expenseId)).isEqualByComparingTo("60.00");
    }

    @Test
    void commitmentRealizationIsNotCountedTwiceAndProjectGuardBlocksCancellation() throws Exception {
        Fx fx = fixture(); long accountId = fx.accountId(); long projectId = createProject(fx.admin(), accountId, "Commitment");
        long categoryId = category(accountId, "EXPENSE"); long paymentMethodId = method(accountId, "DEBIT_CARD");
        long expenseId = expense(accountId, categoryId, paymentMethodId, fx.admin().participantId(), 100, "2026-12-18", "PAID", "SIMPLE", "ACTIVE");
        Reply commitment = httpPost(fx.admin(), projects(accountId) + "/" + projectId + "/commitments", "{\"description\":\"Purchase\",\"expectedAmount\":100,\"idempotencyKey\":\"" + key("commit") + "\"}");
        assertThat(commitment.status()).isEqualTo(201);
        long commitmentId = jdbc.queryForObject("SELECT id FROM project_commitments WHERE account_id=? AND project_id=?", Long.class, accountId, projectId);
        Reply realized = httpPost(fx.admin(), projects(accountId) + "/" + projectId + "/commitments/" + commitmentId + "/realize", "{\"expenseId\":" + expenseId + ",\"amount\":100,\"idempotencyKey\":\"" + key("realize") + "\"}");
        assertThat(realized.status()).isEqualTo(204);
        Reply summary = httpGet(fx.admin(), projects(accountId) + "/" + projectId + "/summary");
        assertThat(summary.body().get("executed").decimalValue()).isEqualByComparingTo("100");
        assertThat(summary.body().get("committed").decimalValue()).isEqualByComparingTo("0");
        Reply cancel = httpPatch(fx.admin(), api(accountId) + "/expenses/" + expenseId + "/cancel", "");
        assertThat(cancel.code()).isEqualTo("RECORD_REFERENCED_BY_PROJECT");
        assertThatThrownBy(() -> projectReferenceGuard.requireExpenseNotReconciled(accountId, expenseId))
                .hasMessageContaining("referenced by an active project allocation");
    }

    @Test
    void budgetHistoryCloseReopenPermissionsAndIdempotencyAreAudited() throws Exception {
        Fx fx = fixture(); long accountId = fx.accountId(); long projectId = createProject(fx.admin(), accountId, "Lifecycle");
        String budgetKey = key("budget"); String body = "{\"name\":\"Materials\",\"plannedAmount\":1000,\"idempotencyKey\":\"" + budgetKey + "\"}";
        assertThat(httpPost(fx.admin(), projects(accountId) + "/" + projectId + "/budget-lines", body).status()).isEqualTo(201);
        assertThat(httpPost(fx.admin(), projects(accountId) + "/" + projectId + "/budget-lines", body).status()).isEqualTo(201);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_budget_revisions WHERE account_id=? AND project_id=?", Integer.class, accountId, projectId)).isEqualTo(1);
        assertThat(httpGet(fx.member(), projects(accountId) + "/" + projectId).status()).isEqualTo(200);
        assertThat(httpPost(fx.member(), projects(accountId) + "/" + projectId + "/close", "{}").code()).isEqualTo("PROJECT_OPERATION_NOT_ALLOWED");
        Reply closed = httpPost(fx.admin(), projects(accountId) + "/" + projectId + "/close", "{}");
        assertThat(closed.status()).isEqualTo(200);
        Reply reopened = httpPost(fx.admin(), projects(accountId) + "/" + projectId + "/reopen", "{\"reason\":\"continuar\"}");
        assertThat(reopened.status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id=? AND event_type LIKE 'PROJECT_%'", Integer.class, accountId)).isGreaterThanOrEqualTo(3);
    }

    @Test
    void partialCommitmentRealizationsKeepPendingBalanceAndAtomicExpenseLinks() throws Exception {
        Fx fx = fixture(); long a=fx.accountId(), p=createProject(fx.admin(),a,"Partial commitment");
        long cat=category(a,"EXPENSE"), pm=method(a,"DEBIT_CARD"), expense=expense(a,cat,pm,fx.admin().participantId(),100,"2026-12-18","PAID","SIMPLE","ACTIVE");
        Reply c=httpPost(fx.admin(),projects(a)+"/"+p+"/commitments","{\"description\":\"phased\",\"expectedAmount\":100,\"idempotencyKey\":\""+key("commit")+"\"}");
        long cid=jdbc.queryForObject("SELECT id FROM project_commitments WHERE account_id=? AND project_id=?",Long.class,a,p);
        assertThat(httpPost(fx.admin(),projects(a)+"/"+p+"/commitments/"+cid+"/realize","{\"expenseId\":"+expense+",\"amount\":40,\"idempotencyKey\":\""+key("realize")+"\"}").status()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT realized_amount FROM project_commitments WHERE account_id=? AND id=?",java.math.BigDecimal.class,a,cid)).isEqualByComparingTo("40");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_commitment_allocations WHERE account_id=? AND commitment_id=?",Integer.class,a,cid)).isEqualTo(1);
        var intermediate=httpGet(fx.admin(),projects(a)+"/"+p+"/summary").body(); assertThat(intermediate.get("executed").decimalValue()).isEqualByComparingTo("40"); assertThat(intermediate.get("committed").decimalValue()).isEqualByComparingTo("60");
        assertThat(jdbc.queryForObject("SELECT committed FROM v_project_budget_status WHERE account_id=? AND project_id=?",java.math.BigDecimal.class,a,p)).isEqualByComparingTo("60");
        long commitmentAllocation=jdbc.queryForObject("SELECT id FROM project_commitment_allocations WHERE account_id=? AND commitment_id=?",Long.class,a,cid);
        assertThat(httpPost(fx.admin(),projects(a)+"/"+p+"/expense-allocations/"+jdbc.queryForObject("SELECT expense_allocation_id FROM project_commitment_allocations WHERE account_id=? AND id=?",Long.class,a,commitmentAllocation)+"/cancel","{\"reason\":\"primero revertir\"}").code()).isEqualTo("PROJECT_COMMITMENT_ALLOCATION_REQUIRES_REVERSAL");
        assertThat(httpPost(fx.admin(),projects(a)+"/"+p+"/commitment-allocations/"+commitmentAllocation+"/reverse","{\"reason\":\"corregir realización parcial\",\"idempotencyKey\":\""+key("reverse")+"\"}").status()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT realized_amount FROM project_commitments WHERE account_id=? AND id=?",java.math.BigDecimal.class,a,cid)).isEqualByComparingTo("0");
        assertThat(httpGet(fx.admin(),projects(a)+"/"+p+"/summary").body().get("committed").decimalValue()).isEqualByComparingTo("100");
        assertThat(httpGet(fx.admin(),projects(a)+"/"+p+"/summary").body().get("executed").decimalValue()).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT status FROM project_expense_allocations WHERE account_id=? AND id=(SELECT expense_allocation_id FROM project_commitment_allocations WHERE account_id=? AND id=?)",String.class,a,a,commitmentAllocation)).isEqualTo("CANCELLED");
        assertThat(httpPost(fx.admin(),projects(a)+"/"+p+"/commitments/"+cid+"/realize","{\"expenseId\":"+expense+",\"amount\":60,\"idempotencyKey\":\""+key("realize-again")+"\"}").status()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT realized_amount FROM project_commitments WHERE account_id=? AND id=?",java.math.BigDecimal.class,a,cid)).isEqualByComparingTo("60");
    }

    @Test
    void sharedFundReservationsAreAccumulatedAcrossProjects() throws Exception {
        Fx fx=fixture(); long a=fx.accountId(), f=fund(fx.admin(),a,"Shared","CONTINGENCY","FAMILY",null);
        assertThat(mv(fx.admin(),a,f,"OPENING_BALANCE","100","2026-12-18",null).status()).isEqualTo(201);
        long p1=createProject(fx.admin(),a,"Fund A"), p2=createProject(fx.admin(),a,"Fund B");
        String body="{\"sourceKind\":\"FUND\",\"fundId\":"+f+",\"plannedAmount\":60,\"idempotencyKey\":\""+key("fund")+"\"}";
        assertThat(httpPost(fx.admin(),projects(a)+"/"+p1+"/financing-plans",body).status()).isEqualTo(201);
        long plan=jdbc.queryForObject("SELECT id FROM project_financing_plans WHERE account_id=? AND project_id=?",Long.class,a,p1); int movements=jdbc.queryForObject("SELECT COUNT(*) FROM fund_movements WHERE account_id=? AND fund_id=?",Integer.class,a,f);
        assertThat(httpPost(fx.admin(),projects(a)+"/"+p1+"/financing-plans/"+plan+"/adjust","{\"plannedAmount\":0,\"reason\":\"liberar\",\"idempotencyKey\":\""+key("release")+"\"}").status()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fund_movements WHERE account_id=? AND fund_id=?",Integer.class,a,f)).isEqualTo(movements);
        Reply second=httpPost(fx.admin(),projects(a)+"/"+p2+"/financing-plans",body.replace("fund-","fund-other-")); assertThat(second.status()).isEqualTo(201);
    }

    @Test
    void installmentCapitalUsesDebtBalanceAndDebtPaymentExpensesAreExcluded() throws Exception {
        Fx fx=fixture(); long a=fx.accountId(), p=createProject(fx.admin(),a,"Installment"); long cat=category(a,"EXPENSE"), pm=method(a,"CREDIT_CARD"), purchase=expense(a,cat,pm,fx.admin().participantId(),600,"2026-12-15","PAID","INSTALLMENT","ACTIVE");
        long d=debt(a,fx.admin().participantId(),"INSTALLMENT_EXPENSE",purchase,"Purchase",600,"ACTIVE"); debtPayment(a,d,fx.admin().participantId(),200,"2026-12-18","CASH_OUTFLOW"); jdbc.update("UPDATE debts SET remaining_amount=200 WHERE account_id=? AND id=?",a,d);
        assertThat(httpPost(fx.admin(),projects(a)+"/"+p+"/expense-allocations","{\"expenseId\":"+purchase+",\"amount\":600,\"idempotencyKey\":\""+key("installment")+"\"}").status()).isEqualTo(201);
        var s=httpGet(fx.admin(),projects(a)+"/"+p+"/summary").body();
        assertThat(s.get("executed").decimalValue()).isEqualByComparingTo("600"); assertThat(s.get("paid").decimalValue()).isEqualByComparingTo("400"); assertThat(s.get("pendingPayment").decimalValue()).isEqualByComparingTo("200"); assertThat(s.get("capitalPaid").decimalValue()).isEqualByComparingTo("400"); assertThat(s.get("capitalPending").decimalValue()).isEqualByComparingTo("200");
    }

    @Test
    void idempotencyContentAndProjectOwnershipAreEnforcedAndBudgetHistoryIsImmutable() throws Exception {
        Fx fx=fixture(); long a=fx.accountId(), p1=createProject(fx.admin(),a,"Owner A"), p2=createProject(fx.admin(),a,"Owner B");
        String stageKey=key("stage"); assertThat(httpPost(fx.admin(),projects(a)+"/"+p1+"/stages","{\"name\":\"one\",\"sequenceNumber\":1,\"idempotencyKey\":\""+stageKey+"\"}").status()).isEqualTo(201);
        long stage=jdbc.queryForObject("SELECT id FROM project_stages WHERE account_id=? AND project_id=?",Long.class,a,p1);
        Reply wrong=httpPost(fx.admin(),projects(a)+"/"+p2+"/budget-lines","{\"name\":\"bad\",\"stageId\":"+stage+",\"plannedAmount\":10,\"idempotencyKey\":\""+key("line")+"\"}"); assertThat(wrong.code()).isEqualTo("PROJECT_STAGE_NOT_FOUND");
        String lineKey=key("line"); String line="{\"name\":\"x\",\"plannedAmount\":100,\"idempotencyKey\":\""+lineKey+"\"}"; assertThat(httpPost(fx.admin(),projects(a)+"/"+p1+"/budget-lines",line).status()).isEqualTo(201);
        assertThat(httpPost(fx.admin(),projects(a)+"/"+p1+"/budget-lines",line.replace("100","101")).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        long lineId=jdbc.queryForObject("SELECT id FROM project_budget_lines WHERE account_id=? AND project_id=?",Long.class,a,p1);
        assertThat(httpPost(fx.admin(),projects(a)+"/"+p1+"/budget-lines/"+lineId+"/revisions","{\"plannedAmount\":120,\"reason\":\"scope\",\"idempotencyKey\":\""+key("revision")+"\"}").status()).isEqualTo(201);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_budget_revisions WHERE account_id=? AND budget_line_id=?",Integer.class,a,lineId)).isEqualTo(2);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM project_budget_revisions WHERE account_id=? AND budget_line_id=?",a,lineId)).isInstanceOf(Exception.class);
    }

    @Test
    void erroneousExpenseAssociationsCanBeReplacedOrCancelledWithoutChangingExpense() throws Exception {
        Fx fx=fixture(); long a=fx.accountId(), p=createProject(fx.admin(),a,"Corrections"); long cat=category(a,"EXPENSE"), pm=method(a,"DEBIT_CARD"), e=expense(a,cat,pm,fx.admin().participantId(),100,"2026-12-18","PAID","SIMPLE","ACTIVE");
        assertThat(httpPost(fx.admin(),projects(a)+"/"+p+"/expense-allocations","{\"expenseId\":"+e+",\"amount\":60,\"idempotencyKey\":\""+key("association")+"\"}").status()).isEqualTo(201);
        long allocation=jdbc.queryForObject("SELECT id FROM project_expense_allocations WHERE account_id=? AND project_id=?",Long.class,a,p);
        Reply replaced=httpPost(fx.admin(),projects(a)+"/"+p+"/expense-allocations/"+allocation+"/replace","{\"expenseId\":"+e+",\"amount\":30,\"reason\":\"corregir\",\"idempotencyKey\":\""+key("replace")+"\"}"); assertThat(replaced.status()).as(replaced.body().toString()).isEqualTo(201);
        assertThat(jdbc.queryForObject("SELECT status FROM project_expense_allocations WHERE account_id=? AND id=?",String.class,a,allocation)).isEqualTo("CANCELLED");
        long replacement=jdbc.queryForObject("SELECT id FROM project_expense_allocations WHERE account_id=? AND project_id=? AND status='ACTIVE'",Long.class,a,p);
        assertThat(jdbc.queryForObject("SELECT amount FROM project_expense_allocations WHERE account_id=? AND id=?",java.math.BigDecimal.class,a,replacement)).isEqualByComparingTo("30");
        assertThat(jdbc.queryForObject("SELECT amount FROM expenses WHERE account_id=? AND id=?",java.math.BigDecimal.class,a,e)).isEqualByComparingTo("100");
        assertThat(httpPost(fx.admin(),projects(a)+"/"+p+"/expense-allocations/"+replacement+"/cancel","{\"reason\":\"anular\"}").status()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_expense_allocations WHERE account_id=? AND expense_id=? AND status='ACTIVE'",Integer.class,a,e)).isZero();
    }
}
