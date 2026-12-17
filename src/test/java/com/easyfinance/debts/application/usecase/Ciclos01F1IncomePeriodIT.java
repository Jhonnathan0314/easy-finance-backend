package com.easyfinance.debts.application.usecase;

import com.easyfinance.analytics.application.port.in.GetMonthlySummaryPort;
import com.easyfinance.analytics.application.query.CashflowSummaryQuery;
import com.easyfinance.analytics.application.query.MonthlyAnalyticsQuery;
import com.easyfinance.imports.application.ExportService;
import com.easyfinance.imports.application.port.in.ImportBatchPort;
import com.easyfinance.imports.application.response.ImportBatchView;
import com.easyfinance.imports.domain.model.ImportType;
import com.easyfinance.income.application.command.AssignIncomePeriodCommand;
import com.easyfinance.income.application.command.AssignIncomePeriodsCommand;
import com.easyfinance.income.application.command.CreateIncomeCommand;
import com.easyfinance.income.application.command.DuplicateIncomeCommand;
import com.easyfinance.income.application.command.FinancialPeriodChoice;
import com.easyfinance.income.application.command.UpdateIncomeCommand;
import com.easyfinance.income.application.port.in.AssignIncomePeriodPort;
import com.easyfinance.income.application.port.in.CancelIncomePort;
import com.easyfinance.income.application.port.in.CreateIncomePort;
import com.easyfinance.income.application.port.in.DuplicateIncomePort;
import com.easyfinance.income.application.port.in.GetIncomePort;
import com.easyfinance.income.application.port.in.ListIncomesPort;
import com.easyfinance.income.application.port.in.UpdateIncomePort;
import com.easyfinance.income.application.query.IncomeBasis;
import com.easyfinance.income.application.query.ListIncomesQuery;
import com.easyfinance.income.application.response.IncomeResponse;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.application.PageQuery;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * CICLOS-01 F1: assigned financial period of incomes, against a real PostgreSQL (migration V61 included). Synthetic data only.
 * Invariants: the received date never changes; an income is in exactly one period (no double counting); cash figures follow the received date.
 */
class Ciclos01F1IncomePeriodIT extends InterestOnlyITSupport {

    @Autowired CreateIncomePort createIncomePort;
    @Autowired ListIncomesPort listIncomesPort;
    @Autowired GetIncomePort getIncomePort;
    @Autowired UpdateIncomePort updateIncomePort;
    @Autowired DuplicateIncomePort duplicateIncomePort;
    @Autowired CancelIncomePort cancelIncomePort;
    @Autowired AssignIncomePeriodPort assignPort;
    @Autowired GetMonthlySummaryPort monthlySummaryPort;
    @Autowired ExportService exportService;
    @Autowired ImportBatchPort importBatchPort;

    @AfterEach
    void clearKey() {
        RequestIdempotencyContext.clear();
    }

    // ------------------------------------------------------------------------------------------ helpers

    private IncomeResponse income(Fx fx, String amount, LocalDate date, FinancialPeriodChoice period) {
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        return createIncomePort.createIncome(new CreateIncomeCommand(fx.accountId(), null, fx.catIncome(), "Nómina sintética", cop(amount), date, null, period));
    }

    private List<Long> ids(Fx fx, Integer year, Integer month, PeriodType type, IncomeBasis basis) {
        currentUser.set(fx.partA());
        return listIncomesPort.listIncomes(new ListIncomesQuery(fx.accountId(), year, month, null, null, null, null, null, null,
                PageQuery.of(0, 200), null, type, null, basis, null, null)).content().stream().map(IncomeResponse::id).toList();
    }

    private IncomeResponse assign(Fx fx, long incomeId, FinancialPeriodChoice choice) {
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        return assignPort.assignPeriod(new AssignIncomePeriodCommand(fx.accountId(), incomeId, choice));
    }

    private void cycleFrom(Fx fx, int day, int year, int month) {
        jdbc.update("INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month) VALUES (?,?,?,?)", fx.accountId(), day, year, month);
    }

    private BigDecimal total(String where) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM incomes WHERE " + where, BigDecimal.class);
    }

    // ------------------------------------------------------------------------------------------ schema and compatibility

    @Test
    void migrationIsAdditiveAndHistoricIncomesStayAutomatic() {
        Fx fx = fixture();
        // the fixture inserts an income by plain SQL, like every historic row: no assignment and no inference
        Long id = jdbc.queryForObject("SELECT id FROM incomes WHERE account_id = ?", Long.class, fx.accountId());
        currentUser.set(fx.partA());
        IncomeResponse historic = getIncomePort.getIncome(fx.accountId(), id);
        assertThat(historic.financialPeriod().source()).isEqualTo("AUTO");
        assertThat(historic.financialPeriod().year()).isEqualTo(2026);
        assertThat(historic.financialPeriod().month()).isEqualTo(5);
        assertThat(historic.suggestedPeriod().month()).isEqualTo(5);
        assertThat(historic.incomeDate()).isEqualTo(LocalDate.of(2026, 5, 2));
        assertThat(jdbc.queryForObject("SELECT assigned_period_year IS NULL AND assigned_period_month IS NULL FROM incomes WHERE id = ?", Boolean.class, id)).isTrue();

        // the table rules: both or none, valid ranges
        assertThatThrownBy(() -> jdbc.update("UPDATE incomes SET assigned_period_year = 2027 WHERE id = ?", id)).hasMessageContaining("chk_incomes_assigned_period");
        assertThatThrownBy(() -> jdbc.update("UPDATE incomes SET assigned_period_year = 2027, assigned_period_month = 13 WHERE id = ?", id)).hasMessageContaining("chk_incomes_assigned_period");
        assertThatThrownBy(() -> jdbc.update("UPDATE incomes SET assigned_period_year = 1999, assigned_period_month = 1 WHERE id = ?", id)).hasMessageContaining("chk_incomes_assigned_period");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_indexes WHERE indexname = 'idx_incomes_assigned_period' AND indexdef LIKE '%WHERE%'", Long.class)).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------ assignment semantics

    @Test
    void assigningAPeriodNeverChangesTheReceivedDateAndTheIncomeCountsInExactlyOnePeriod() {
        Fx fx = fixture();
        IncomeResponse advanced = income(fx, "1234567.89", LocalDate.of(2026, 12, 14), null);
        IncomeResponse normal = income(fx, "2000000.10", LocalDate.of(2026, 12, 20), null);
        assertThat(advanced.financialPeriod().source()).isEqualTo("AUTO");

        IncomeResponse assigned = assign(fx, advanced.id(), FinancialPeriodChoice.explicit(2027, 1));
        assertThat(assigned.incomeDate()).isEqualTo(LocalDate.of(2026, 12, 14));
        assertThat(assigned.financialPeriod().source()).isEqualTo("EXPLICIT");
        assertThat(assigned.financialPeriod().year()).isEqualTo(2027);
        assertThat(assigned.financialPeriod().month()).isEqualTo(1);
        assertThat(assigned.suggestedPeriod().year()).isEqualTo(2026);
        assertThat(assigned.suggestedPeriod().month()).isEqualTo(12);
        assertThat(assigned.amount()).isEqualByComparingTo("1234567.89");
        assertThat(row("incomes", advanced.id())).contains("income_date=2026-12-14");

        // by assigned period (default) and by received date
        assertThat(ids(fx, 2027, 1, null, null)).containsExactly(advanced.id());
        assertThat(ids(fx, 2026, 12, null, null)).containsExactly(normal.id());
        assertThat(ids(fx, 2026, 12, null, IncomeBasis.RECEIVED)).containsExactlyInAnyOrder(advanced.id(), normal.id());
        assertThat(ids(fx, 2027, 1, null, IncomeBasis.RECEIVED)).isEmpty();
        assertThat(ids(fx, 2027, 1, PeriodType.CALENDAR_MONTH, IncomeBasis.ASSIGNED)).containsExactly(advanced.id());

        // no double counting: the assigned totals of every period add up to the table total, and so do the received totals
        BigDecimal all = total("account_id = " + fx.accountId() + " AND status = 'ACTIVE'");
        BigDecimal assignedSum = BigDecimal.ZERO, receivedSum = BigDecimal.ZERO;
        for (YearMonth ym = YearMonth.of(2026, 1); !ym.isAfter(YearMonth.of(2027, 3)); ym = ym.plusMonths(1)) {
            assignedSum = assignedSum.add(sum(fx, ym, IncomeBasis.ASSIGNED));
            receivedSum = receivedSum.add(sum(fx, ym, IncomeBasis.RECEIVED));
        }
        assertThat(assignedSum).isEqualByComparingTo(all);
        assertThat(receivedSum).isEqualByComparingTo(all);

        // clearing returns it to the automatic period
        IncomeResponse cleared = assign(fx, advanced.id(), FinancialPeriodChoice.AUTO);
        assertThat(cleared.financialPeriod().source()).isEqualTo("AUTO");
        assertThat(cleared.financialPeriod().month()).isEqualTo(12);
        assertThat(ids(fx, 2027, 1, null, null)).isEmpty();
    }

    private BigDecimal sum(Fx fx, YearMonth ym, IncomeBasis basis) {
        currentUser.set(fx.partA());
        return listIncomesPort.listIncomes(new ListIncomesQuery(fx.accountId(), ym.getYear(), ym.getMonthValue(), null, null, null, null, null, null,
                PageQuery.of(0, 200), null, null, null, basis, null, null)).content().stream().map(IncomeResponse::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void cycleWindowsAndExplicitAssignmentsCombineWithoutDuplicates() {
        Fx fx = fixture();
        cycleFrom(fx, 15, 2026, 1); // label 2026-07 = 06-15 .. 07-14
        IncomeResponse early = income(fx, "1000000", LocalDate.of(2026, 6, 10), null);   // automatic: label 2026-06
        IncomeResponse late = income(fx, "2000000", LocalDate.of(2026, 6, 20), null);    // automatic: label 2026-07
        assertThat(early.financialPeriod().month()).isEqualTo(6);
        assertThat(late.financialPeriod().month()).isEqualTo(7);
        assertThat(late.financialPeriod().windowStart()).isEqualTo(LocalDate.of(2026, 6, 15));
        assertThat(late.financialPeriod().windowEnd()).isEqualTo(LocalDate.of(2026, 7, 14));

        assertThat(ids(fx, 2026, 7, PeriodType.FINANCIAL_CYCLE, IncomeBasis.ASSIGNED)).containsExactly(late.id());
        // the late income is assigned to the previous label although it arrived inside the window of July
        assign(fx, late.id(), FinancialPeriodChoice.explicit(2026, 6));
        assertThat(ids(fx, 2026, 6, PeriodType.FINANCIAL_CYCLE, IncomeBasis.ASSIGNED)).containsExactlyInAnyOrder(early.id(), late.id());
        assertThat(ids(fx, 2026, 7, PeriodType.FINANCIAL_CYCLE, IncomeBasis.ASSIGNED)).isEmpty();
        assertThat(ids(fx, 2026, 7, PeriodType.FINANCIAL_CYCLE, IncomeBasis.RECEIVED)).containsExactly(late.id());
        IncomeResponse reloaded = getIncomePort.getIncome(fx.accountId(), late.id());
        assertThat(reloaded.financialPeriod().windowStart()).isEqualTo(LocalDate.of(2026, 5, 15));
        assertThat(reloaded.suggestedPeriod().month()).isEqualTo(7);
    }

    @Test
    void auditRecordsRealChangesOnlyAndIdempotentRepliesDoNotRepeatThem() {
        Fx fx = fixture();
        IncomeResponse created = income(fx, "500000", LocalDate.of(2026, 6, 2), null);
        long before = auditCount(fx.accountId(), "INCOME_PERIOD_ASSIGNED");
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set("f1-assign-001");
        assignPort.assignPeriod(new AssignIncomePeriodCommand(fx.accountId(), created.id(), FinancialPeriodChoice.explicit(2026, 7)));
        RequestIdempotencyContext.set("f1-assign-001");
        assignPort.assignPeriod(new AssignIncomePeriodCommand(fx.accountId(), created.id(), FinancialPeriodChoice.explicit(2026, 7)));
        assertThat(auditCount(fx.accountId(), "INCOME_PERIOD_ASSIGNED")).isEqualTo(before + 1);
        assertThatThrownBy(() -> {
            RequestIdempotencyContext.set("f1-assign-001");
            assignPort.assignPeriod(new AssignIncomePeriodCommand(fx.accountId(), created.id(), FinancialPeriodChoice.explicit(2026, 8)));
        }).hasMessageContaining("idempotency");

        // same value with a new key: nothing changes, nothing is audited
        assign(fx, created.id(), FinancialPeriodChoice.explicit(2026, 7));
        assertThat(auditCount(fx.accountId(), "INCOME_PERIOD_ASSIGNED")).isEqualTo(before + 1);

        assign(fx, created.id(), FinancialPeriodChoice.AUTO);
        assertThat(auditCount(fx.accountId(), "INCOME_PERIOD_CLEARED")).isEqualTo(1);
        var event = jdbc.queryForMap("SELECT previous_state_json::text AS prev, new_state_json::text AS next FROM audit_events WHERE account_id = ? AND event_type = 'INCOME_PERIOD_CLEARED'", fx.accountId());
        assertThat(event.get("prev").toString()).contains("2026-07");
        assertThat(event.get("next").toString()).contains("AUTO");
    }

    // ------------------------------------------------------------------------------------------ create / update / duplicate

    @Test
    void createUpdateAndDuplicateHandleThePeriodExplicitly() {
        Fx fx = fixture();
        IncomeResponse created = income(fx, "3000000.50", LocalDate.of(2026, 6, 28), FinancialPeriodChoice.explicit(2026, 7));
        assertThat(created.financialPeriod().source()).isEqualTo("EXPLICIT");
        assertThat(created.incomeDate()).isEqualTo(LocalDate.of(2026, 6, 28));

        // update without financialPeriod keeps the assignment (null means unchanged); changing the date does not move it
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        IncomeResponse kept = updateIncomePort.updateIncome(new UpdateIncomeCommand(fx.accountId(), created.id(), null, fx.catIncome(), "Editado", cop("3000000.50"), LocalDate.of(2026, 6, 29), null, null));
        assertThat(kept.financialPeriod().source()).isEqualTo("EXPLICIT");
        assertThat(kept.financialPeriod().month()).isEqualTo(7);
        assertThat(kept.incomeDate()).isEqualTo(LocalDate.of(2026, 6, 29));

        RequestIdempotencyContext.set(uniqueKey());
        IncomeResponse changed = updateIncomePort.updateIncome(new UpdateIncomeCommand(fx.accountId(), created.id(), null, fx.catIncome(), "Editado", cop("3000000.50"), LocalDate.of(2026, 6, 29), null, FinancialPeriodChoice.explicit(2026, 8)));
        assertThat(changed.financialPeriod().month()).isEqualTo(8);
        RequestIdempotencyContext.set(uniqueKey());
        IncomeResponse auto = updateIncomePort.updateIncome(new UpdateIncomeCommand(fx.accountId(), created.id(), null, fx.catIncome(), "Editado", cop("3000000.50"), LocalDate.of(2026, 6, 29), null, FinancialPeriodChoice.AUTO));
        assertThat(auto.financialPeriod().source()).isEqualTo("AUTO");
        assertThat(auto.amount()).isEqualByComparingTo("3000000.50");

        // a duplicate never inherits the assignment
        assign(fx, created.id(), FinancialPeriodChoice.explicit(2026, 9));
        RequestIdempotencyContext.set(uniqueKey());
        IncomeResponse copy = duplicateIncomePort.duplicateIncome(new DuplicateIncomeCommand(fx.accountId(), created.id(), LocalDate.of(2026, 7, 28), null, null));
        assertThat(copy.financialPeriod().source()).isEqualTo("AUTO");

        // invalid periods are rejected before touching the row
        assertCode(() -> FinancialPeriodChoice.explicit(2026, 13), "INCOME_PERIOD_INVALID");
        assertCode(() -> FinancialPeriodChoice.explicit(1999, 1), "INCOME_PERIOD_INVALID");
    }

    // ------------------------------------------------------------------------------------------ permissions and isolation

    @Test
    void permissionsFollowIncomeOwnershipAndAccountsAreIsolated() {
        Fx fx = fixture();
        IncomeResponse ownedByA = income(fx, "700000", LocalDate.of(2026, 6, 5), null);

        // member B is not the owner: forbidden, and nothing changes
        currentUser.set(fx.partB());
        RequestIdempotencyContext.set(uniqueKey());
        assertThatThrownBy(() -> assignPort.assignPeriod(new AssignIncomePeriodCommand(fx.accountId(), ownedByA.id(), FinancialPeriodChoice.explicit(2026, 7)))).hasMessageContaining("not allowed");
        assertThat(jdbc.queryForObject("SELECT assigned_period_year IS NULL FROM incomes WHERE id = ?", Boolean.class, ownedByA.id())).isTrue();

        // an account admin can
        asAdmin(fx, fx.partB());
        RequestIdempotencyContext.set(uniqueKey());
        assertThat(assignPort.assignPeriod(new AssignIncomePeriodCommand(fx.accountId(), ownedByA.id(), FinancialPeriodChoice.explicit(2026, 7))).financialPeriod().month()).isEqualTo(7);

        // another account's participant cannot see or touch it (not a member)
        currentUser.set(fx.otherPart());
        RequestIdempotencyContext.set(uniqueKey());
        assertThatThrownBy(() -> assignPort.assignPeriod(new AssignIncomePeriodCommand(fx.accountId(), ownedByA.id(), FinancialPeriodChoice.AUTO))).isInstanceOf(RuntimeException.class);
        // and an income id of another account is simply not found inside my account
        IncomeResponse foreign = foreignIncome(fx);
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        assertCode(() -> assignPort.assignPeriod(new AssignIncomePeriodCommand(fx.accountId(), foreign.id(), FinancialPeriodChoice.explicit(2026, 7))), "INCOME_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT assigned_period_year IS NULL FROM incomes WHERE id = ?", Boolean.class, foreign.id())).isTrue();
    }

    private IncomeResponse foreignIncome(Fx fx) {
        currentUser.set(fx.otherPart());
        long cat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, fx.otherAccountId(), "Otra" + System.nanoTime(), "otra" + System.nanoTime(), "INCOME", "ACTIVE");
        RequestIdempotencyContext.set(uniqueKey());
        return createIncomePort.createIncome(new CreateIncomeCommand(fx.otherAccountId(), null, cat, "Ingreso ajeno", cop("1000"), LocalDate.of(2026, 6, 5)));
    }

    // ------------------------------------------------------------------------------------------ bulk assignment

    @Test
    void bulkAssignmentIsAllOrNothingWithExactTotalsAndBoundedSize() {
        Fx fx = fixture();
        IncomeResponse a = income(fx, "100.10", LocalDate.of(2026, 6, 14), null);
        IncomeResponse b = income(fx, "200.20", LocalDate.of(2026, 6, 15), null);
        IncomeResponse c = income(fx, "300.30", LocalDate.of(2026, 7, 3), null);
        currentUser.set(fx.partA());

        RequestIdempotencyContext.set(uniqueKey());
        var result = assignPort.assignPeriods(new AssignIncomePeriodsCommand(fx.accountId(), List.of(a.id(), b.id(), c.id(), a.id()), FinancialPeriodChoice.explicit(2026, 8)));
        assertThat(result.updated()).isEqualTo(3);
        assertThat(result.totalAmount()).isEqualByComparingTo("600.60");
        assertThat(result.byPeriod()).hasSize(1);
        assertThat(result.byPeriod().getFirst().month()).isEqualTo(8);
        assertThat(result.byPeriod().getFirst().count()).isEqualTo(3);
        assertThat(ids(fx, 2026, 8, null, null)).containsExactlyInAnyOrder(a.id(), b.id(), c.id());
        assertThat(count("audit_events WHERE account_id = " + fx.accountId() + " AND event_type = 'INCOME_PERIOD_ASSIGNED'")).isEqualTo(3);

        // clearing reports the automatic periods the incomes fall back to
        RequestIdempotencyContext.set(uniqueKey());
        var cleared = assignPort.assignPeriods(new AssignIncomePeriodsCommand(fx.accountId(), List.of(a.id(), b.id(), c.id()), FinancialPeriodChoice.AUTO));
        assertThat(cleared.byPeriod()).extracting(p -> p.month()).containsExactly(6, 7);
        assertThat(cleared.totalAmount()).isEqualByComparingTo("600.60");

        // a cancelled income rejects the whole batch
        RequestIdempotencyContext.set(uniqueKey());
        cancelIncomePort.cancelIncome(fx.accountId(), c.id());
        RequestIdempotencyContext.set(uniqueKey());
        assertCode(() -> assignPort.assignPeriods(new AssignIncomePeriodsCommand(fx.accountId(), List.of(a.id(), b.id(), c.id()), FinancialPeriodChoice.explicit(2026, 9))), "INCOME_ALREADY_CANCELLED");
        assertThat(ids(fx, 2026, 9, null, null)).isEmpty();

        // a member cannot include somebody else's income: nothing is assigned
        currentUser.set(fx.partB());
        IncomeResponse ownedByB = incomeAsB(fx);
        RequestIdempotencyContext.set(uniqueKey());
        assertThatThrownBy(() -> assignPort.assignPeriods(new AssignIncomePeriodsCommand(fx.accountId(), List.of(ownedByB.id(), a.id()), FinancialPeriodChoice.explicit(2026, 9)))).hasMessageContaining("not allowed");
        assertThat(ids(fx, 2026, 9, null, null)).isEmpty();

        // an unknown or foreign id rejects everything
        long foreignId = foreignIncome(fx).id();
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        assertCode(() -> assignPort.assignPeriods(new AssignIncomePeriodsCommand(fx.accountId(), List.of(a.id(), foreignId), FinancialPeriodChoice.explicit(2026, 9))), "INCOME_NOT_FOUND");

        // size limits
        RequestIdempotencyContext.set(uniqueKey());
        assertCode(() -> assignPort.assignPeriods(new AssignIncomePeriodsCommand(fx.accountId(), List.of(), FinancialPeriodChoice.AUTO)), "INCOME_PERIOD_BATCH_EMPTY");
        List<Long> tooMany = new ArrayList<>();
        for (long i = 1; i <= 201; i++) tooMany.add(i);
        assertCode(() -> assignPort.assignPeriods(new AssignIncomePeriodsCommand(fx.accountId(), tooMany, FinancialPeriodChoice.AUTO)), "INCOME_PERIOD_BATCH_TOO_LARGE");
    }

    private IncomeResponse incomeAsB(Fx fx) {
        currentUser.set(fx.partB());
        RequestIdempotencyContext.set(uniqueKey());
        return createIncomePort.createIncome(new CreateIncomeCommand(fx.accountId(), null, fx.catIncome(), "Ingreso de B", cop("50"), LocalDate.of(2026, 6, 9)));
    }

    @Test
    void concurrentBulkAssignmentsLeaveEveryIncomeInOneCoherentPeriod() throws Exception {
        Fx fx = fixture();
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) ids.add(income(fx, "1000", LocalDate.of(2026, 6, 1 + i), null).id());
        List<Callable<Object>> calls = new ArrayList<>();
        for (int month = 1; month <= 6; month++) {
            int m = month;
            calls.add(() -> {
                currentUser.set(fx.partA());
                RequestIdempotencyContext.set(uniqueKey());
                return assignPort.assignPeriods(new AssignIncomePeriodsCommand(fx.accountId(), ids, FinancialPeriodChoice.explicit(2027, m)));
            });
        }
        raceAll(calls);
        var distinct = jdbc.queryForList("SELECT DISTINCT assigned_period_month FROM incomes WHERE id IN (" + String.join(",", ids.stream().map(String::valueOf).toList()) + ")");
        assertThat(distinct).as("all-or-nothing batches under the account lock leave one winner").hasSize(1);
        assertThat(count("incomes WHERE account_id = " + fx.accountId())).isEqualTo(6);
        assertThat(total("account_id = " + fx.accountId())).isEqualByComparingTo("10005000");
    }

    // ------------------------------------------------------------------------------------------ analytics: budget view vs cash

    @Test
    void budgetAnalysisUsesTheAssignedPeriodWhileCashKeepsTheReceivedDate() {
        Fx fx = fixture();
        IncomeResponse advanced = income(fx, "4000000.75", LocalDate.of(2026, 12, 14), null);
        assign(fx, advanced.id(), FinancialPeriodChoice.explicit(2027, 1));
        income(fx, "1000000", LocalDate.of(2027, 1, 20), null);
        currentUser.set(fx.partA());

        var january = monthlySummaryPort.getMonthlySummary(new MonthlyAnalyticsQuery(fx.accountId(), 2027, 1));
        assertThat(january.incomeBasis()).isEqualTo("ASSIGNED");
        assertThat(january.totalIncome()).isEqualByComparingTo("5000000.75");
        assertThat(january.assignedIncome()).isEqualByComparingTo("5000000.75");
        assertThat(january.receivedIncome()).isEqualByComparingTo("1000000");
        assertThat(january.netCashBalance()).as("cash follows the received date").isEqualByComparingTo("1000000");

        var received = monthlySummaryPort.getMonthlySummary(new MonthlyAnalyticsQuery(fx.accountId(), 2027, 1, null, null, IncomeBasis.RECEIVED));
        assertThat(received.incomeBasis()).isEqualTo("RECEIVED");
        assertThat(received.totalIncome()).isEqualByComparingTo("1000000");
        assertThat(received.netBalance()).isEqualByComparingTo("1000000");
        assertThat(received.assignedIncome()).isEqualByComparingTo("5000000.75");

        var december = monthlySummaryPort.getMonthlySummary(new MonthlyAnalyticsQuery(fx.accountId(), 2026, 12));
        assertThat(december.totalIncome()).isEqualByComparingTo("0");
        assertThat(december.receivedIncome()).isEqualByComparingTo("4000000.75");
        assertThat(december.netCashBalance()).isEqualByComparingTo("4000000.75");

        // the cash-flow summary (real cash) is by received date and ignores the assignment altogether
        var cash = analytics.getCashflowSummary(new CashflowSummaryQuery(fx.accountId(), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), null, null, null));
        assertThat(cash.totalIncome()).isEqualByComparingTo("4000000.75");
        // an assignment is not money: the same number of incomes and the same grand total before and after clearing
        BigDecimal before = total("account_id = " + fx.accountId());
        assign(fx, advanced.id(), FinancialPeriodChoice.AUTO);
        assertThat(total("account_id = " + fx.accountId())).isEqualByComparingTo(before);
    }

    @Test
    void dashboardCashSeriesAndSummaryStayConsistentWhateverTheAssignments() {
        Fx fx = fixture();
        cycleFrom(fx, 15, 2027, 2);
        IncomeResponse a = income(fx, "1000000.10", LocalDate.of(2026, 12, 10), null);
        IncomeResponse b = income(fx, "2000000.20", LocalDate.of(2026, 12, 20), null);
        IncomeResponse c = income(fx, "500000.30", LocalDate.of(2027, 1, 5), null);
        LocalDate from = LocalDate.of(2026, 11, 1), to = LocalDate.of(2027, 1, 31);
        Runnable verify = () -> {
            var summary = analytics.getCashflowSummary(new CashflowSummaryQuery(fx.accountId(), from, to, null, null, null));
            var monthly = analytics.getCashflow(fx.accountId(), from, to, com.easyfinance.analytics.application.query.CashflowGroupBy.MONTH, null);
            BigDecimal series = monthly.stream().map(i -> i.totalIncome()).reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(series).as("series by month = summary").isEqualByComparingTo(summary.totalIncome());
            // the fixture income (2026-05-02) is outside the window: only the three created here, by received date
            assertThat(summary.totalIncome()).isEqualByComparingTo("3500000.60");
        };
        verify.run();
        assign(fx, a.id(), FinancialPeriodChoice.explicit(2027, 3));
        assign(fx, c.id(), FinancialPeriodChoice.explicit(2026, 11));
        verify.run();
        assign(fx, b.id(), FinancialPeriodChoice.explicit(2026, 9));
        verify.run();
    }

    // ------------------------------------------------------------------------------------------ export / import

    @Test
    void exportCarriesTheAssignmentAndImportReadsItBackWithoutInference() throws Exception {
        Fx fx = fixture();
        asAdmin(fx, fx.partA());
        IncomeResponse explicit = income(fx, "1500000.45", LocalDate.of(2026, 12, 14), null);
        assign(fx, explicit.id(), FinancialPeriodChoice.explicit(2027, 1));
        income(fx, "800000", LocalDate.of(2026, 12, 20), null);

        currentUser.set(fx.partA());
        byte[] file = exportService.export(fx.accountId(), "incomes", 2027, 1).content();
        List<List<String>> rows = sheet(file);
        assertThat(rows.getFirst()).containsSubsequence("Fecha (yyyy-MM-dd)", "Descripcion", "Categoria", "Monto", "Participante", "Estado", "Anio periodo", "Mes periodo");
        assertThat(rows).as("header + the income assigned to 2027-01 although received in December").hasSize(2);
        assertThat(rows.get(1).get(0)).contains("2026-12-14");
        assertThat(rows.get(1).get(6)).isEqualTo("2027");
        assertThat(rows.get(1).get(7)).isEqualTo("1");

        List<List<String>> december = sheet(exportService.export(fx.accountId(), "incomes", 2026, 12).content());
        assertThat(december).as("header + the automatic income only; the assigned one is exported under its period").hasSize(2);
        assertThat(december.get(1).get(6)).isEmpty();

        List<List<String>> everything = sheet(exportService.export(fx.accountId(), "incomes", null, null).content());
        assertThat(everything).hasSize(4); // fixture income + 2

        // import: complete pair = explicit, empty pair = automatic, half or invalid pair = row error, old templates (no columns) still work
        long before = count("incomes WHERE account_id = " + fx.accountId());
        byte[] upload = workbook(
                new String[]{"2026-11-10", "Con periodo", "%CAT%", "100000", "", "", "2026", "12"},
                new String[]{"2026-11-11", "Sin periodo", "%CAT%", "200000", "", "", "", ""},
                new String[]{"2026-11-12", "Solo anio", "%CAT%", "300000", "", "", "2026", ""},
                new String[]{"2026-11-13", "Mes invalido", "%CAT%", "400000", "", "", "2026", "13"},
                new String[]{"2026-11-14", "Texto", "%CAT%", "500000", "", "", "dos mil", "1"}, fx);
        ImportBatchView preview = importPreview(fx, upload);
        assertThat(preview.rows()).extracting(r -> r.valid()).containsExactly(true, true, false, false, false);
        assertThat(preview.rows().getFirst().values().get("Año periodo")).isEqualTo("2026");
        assertThat(count("incomes WHERE account_id = " + fx.accountId())).as("preview writes nothing").isEqualTo(before);
        assertThatThrownBy(() -> importConfirm(fx, preview, false)).hasMessageContaining("fila(s) con errores");
        assertThat(count("incomes WHERE account_id = " + fx.accountId())).as("a file with errors imports nothing").isEqualTo(before);

        byte[] good = workbook(
                new String[]{"2026-11-10", "Con periodo", "%CAT%", "100000.25", "", "", "2026", "12"},
                new String[]{"2026-11-11", "Sin periodo", "%CAT%", "200000", "", "", "", ""}, fx);
        assertThat(importConfirm(fx, importPreview(fx, good), false).result().imported()).isEqualTo(2);
        var imported = jdbc.queryForList("SELECT description, income_date, assigned_period_year, assigned_period_month, amount FROM incomes WHERE account_id = ? AND description IN ('Con periodo','Sin periodo') ORDER BY description", fx.accountId());
        assertThat(imported.get(0).get("assigned_period_year")).isEqualTo(2026);
        assertThat(imported.get(0).get("assigned_period_month")).isEqualTo(12);
        assertThat(imported.get(0).get("income_date").toString()).isEqualTo("2026-11-10");
        assertThat((BigDecimal) imported.get(0).get("amount")).isEqualByComparingTo("100000.25");
        assertThat(imported.get(1).get("assigned_period_year")).isNull();

        byte[] legacy = workbookLegacy(new String[]{"2026-11-20", "Plantilla anterior", "%CAT%", "1000"}, fx);
        assertThat(importConfirm(fx, importPreview(fx, legacy), false).result().imported()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT assigned_period_year IS NULL FROM incomes WHERE account_id = ? AND description = 'Plantilla anterior'", Boolean.class, fx.accountId())).isTrue();
    }

    private ImportBatchView importPreview(Fx fx, byte[] content) {
        currentUser.set(fx.partA());
        return importBatchPort.preview(new ImportBatchPort.PreviewCommand(fx.accountId(), ImportType.INCOMES, "ingresos.xlsx", content.length, content));
    }

    private ImportBatchView importConfirm(Fx fx, ImportBatchView preview, boolean omitInvalid) {
        currentUser.set(fx.partA());
        return importBatchPort.confirm(new ImportBatchPort.ConfirmCommand(fx.accountId(), ImportType.INCOMES, preview.batchId(), false, omitInvalid, "it-key-" + preview.batchId() + "-" + omitInvalid));
    }

    private String categoryName(Fx fx) {
        return jdbc.queryForObject("SELECT name FROM categories WHERE id = ?", String.class, fx.catIncome());
    }

    private byte[] workbook(Object... rowsAndFx) throws Exception {
        return build(new String[]{"Fecha (yyyy-MM-dd)", "Descripcion", "Categoria", "Monto", "Participante", "Estado", "Anio periodo", "Mes periodo"}, rowsAndFx);
    }

    private byte[] workbookLegacy(Object... rowsAndFx) throws Exception {
        return build(new String[]{"Fecha (yyyy-MM-dd)", "Descripcion", "Categoria", "Monto", "Participante", "Estado"}, rowsAndFx);
    }

    private byte[] build(String[] headers, Object... rowsAndFx) throws Exception {
        Fx fx = (Fx) rowsAndFx[rowsAndFx.length - 1];
        String category = categoryName(fx);
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Ingresos");
            Row h = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) h.createCell(i).setCellValue(headers[i]);
            for (int r = 0; r < rowsAndFx.length - 1; r++) {
                String[] values = (String[]) rowsAndFx[r];
                Row row = sheet.createRow(r + 1);
                for (int c = 0; c < values.length && c < headers.length; c++) {
                    String value = values[c].replace("%CAT%", category);
                    if (!value.isEmpty()) row.createCell(c).setCellValue(value);
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    private List<List<String>> sheet(byte[] content) throws Exception {
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(content))) {
            Sheet sheet = wb.getSheetAt(0);
            org.apache.poi.ss.usermodel.DataFormatter formatter = new org.apache.poi.ss.usermodel.DataFormatter();
            List<List<String>> rows = new ArrayList<>();
            for (int i = 0; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                List<String> values = new ArrayList<>();
                for (int c = 0; c < 8; c++) values.add(row == null || row.getCell(c) == null ? "" : formatter.formatCellValue(row.getCell(c)));
                rows.add(values);
            }
            return rows;
        }
    }
}
