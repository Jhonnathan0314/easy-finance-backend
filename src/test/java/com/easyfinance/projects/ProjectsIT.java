package com.easyfinance.projects;

import com.easyfinance.liquidity.LiquidityITSupport;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-13 focused integration checks over synthetic PostgreSQL data. */
class ProjectsIT extends LiquidityITSupport {

    private static String projects(long accountId) { return api(accountId) + "/projects"; }
    private static String key(String prefix) { return prefix + "-" + System.nanoTime(); }

    private long createProject(Actor actor, long accountId, String name) throws Exception {
        Reply r = httpPost(actor, projects(accountId), "{\"name\":\"" + name + "\",\"scope\":\"FAMILY\",\"idempotencyKey\":\"" + key("project") + "\"}");
        assertThat(r.status()).as(r.body().toString()).isIn(201, 200);
        return r.body().get("id").asLong();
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
        Reply realized = httpPost(fx.admin(), projects(accountId) + "/" + projectId + "/commitments/" + commitmentId + "/realize", "{\"expenseId\":" + expenseId + "}");
        assertThat(realized.status()).isEqualTo(204);
        Reply allocation = httpPost(fx.admin(), projects(accountId) + "/" + projectId + "/expense-allocations", "{\"expenseId\":" + expenseId + ",\"amount\":100,\"idempotencyKey\":\"" + key("alloc") + "\"}");
        assertThat(allocation.status()).isEqualTo(201);
        Reply summary = httpGet(fx.admin(), projects(accountId) + "/" + projectId + "/summary");
        assertThat(summary.body().get("executed").decimalValue()).isEqualByComparingTo("100");
        assertThat(summary.body().get("committed").decimalValue()).isEqualByComparingTo("0");
        Reply cancel = httpPatch(fx.admin(), api(accountId) + "/expenses/" + expenseId + "/cancel", "");
        assertThat(cancel.code()).isEqualTo("RECORD_REFERENCED_BY_PROJECT");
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
}
