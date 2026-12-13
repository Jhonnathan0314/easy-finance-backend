package com.easyfinance.savings;

import com.easyfinance.funds.FundsITSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-14 focused integration checks: goals reuse EF-10 funds and never create a second financial ledger. */
class SavingsGoalsIT extends FundsITSupport {
    private static String goals(long accountId) { return api(accountId) + "/savings-goals"; }

    private Reply createGoal(Actor actor, long accountId, String name, String extra) throws Exception {
        return httpPost(actor, goals(accountId), "{\"name\":\"" + name + "\",\"scope\":\"FAMILY\",\"priority\":\"HIGH\",\"idempotencyKey\":\"" + key() + "\"" + (extra == null ? "" : extra) + "}");
    }

    @Test
    void listWithoutOptionalFiltersAndPriorityFilterReturnGoals() throws Exception {
        Fx fx = fixture(); long a = fx.accountId();
        assertThat(httpGet(fx.admin(), goals(a)).status()).isEqualTo(200);
        Reply created = createGoal(fx.admin(), a, "Emergency", ",\"targetAmount\":1000000");
        assertThat(created.status()).isEqualTo(201);
        assertThat(httpGet(fx.admin(), goals(a)).body().size()).isEqualTo(1);
        assertThat(httpGet(fx.admin(), goals(a) + "?priority=HIGH").body().size()).isEqualTo(1);
        assertThat(httpGet(fx.admin(), goals(a) + "?state=PAUSED").body()).isEmpty();
    }

    @Test
    void progressIsDerivedFromFundBalanceAndLaterWithdrawalRemovesFulfilment() throws Exception {
        Fx fx = fixture(); long a = fx.accountId();
        Reply created = createGoal(fx.admin(), a, "Trip", ",\"targetAmount\":100000");
        long goal = created.body().get("id").asLong(); long fund = created.body().get("fundId").asLong();
        assertThat(mv(fx.admin(), a, fund, "CONTRIBUTION", "60000", "2026-12-18", null).status()).isEqualTo(201);
        JsonNode inProgress = httpGet(fx.admin(), goals(a) + "/" + goal).body();
        assertThat(inProgress.get("achievement").asText()).isEqualTo("IN_PROGRESS");
        assertThat(new BigDecimal(inProgress.get("progress").asText())).isEqualByComparingTo("0.6000");
        assertThat(mv(fx.admin(), a, fund, "CONTRIBUTION", "40000", "2026-12-19", null).status()).isEqualTo(201);
        assertThat(httpPost(fx.admin(), goals(a) + "/" + goal + "/achieve", "{\"reason\":\"objetivo alcanzado\",\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(200);
        assertThat(httpGet(fx.admin(), goals(a) + "/" + goal).body().get("fulfilled").asBoolean()).isTrue();
        assertThat(mv(fx.admin(), a, fund, "WITHDRAWAL", "30000", "2026-12-20", null).status()).isEqualTo(201);
        JsonNode afterWithdrawal = httpGet(fx.admin(), goals(a) + "/" + goal).body();
        assertThat(afterWithdrawal.get("fulfilled").asBoolean()).isFalse();
        assertThat(afterWithdrawal.get("achievement").asText()).isEqualTo("ACHIEVED_WITHDRAWN");
        assertThat(afterWithdrawal.get("goalState").asText()).isEqualTo("ACHIEVED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fund_goal_profiles WHERE account_id=?", Integer.class, a)).isEqualTo(1);
    }

    @Test
    void pauseDoesNotChangeFundStateOrAvailabilityReservationsAndCloseReopensProfileOnly() throws Exception {
        Fx fx = fixture(); long a = fx.accountId();
        Reply created = createGoal(fx.admin(), a, "House", ",\"targetAmount\":500000");
        long goal = created.body().get("id").asLong(); long fund = created.body().get("fundId").asLong();
        mv(fx.admin(), a, fund, "CONTRIBUTION", "100000", "2026-12-18", null);
        assertThat(httpPost(fx.admin(), goals(a) + "/" + goal + "/pause", "{\"reason\":\"pausa\",\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(200);
        assertThat(httpGet(fx.admin(), goals(a) + "/" + goal).body().get("fund").has("suggestedContribution")).isFalse();
        assertThat(jdbc.queryForObject("SELECT state FROM funds WHERE account_id=? AND id=?", String.class, a, fund)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT balance FROM v_fund_balances WHERE account_id=? AND fund_id=?", BigDecimal.class, a, fund)).isEqualByComparingTo("100000");
        assertThat(httpPost(fx.admin(), goals(a) + "/" + goal + "/resume", "{\"reason\":\"continuar\",\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(200);
        assertThat(httpPost(fx.admin(), goals(a) + "/" + goal + "/close", "{\"reason\":\"terminar meta\",\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(200);
        assertThat(httpPost(fx.admin(), goals(a) + "/" + goal + "/reopen", "{\"reason\":\"retomar\",\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT state FROM funds WHERE account_id=? AND id=?", String.class, a, fund)).isEqualTo("ACTIVE");
    }

    @Test
    void permissionsAndExistingFundAttachmentPreventDuplicateGoalContainers() throws Exception {
        Fx fx = fixture(); long a = fx.accountId();
        assertThat(createGoal(fx.member(), a, "No family goal", null).code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        long fund = fund(fx.admin(), a, "Existing", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":200000");
        Reply attached = httpPost(fx.admin(), goals(a) + "/from-fund/" + fund, "{\"purpose\":\"Existing target\",\"priority\":\"LOW\",\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(attached.status()).isEqualTo(201);
        Reply duplicate = httpPost(fx.admin(), goals(a) + "/from-fund/" + fund, "{\"purpose\":\"Second target\",\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(duplicate.code()).isEqualTo("SAVINGS_GOAL_ALREADY_EXISTS_FOR_FUND");
        assertThat(rows("fund_movements", a)).isZero();
        assertThat(rows("fund_goal_profiles", a)).isEqualTo(1);
    }

    @Test
    void suggestionsExposeOverdueAndNoTargetDateStates() throws Exception {
        Fx fx = fixture(); long a = fx.accountId();
        Reply overdue = createGoal(fx.admin(), a, "Overdue", ",\"targetAmount\":100000,\"targetDate\":\"2099-12-20\",\"targetDatePrecision\":\"EXACT\"");
        Reply open = createGoal(fx.admin(), a, "Open ended", ",\"targetAmount\":100000");
        assertThat(overdue.status()).isEqualTo(201); assertThat(open.status()).isEqualTo(201);
        jdbc.update("UPDATE funds SET target_date=? WHERE account_id=? AND name=?", Date.valueOf("2020-12-01"), a, "Overdue");
        Reply overdueRefreshed = httpGet(fx.admin(), goals(a) + "/" + overdue.body().get("id").asLong());
        assertThat(overdueRefreshed.body().get("fund").get("suggestedContribution").get("status").asText()).isEqualTo("OVERDUE");
        assertThat(open.body().get("fund").get("suggestedContribution").get("status").asText()).isEqualTo("NO_TARGET_DATE");
    }

    @Test
    void closeCanReleaseReservationOnlyThroughExplicitEf10Operation() throws Exception {
        Fx fx = fixture(); long a = fx.accountId(); Reply created = createGoal(fx.admin(), a, "Release", ",\"targetAmount\":100000");
        long goal = created.body().get("id").asLong(); long fund = created.body().get("fundId").asLong();
        mv(fx.admin(), a, fund, "CONTRIBUTION", "50000", "2026-12-18", null);
        assertThat(httpPost(fx.admin(), goals(a) + "/" + goal + "/close", "{\"reason\":\"liberar reserva\",\"releaseFundBalance\":true,\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT state FROM funds WHERE account_id=? AND id=?", String.class, a, fund)).isEqualTo("CLOSED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fund_movements WHERE account_id=? AND fund_id=?", Integer.class, a, fund)).isEqualTo(1);
        assertThat(httpGet(fx.admin(), goals(a) + "/" + goal).body().get("fund").has("suggestedContribution")).isFalse();
    }

    @Test
    void createReplayChecksContentHash() throws Exception {
        Fx fx = fixture(); long a = fx.accountId(); String key = "goal-create-fixed-12345678";
        String body = "{\"name\":\"Replay\",\"kind\":\"FUTURE_EXPENSE\",\"scope\":\"INDIVIDUAL\",\"ownerParticipantId\":" + fx.member().participantId() + ",\"heldFinancialAccountId\":null,\"targetAmount\":100000,\"targetDatePrecision\":\"NONE\",\"idempotencyKey\":\"" + key + "\"}";
        assertThat(httpPost(fx.admin(), goals(a), body).status()).isEqualTo(201);
        assertThat(httpPost(fx.admin(), goals(a), body).status()).isEqualTo(200);
        assertThat(httpPost(fx.admin(), goals(a), body.replace("100000", "200000")).status()).isEqualTo(409);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fund_goal_profiles WHERE account_id=?", Integer.class, a)).isEqualTo(1);
    }

    @Test
    void concurrentIdenticalCreationReturnsCreateOrReplayAndPersistsOneFundAndProfile() throws Exception {
        Fx fx = fixture(); long a = fx.accountId(); String key = "goal-concurrent-12345678";
        String body = "{\"name\":\"Concurrent\",\"scope\":\"FAMILY\",\"targetAmount\":100000,\"idempotencyKey\":\"" + key + "\"}";
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Reply>> replies = pool.invokeAll(List.of(
                    (Callable<Reply>) () -> httpPost(fx.admin(), goals(a), body),
                    (Callable<Reply>) () -> httpPost(fx.admin(), goals(a), body)));
            assertThat(List.of(replies.get(0).get().status(), replies.get(1).get().status())).containsExactlyInAnyOrder(201, 200);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM funds WHERE account_id=? AND idempotency_key=?", Integer.class, a, key)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fund_goal_profiles WHERE account_id=? AND idempotency_key=?", Integer.class, a, key)).isEqualTo(1);
    }

    @Test
    void updateKeepsImmutableHistoryAndIdempotentReplayDoesNotDuplicateReservations() throws Exception {
        Fx fx = fixture(); long a = fx.accountId();
        Reply created = createGoal(fx.admin(), a, "History", ",\"targetAmount\":250000");
        long goal = created.body().get("id").asLong(); long fund = created.body().get("fundId").asLong();
        long goalVersion = created.body().get("version").asLong(); long fundVersion = created.body().get("fund").get("version").asLong();
        String request = "{\"version\":" + goalVersion + ",\"fundVersion\":" + fundVersion + ",\"purpose\":\"Updated purpose\",\"reason\":\"new plan\",\"idempotencyKey\":\"goal-update-fixed-12345678\"}";
        assertThat(httpPatch(fx.admin(), goals(a) + "/" + goal, request).status()).isEqualTo(200);
        assertThat(httpPatch(fx.admin(), goals(a) + "/" + goal, request).status()).isEqualTo(200);
        assertThat(httpPatch(fx.admin(), goals(a) + "/" + goal, request.replace("Updated purpose", "Different purpose")).status()).isEqualTo(409);
        assertThat(httpGet(fx.admin(), goals(a) + "/" + goal + "/history").body().size()).isEqualTo(2);
        assertThat(rows("fund_movements", a)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fund_goal_profiles WHERE account_id=? AND fund_id=?", Integer.class, a, fund)).isEqualTo(1);
    }
}
