package com.easyfinance.periods;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Anti-overlap guard under concurrency: direct JDBC transactions (trigger + advisory lock) and the real endpoint with JWT. */
class PeriodsConcurrencyIT extends PeriodsJwtITSupport {

    private static final int THREADS = 12;
    private static final String INSERT = "INSERT INTO budgets (account_id, year, month, name, status, period_type, period_start, period_end) VALUES (?,?,?,?,?,?,?,?)";
    private static final String OVERLAPS = "SELECT COUNT(*) FROM budgets a JOIN budgets b ON a.account_id = b.account_id AND a.id < b.id AND a.period_start <= b.period_end AND a.period_end >= b.period_start WHERE a.account_id = ?";

    @Autowired DataSource dataSource;

    record Row(int year, int month, String type, LocalDate start, LocalDate end) {
    }

    /** Outcome of one attempt: "OK" or the SQLSTATE. */
    private String insert(long accountId, Row r) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(INSERT)) {
                ps.setLong(1, accountId);
                ps.setInt(2, r.year());
                ps.setInt(3, r.month());
                ps.setString(4, "c" + r.year() + "-" + r.month());
                ps.setString(5, "ACTIVE");
                ps.setString(6, r.type());
                ps.setDate(7, Date.valueOf(r.start()));
                ps.setDate(8, Date.valueOf(r.end()));
                ps.executeUpdate();
                c.commit();
                return "OK";
            } catch (SQLException ex) {
                c.rollback();
                return ex.getSQLState();
            }
        } catch (SQLException ex) {
            return "CONN:" + ex.getSQLState();
        }
    }

    /** Launches all tasks at the same instant (barrier) and returns their results in order. */
    private <T> List<T> race(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CyclicBarrier barrier = new CyclicBarrier(tasks.size());
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    barrier.await(30, TimeUnit.SECONDS);
                    return task.call();
                }));
            }
            List<T> out = new ArrayList<>();
            for (Future<T> f : futures) {
                out.add(f.get(60, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    private long freshAccount() {
        return account("EF07 conc " + System.nanoTime(), "ACTIVE");
    }

    private int overlaps(long accountId) {
        return jdbc.queryForObject(OVERLAPS, Integer.class, accountId);
    }

    private int rows(long accountId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ?", Integer.class, accountId);
    }

    private static Map<String, Integer> count(List<String> results) {
        Map<String, Integer> m = new TreeMap<>();
        results.forEach(r -> m.merge(r, 1, Integer::sum));
        return m;
    }

    private List<String> raceInserts(long accountId, List<Row> rowsToInsert) throws Exception {
        List<Callable<String>> tasks = new ArrayList<>();
        for (Row r : rowsToInsert) {
            tasks.add(() -> insert(accountId, r));
        }
        return race(tasks);
    }

    // ---------------------------------------------------------------- JDBC (database guard)

    @RepeatedTest(20)
    void jdbcMutuallyOverlappingRangesOfMixedTypesExactlyOneWins() throws Exception {
        long account = freshAccount();
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            LocalDate start = LocalDate.of(2031, 3, 1).minusDays(i); // every range contains 2031-03-01
            rows.add(new Row(2031, i + 1, i % 2 == 0 ? "CALENDAR_MONTH" : "FINANCIAL_CYCLE", start, start.plusDays(20)));
        }
        Map<String, Integer> result = count(raceInserts(account, rows));
        assertThat(result).containsEntry("OK", 1);
        assertThat(result.get("23P01")).isEqualTo(THREADS - 1);
        assertThat(result).hasSize(2);
        assertThat(rows(account)).isEqualTo(1);
        assertThat(overlaps(account)).isZero();
    }

    @RepeatedTest(20)
    void jdbcPartiallyOverlappingChainLeavesNoOverlap() throws Exception {
        long account = freshAccount();
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            LocalDate start = LocalDate.of(2032, 1, 1).plusDays(i * 10L); // 15-day ranges every 10 days: neighbours overlap
            rows.add(new Row(2032, i + 1, i % 3 == 0 ? "CALENDAR_MONTH" : "FINANCIAL_CYCLE", start, start.plusDays(14)));
        }
        Map<String, Integer> result = count(raceInserts(account, rows));
        assertThat(result.keySet()).isSubsetOf("OK", "23P01");
        assertThat(result.getOrDefault("OK", 0)).isBetween(1, THREADS);
        assertThat(rows(account)).isEqualTo(result.get("OK"));
        assertThat(overlaps(account)).isZero();
        // no accepted rows are adjacent-overlapping: maximum achievable is every second row (6)
        assertThat(rows(account)).isLessThanOrEqualTo(THREADS / 2);
    }

    @RepeatedTest(20)
    void jdbcNonOverlappingRangesAllSucceed() throws Exception {
        long account = freshAccount();
        List<Row> rows = new ArrayList<>();
        for (int m = 1; m <= THREADS; m++) {
            LocalDate start = LocalDate.of(2033, m, 1);
            rows.add(new Row(2033, m, "CALENDAR_MONTH", start, start.plusMonths(1).minusDays(1)));
        }
        Map<String, Integer> result = count(raceInserts(account, rows));
        assertThat(result).containsOnlyKeys("OK").containsEntry("OK", THREADS);
        assertThat(rows(account)).isEqualTo(THREADS);
        assertThat(overlaps(account)).isZero();
    }

    @RepeatedTest(20)
    void jdbcSameLabelDuplicatesExactlyOneRow() throws Exception {
        long account = freshAccount();
        Row same = new Row(2034, 5, "FINANCIAL_CYCLE", LocalDate.of(2034, 4, 15), LocalDate.of(2034, 5, 14));
        Map<String, Integer> result = count(raceInserts(account, java.util.Collections.nCopies(THREADS, same)));
        assertThat(result).containsEntry("OK", 1);
        assertThat(result.keySet()).isSubsetOf("OK", "23505");
        assertThat(rows(account)).isEqualTo(1);
    }

    @RepeatedTest(5)
    void jdbcSeveralAccountsSimultaneouslyEachHasItsOwnSingleWinnerAndDoNotMix() throws Exception {
        int accounts = 6;
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < accounts; i++) {
            ids.add(freshAccount());
        }
        List<Callable<String>> tasks = new ArrayList<>();
        for (long id : ids) {
            for (int i = 0; i < 8; i++) {
                LocalDate start = LocalDate.of(2035, 3, 1).minusDays(i);
                Row r = new Row(2035, i + 1, i % 2 == 0 ? "CALENDAR_MONTH" : "FINANCIAL_CYCLE", start, start.plusDays(20));
                tasks.add(() -> insert(id, r));
            }
        }
        Map<String, Integer> result = count(race(tasks));
        assertThat(result.get("OK")).isEqualTo(accounts);
        assertThat(result.get("23P01")).isEqualTo(accounts * 7);
        for (long id : ids) {
            assertThat(rows(id)).isEqualTo(1);
            assertThat(overlaps(id)).isZero();
        }
        // the same label and range in different accounts never conflicts
        for (long id : ids) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ? AND year = 2035", Integer.class, id)).isEqualTo(1);
        }
    }

    @Test
    void jdbcTheAccountLockDoesNotBlockOtherAccounts() throws Exception {
        long a = freshAccount();
        long b = freshAccount();
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement ps = holder.prepareStatement(INSERT)) {
                ps.setLong(1, a); ps.setInt(2, 2036); ps.setInt(3, 1); ps.setString(4, "hold"); ps.setString(5, "ACTIVE"); ps.setString(6, "CALENDAR_MONTH");
                ps.setDate(7, Date.valueOf("2036-01-01")); ps.setDate(8, Date.valueOf("2036-01-31"));
                ps.executeUpdate(); // advisory lock of account A held until commit
            }
            long started = System.nanoTime();
            assertThat(insert(b, new Row(2036, 1, "CALENDAR_MONTH", LocalDate.of(2036, 1, 1), LocalDate.of(2036, 1, 31)))).isEqualTo("OK");
            long ms = (System.nanoTime() - started) / 1_000_000;
            assertThat(ms).as("insert into another account while A holds its lock").isLessThan(5_000);
            holder.rollback();
        }
        assertThat(rows(a)).isZero();
        assertThat(rows(b)).isEqualTo(1);
    }

    @Test
    void jdbcUpdatesRacingTowardsAnOverlapCannotBothSucceed() throws Exception {
        long account = freshAccount();
        assertThat(insert(account, new Row(2037, 1, "CALENDAR_MONTH", LocalDate.of(2037, 1, 1), LocalDate.of(2037, 1, 10)))).isEqualTo("OK");
        assertThat(insert(account, new Row(2037, 2, "CALENDAR_MONTH", LocalDate.of(2037, 1, 21), LocalDate.of(2037, 1, 31)))).isEqualTo("OK");
        // both rows try to grow into the gap 01-11..01-20 at the same time: at most one may win
        List<Callable<String>> tasks = List.of(
                () -> update(account, 1, LocalDate.of(2037, 1, 1), LocalDate.of(2037, 1, 25)),
                () -> update(account, 2, LocalDate.of(2037, 1, 5), LocalDate.of(2037, 1, 31)));
        Map<String, Integer> result = count(race(tasks));
        assertThat(result.getOrDefault("OK", 0)).isLessThanOrEqualTo(1);
        assertThat(overlaps(account)).isZero();
    }

    private String update(long accountId, int month, LocalDate start, LocalDate end) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE budgets SET period_start = ?, period_end = ? WHERE account_id = ? AND year = 2037 AND month = ?")) {
                ps.setDate(1, Date.valueOf(start)); ps.setDate(2, Date.valueOf(end)); ps.setLong(3, accountId); ps.setInt(4, month);
                ps.executeUpdate();
                c.commit();
                return "OK";
            } catch (SQLException ex) {
                c.rollback();
                return ex.getSQLState();
            }
        } catch (SQLException ex) {
            return "CONN:" + ex.getSQLState();
        }
    }

    // ---------------------------------------------------------------- Endpoint with real JWT

    private String putBudgetCode(Actor who, long accountId, int year, int month, String periodType) throws Exception {
        String url = "/api/v1/accounts/" + accountId + "/budgets/" + year + "/" + month + (periodType == null ? "" : "?periodType=" + periodType);
        var response = mvc.perform(put(url).header("Authorization", who.bearer()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"c\",\"status\":\"ACTIVE\"}")).andReturn().getResponse();
        String body = response.getContentAsString();
        String code = body.contains("\"code\":\"") ? body.split("\"code\":\"")[1].split("\"")[0] : "";
        return response.getStatus() + (code.isEmpty() ? "" : ":" + code);
    }

    private void configure(Actor admin, long accountId, int day, int year, int month) throws Exception {
        var r = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/accounts/" + accountId + "/period-config")
                .header("Authorization", admin.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"cycleStartDay\":" + day + ",\"effectiveYear\":" + year + ",\"effectiveMonth\":" + month + "}")).andReturn().getResponse();
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(200);
    }

    private Fx accountWithAdmin() {
        Actor admin = actor("cadmin");
        long account = freshAccount();
        join(account, admin, "ACCOUNT_ADMIN");
        return new Fx(account, admin, null, null, 0);
    }

    @RepeatedTest(20)
    void endpointSameLabelConcurrentUpsertsYieldOneBudget() throws Exception {
        Fx fx = accountWithAdmin();
        configure(fx.admin(), fx.accountId(), 15, 2027, 1);
        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            tasks.add(() -> putBudgetCode(fx.admin(), fx.accountId(), 2027, 2, null));
        }
        Map<String, Integer> result = count(race(tasks));
        // sequential upserts are idempotent (200); racing duplicates may lose the insert race: controlled 422 BUDGET_TARGET_ALREADY_EXISTS (pre-existing mapping)
        // or 409 BUDGET_PERIOD_OVERLAP (the overlap guard does not exclude the same label while the winner's row is committing); never 5xx
        assertThat(result.keySet()).isSubsetOf("200", "422:BUDGET_TARGET_ALREADY_EXISTS", "409:BUDGET_PERIOD_OVERLAP");
        assertThat(result).containsKey("200");
        assertThat(rows(fx.accountId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT period_start::text || '/' || period_end::text FROM budgets WHERE account_id = ?", String.class, fx.accountId())).isEqualTo("2027-01-15/2027-02-14");
    }

    @RepeatedTest(20)
    void endpointNonOverlappingCycleBudgetsAllSucceedAndOverlappingLegacyOnesAreRejected() throws Exception {
        Fx fx = accountWithAdmin();
        // legacy calendar budget of 2027-05 (05-01..05-31) created before the configuration
        assertThat(putBudgetCode(fx.admin(), fx.accountId(), 2027, 5, null)).isEqualTo("200");
        configure(fx.admin(), fx.accountId(), 15, 2027, 1);
        List<Callable<String>> tasks = new ArrayList<>();
        int[][] ok = {{2026, 12}, {2027, 1}, {2027, 2}, {2027, 3}}; // 12-01..12-14, 12-15..01-14, 01-15..02-14, 02-15..03-14 (no overlap with each other nor May)
        int[][] bad = {{2027, 6}, {2027, 5}}; // 2027-06 cycle = 05-15..06-14 overlaps legacy May; 2027-05 exists (legacy, idempotent)
        for (int[] ym : ok) {
            for (int k = 0; k < 2; k++) {
                tasks.add(() -> "OK" + ym[0] + "-" + ym[1] + ":" + putBudgetCode(fx.admin(), fx.accountId(), ym[0], ym[1], null));
            }
        }
        for (int k = 0; k < 4; k++) {
            tasks.add(() -> "OV:" + putBudgetCode(fx.admin(), fx.accountId(), bad[0][0], bad[0][1], null));
        }
        List<String> results = race(tasks);
        for (String r : results) {
            if (r.startsWith("OK")) {
                assertThat(r).matches("OK[0-9-]+:(200|422:BUDGET_TARGET_ALREADY_EXISTS|409:BUDGET_PERIOD_OVERLAP)"); // duplicate racers of the same label may lose the insert race with a controlled 422/409
            } else {
                assertThat(r).isEqualTo("OV:409:BUDGET_PERIOD_OVERLAP");
            }
        }
        assertThat(rows(fx.accountId())).isEqualTo(5);
        assertThat(overlaps(fx.accountId())).isZero();
    }

    @RepeatedTest(20)
    void endpointMixedCalendarAndCycleLabelsRacingForTheSameDaysNeverOverlap() throws Exception {
        Fx fx = accountWithAdmin();
        configure(fx.admin(), fx.accountId(), 15, 2027, 1);
        // label 2027-01 forced as CALENDAR (01-01..01-31) vs label 2027-02 as cycle (01-15..02-14): they cannot coexist
        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            final boolean calendar = i % 2 == 0;
            tasks.add(() -> (calendar ? "CAL " : "CYC ") + putBudgetCode(fx.admin(), fx.accountId(), 2027, calendar ? 1 : 2, calendar ? "CALENDAR_MONTH" : null));
        }
        List<String> results = race(tasks);
        for (String r : results) {
            assertThat(r).as("only 200 or a controlled 409/422, never 5xx").matches("(CAL|CYC) (200|409:BUDGET_PERIOD_OVERLAP|409:BUDGET_PERIOD_TYPE_CONFLICT|422:[A-Z_]+)");
        }
        assertThat(overlaps(fx.accountId())).isZero();
        assertThat(rows(fx.accountId())).isBetween(1, 2);
        // one winner means a single label; every 200 for the other label would be a lost write
        long okCal = results.stream().filter(r -> r.equals("CAL 200")).count();
        long okCyc = results.stream().filter(r -> r.equals("CYC 200")).count();
        assertThat(okCal == 0 || okCyc == 0 || rows(fx.accountId()) == 2).isTrue();
        if (rows(fx.accountId()) == 1) {
            assertThat(okCal == 0 && okCyc > 0 || okCyc == 0 && okCal > 0).isTrue();
        }
    }

    @Test
    void endpointDifferentAccountsConcurrentlyKeepTheirOwnConfigurationAndBudgets() throws Exception {
        int accounts = 6;
        List<Fx> fxs = new ArrayList<>();
        for (int i = 0; i < accounts; i++) {
            Fx fx = accountWithAdmin();
            configure(fx.admin(), fx.accountId(), 11 + i, 2027, 2 + (i % 3));
            fxs.add(fx);
        }
        List<Callable<String>> tasks = new ArrayList<>();
        for (Fx fx : fxs) {
            for (int k = 0; k < 4; k++) {
                tasks.add(() -> putBudgetCode(fx.admin(), fx.accountId(), 2027, 6, null));
            }
        }
        Map<String, Integer> outcome = count(race(tasks));
        assertThat(outcome.keySet()).isSubsetOf("200", "422:BUDGET_TARGET_ALREADY_EXISTS", "409:BUDGET_PERIOD_OVERLAP"); // duplicate racers of one label: controlled, never 5xx
        assertThat(outcome.get("200")).isGreaterThanOrEqualTo(accounts);
        for (int i = 0; i < accounts; i++) {
            Fx fx = fxs.get(i);
            assertThat(rows(fx.accountId())).isEqualTo(1);
            // label 2027-06 starts at day (11+i) of May, in every account independently
            assertThat(jdbc.queryForObject("SELECT period_start::text FROM budgets WHERE account_id = ?", String.class, fx.accountId())).isEqualTo(String.format("2027-05-%02d", 11 + i));
            // and a token of another account cannot write into this one
            Fx other = fxs.get((i + 1) % accounts);
            assertThat(putBudgetCode(other.admin(), fx.accountId(), 2027, 7, null)).isEqualTo("404:ACCOUNT_NOT_FOUND");
            assertThat(overlaps(fx.accountId())).isZero();
        }
    }
}
