package com.easyfinance.periods;

import com.easyfinance.analytics.application.port.in.GetBudgetSummaryPort;
import com.easyfinance.analytics.application.port.in.GetCashflowPort;
import com.easyfinance.analytics.application.port.in.GetMonthlySummaryPort;
import com.easyfinance.analytics.application.query.CashflowGroupBy;
import com.easyfinance.analytics.application.query.CashflowQuery;
import com.easyfinance.analytics.application.query.MonthlyAnalyticsQuery;
import com.easyfinance.analytics.application.response.CashflowResponse;
import com.easyfinance.analytics.application.response.MonthlySummaryResponse;
import com.easyfinance.budgets.application.command.DuplicateBudgetCommand;
import com.easyfinance.budgets.application.command.CreateAnnualBudgetCommand;
import com.easyfinance.budgets.application.command.CreateAnnualSubBudgetBaseCommand;
import com.easyfinance.budgets.application.port.in.CreateAnnualBudgetPort;
import com.easyfinance.budgets.application.command.UpsertBudgetCommand;
import com.easyfinance.budgets.application.port.in.BudgetCycleAdaptationPort;
import com.easyfinance.budgets.application.port.in.DuplicateBudgetPort;
import com.easyfinance.budgets.application.port.in.GetBudgetPort;
import com.easyfinance.budgets.application.port.in.UpsertBudgetPort;
import com.easyfinance.budgets.application.response.BudgetResponse;
import com.easyfinance.budgets.application.response.CycleAdaptationProposalResponse;
import com.easyfinance.budgets.domain.model.BudgetStatus;
import com.easyfinance.periods.application.command.PeriodCommands.ListPeriods;
import com.easyfinance.periods.application.command.PeriodCommands.ResolvePeriod;
import com.easyfinance.periods.application.command.PeriodCommands.SetPeriodConfig;
import com.easyfinance.periods.application.port.in.PeriodPorts.PeriodConfigPort;
import com.easyfinance.periods.application.port.in.PeriodPorts.PeriodQueryPort;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.expenses.application.command.CreateInstallmentExpenseCommand;
import com.easyfinance.expenses.application.port.in.CreateInstallmentExpensePort;
import com.easyfinance.debts.application.command.CreateManualDebtCommand;
import com.easyfinance.debts.application.command.RegisterCapitalMovementCommand;
import com.easyfinance.debts.application.command.UpdateDebtBudgetPlanCommand;
import com.easyfinance.debts.application.port.in.CancelCapitalMovementPort;
import com.easyfinance.debts.application.port.in.CreateManualDebtPort;
import com.easyfinance.debts.application.port.in.RegisterCapitalMovementPort;
import com.easyfinance.debts.application.port.in.UpdateDebtBudgetPlanPort;
import com.easyfinance.debts.domain.model.CapitalMovementDatePrecision;
import com.easyfinance.debts.domain.model.CapitalMovementCashEffect;
import com.easyfinance.debts.domain.model.CapitalMovementType;
import com.easyfinance.debts.domain.model.DebtInterestPeriod;
import com.easyfinance.debts.domain.model.DebtRepaymentMode;
import com.easyfinance.shared.domain.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Target scenario of account 1 (cycle day 15 effective 2027-01, business date 2026-12-10) end to end on PostgreSQL. */
class PeriodsFlowIT extends PeriodsITSupport {

    @Autowired PeriodConfigPort config;
    @Autowired PeriodQueryPort periods;
    @Autowired UpsertBudgetPort upsert;
    @Autowired GetBudgetPort getBudget;
    @Autowired DuplicateBudgetPort duplicate;
    @Autowired BudgetCycleAdaptationPort proposal;
    @Autowired GetMonthlySummaryPort monthly;
    @Autowired GetCashflowPort cashflow;
    @Autowired GetBudgetSummaryPort budgetSummary;
    @Autowired CreateInstallmentExpensePort installments;
    @Autowired CreateManualDebtPort createDebt;
    @Autowired UpdateDebtBudgetPlanPort updateDebtPlan;
    @Autowired CreateAnnualBudgetPort createAnnualBudget;
    @Autowired RegisterCapitalMovementPort registerCapitalMovement;
    @Autowired CancelCapitalMovementPort cancelCapitalMovement;

    private static LocalDate d(String s) {
        return LocalDate.parse(s);
    }

    private void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }

    private BudgetResponse budget(Fx fx, int year, int month) {
        currentUser.as(fx.admin());
        return upsert.upsertBudget(new UpsertBudgetCommand(fx.accountId(), year, month, "B " + year + "-" + month, BudgetStatus.ACTIVE));
    }

    @Test
    void targetScenarioConfigurationAndResolution() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        var view = config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1));
        assertThat(view.pendingConfig().cycleStartDay()).isEqualTo(15);

        var dec = periods.resolve(new ResolvePeriod(fx.accountId(), 2026, 12, null, null, null));
        assertThat(dec.start()).isEqualTo(d("2026-12-01"));
        assertThat(dec.end()).isEqualTo(d("2026-12-14"));
        var jan = periods.resolve(new ResolvePeriod(fx.accountId(), 2027, 1, null, null, null));
        assertThat(jan.start()).isEqualTo(d("2026-12-15"));
        assertThat(jan.end()).isEqualTo(d("2027-01-14"));
        var feb = periods.resolve(new ResolvePeriod(fx.accountId(), 2027, 2, null, null, null));
        assertThat(feb.start()).isEqualTo(d("2027-01-15"));
        assertThat(feb.end()).isEqualTo(d("2027-02-14"));
        assertThat(periods.list(new ListPeriods(fx.accountId(), 3, null, null, 2027, 2))).hasSize(3);

        // persisted: re-reading shows the same, and the same PUT is idempotent (no second row, no second audit)
        config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, fx.accountId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ? AND event_type = 'ACCOUNT_PERIOD_CONFIG_SET'", Integer.class, fx.accountId())).isEqualTo(1);

        // replacement of the pending one
        config.set(new SetPeriodConfig(fx.accountId(), 20, 2027, 2));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, fx.accountId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ? AND event_type = 'ACCOUNT_PERIOD_CONFIG_REPLACED'", Integer.class, fx.accountId())).isEqualTo(1);
    }

    @Test
    void debtPlanningUsesRealCycleOperationsAndReactivationWithoutDuplicates() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        long category = category(fx.accountId(), "EXPENSE");
        config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1));
        clock.today.set(d("2026-12-20"));
        budget(fx, 2027, 1); // 2026-12-15 .. 2027-01-14
        budget(fx, 2027, 2); // 2027-01-15 .. 2027-02-14

        var manual = createDebt.createManualDebt(new CreateManualDebtCommand(
                fx.accountId(), fx.admin(), "Manual cycle debt", "integration", Money.cop(new java.math.BigDecimal("3000")), 3,
                Money.cop(new java.math.BigDecimal("1000")), d("2026-12-22"), null, null, null, DebtRepaymentMode.STANDARD,
                null, null, null, null, null, false, null));
        updateDebtPlan.updateDebtBudgetPlan(new UpdateDebtBudgetPlanCommand(fx.accountId(), manual.id(), true, category));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts WHERE account_id = ? AND debt_id = ? AND status <> 'CANCELLED'", Integer.class,
                fx.accountId(), manual.id())).isEqualTo(3);

        updateDebtPlan.updateDebtBudgetPlan(new UpdateDebtBudgetPlanCommand(fx.accountId(), manual.id(), false, null));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts WHERE account_id = ? AND debt_id = ? AND status = 'CANCELLED'", Integer.class,
                fx.accountId(), manual.id())).isEqualTo(3);
        updateDebtPlan.updateDebtBudgetPlan(new UpdateDebtBudgetPlanCommand(fx.accountId(), manual.id(), true, category));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts WHERE account_id = ? AND debt_id = ? AND status <> 'CANCELLED'", Integer.class,
                fx.accountId(), manual.id())).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sub_budgets WHERE account_id = ? AND debt_id = ?", Integer.class,
                fx.accountId(), manual.id())).isEqualTo(3);

        var interestOnly = createDebt.createManualDebt(new CreateManualDebtCommand(
                fx.accountId(), fx.admin(), "Interest cycle debt", "integration", Money.cop(new java.math.BigDecimal("50000000")), null,
                null, d("2026-12-22"), null, null, null, DebtRepaymentMode.INTEREST_ONLY,
                new java.math.BigDecimal("0.01"), DebtInterestPeriod.MONTHLY, d("2026-12-22"),
                d("2026-12-22"), CapitalMovementDatePrecision.EXACT, false, null));
        updateDebtPlan.updateDebtBudgetPlan(new UpdateDebtBudgetPlanCommand(fx.accountId(), interestOnly.id(), true, category));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts WHERE account_id = ? AND debt_id = ? AND status <> 'CANCELLED'", Integer.class,
                fx.accountId(), interestOnly.id())).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT SUM(expected_amount) FROM budget_impacts WHERE account_id = ? AND debt_id = ? AND status <> 'CANCELLED'", java.math.BigDecimal.class,
                fx.accountId(), interestOnly.id())).isEqualByComparingTo("1500000");

        var movement = registerCapitalMovement.registerCapitalMovement(new RegisterCapitalMovementCommand(
                fx.accountId(), interestOnly.id(), CapitalMovementType.ADDITIONAL_DISBURSEMENT, Money.cop(new java.math.BigDecimal("10000000")),
                d("2026-12-20"), CapitalMovementDatePrecision.EXACT, CapitalMovementCashEffect.NONE,
                "integration", "cycle-capital-001")).movement();
        assertThat(jdbc.queryForObject("SELECT SUM(expected_amount) FROM budget_impacts WHERE account_id = ? AND debt_id = ? AND status <> 'CANCELLED'", java.math.BigDecimal.class,
                fx.accountId(), interestOnly.id())).isEqualByComparingTo("1800000");
        cancelCapitalMovement.cancelCapitalMovement(fx.accountId(), interestOnly.id(), movement.id());
        assertThat(jdbc.queryForObject("SELECT SUM(expected_amount) FROM budget_impacts WHERE account_id = ? AND debt_id = ? AND status <> 'CANCELLED'", java.math.BigDecimal.class,
                fx.accountId(), interestOnly.id())).isEqualByComparingTo("1500000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts WHERE account_id = ? AND debt_id = ? AND status <> 'CANCELLED'", Integer.class,
                fx.accountId(), interestOnly.id())).isEqualTo(3);
    }

    @Test
    void annualBudgetReuses2027MonthsMaterializedByMortgageAndVictorLoan() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        long category = category(fx.accountId(), "EXPENSE");

        var mortgage = createDebt.createManualDebt(new CreateManualDebtCommand(
                fx.accountId(), fx.admin(), "Crédito hipotecario", "2027 planning", Money.cop(new java.math.BigDecimal("20400000")), 12,
                Money.cop(new java.math.BigDecimal("1700000")), d("2027-01-10"), null, null, null, DebtRepaymentMode.STANDARD,
                null, null, null, null, null, false, null));
        var victor = createDebt.createManualDebt(new CreateManualDebtCommand(
                fx.accountId(), fx.admin(), "Préstamo don Víctor", "2027 planning", Money.cop(new java.math.BigDecimal("6000000")), null,
                null, d("2027-01-10"), null, null, null, DebtRepaymentMode.INTEREST_ONLY,
                new java.math.BigDecimal("0.01"), DebtInterestPeriod.MONTHLY, d("2027-01-10"), d("2027-01-10"),
                CapitalMovementDatePrecision.EXACT, false, null));
        updateDebtPlan.updateDebtBudgetPlan(new UpdateDebtBudgetPlanCommand(fx.accountId(), mortgage.id(), true, category));
        updateDebtPlan.updateDebtBudgetPlan(new UpdateDebtBudgetPlanCommand(fx.accountId(), victor.id(), true, category));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ? AND year = 2027", Integer.class, fx.accountId())).isEqualTo(12);
        int budgetsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ?", Integer.class, fx.accountId());
        int impactsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts WHERE account_id = ? AND status <> 'CANCELLED'", Integer.class, fx.accountId());

        var response = createAnnualBudget.createAnnualBudget(new CreateAnnualBudgetCommand(
                fx.accountId(), 2027, "Presupuesto 2027", BudgetStatus.ACTIVE,
                List.of(new CreateAnnualSubBudgetBaseCommand("Mercado", category, Money.cop(new java.math.BigDecimal("800000")), fx.member()))
        ));

        assertThat(response.createdMonthCount()).isZero();
        assertThat(response.reusedMonthCount()).isEqualTo(12);
        assertThat(response.message()).contains("0 meses creados y 12 reutilizados");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ?", Integer.class, fx.accountId())).isEqualTo(budgetsBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts WHERE account_id = ? AND status <> 'CANCELLED'", Integer.class, fx.accountId())).isEqualTo(impactsBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sub_budgets WHERE account_id = ? AND source_type = 'MANUAL' AND name = 'Mercado'", Integer.class, fx.accountId())).isEqualTo(12);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sub_budgets WHERE account_id = ? AND source_type = 'MANUAL' AND name = 'Mercado' AND participant_id = ?", Integer.class, fx.accountId(), fx.member())).isEqualTo(12);
        assertThat(jdbc.queryForObject("SELECT repayment_mode FROM debts WHERE id = ?", String.class, victor.id())).isEqualTo("INTEREST_ONLY");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts WHERE account_id = ? AND debt_id IN (?, ?) AND period_year = 2027 AND status <> 'CANCELLED'", Integer.class, fx.accountId(), mortgage.id(), victor.id())).isEqualTo(24);

        var repeated = createAnnualBudget.createAnnualBudget(new CreateAnnualBudgetCommand(
                fx.accountId(), 2027, "Presupuesto 2027", BudgetStatus.ACTIVE,
                List.of(new CreateAnnualSubBudgetBaseCommand("Mercado", category, Money.cop(new java.math.BigDecimal("999999")), fx.member()))
        ));
        assertThat(repeated.createdMonthCount()).isZero();
        assertThat(repeated.preservedSubBudgetCount()).isEqualTo(12);
        assertThat(repeated.preservedSubBudgetDifferentAmountCount()).isEqualTo(12);
        assertThat(repeated.message()).contains("12 con importe diferente al solicitado");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sub_budgets WHERE account_id = ? AND source_type = 'MANUAL' AND name = 'Mercado'", Integer.class, fx.accountId())).isEqualTo(12);
        assertThat(jdbc.queryForObject("SELECT MIN(planned_amount) FROM sub_budgets WHERE account_id = ? AND source_type = 'MANUAL' AND name = 'Mercado'", java.math.BigDecimal.class, fx.accountId())).isEqualByComparingTo("800000");
    }

    @Test
    void securityAndIsolation() {
        Fx fx = fixture();
        currentUser.as(fx.member());
        assertThat(config.get(fx.accountId()).mode()).isEqualTo("CALENDAR_MONTH");
        assertThatThrownBy(() -> config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1))).isInstanceOf(com.easyfinance.shared.domain.ForbiddenOperationException.class);

        currentUser.as(fx.outsider());
        assertThatThrownBy(() -> config.get(fx.accountId())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> periods.list(new ListPeriods(fx.accountId(), 3, null, null, null, null))).isInstanceOf(NotFoundException.class);

        // the outsider configures only their own account: no cross-account effect
        config.set(new SetPeriodConfig(fx.otherAccountId(), 10, 2027, 2));
        currentUser.as(fx.admin());
        assertThat(config.get(fx.accountId()).pendingConfig()).isNull();
        assertThat(config.get(fx.accountId()).mode()).isEqualTo("CALENDAR_MONTH");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, fx.accountId())).isZero();
    }

    @Test
    void settingTheConfigurationNeverModifiesBudgetsOrTransactions() {
        Fx fx = fixture();
        long cat = category(fx.accountId(), "INCOME");
        income(fx.accountId(), cat, fx.admin(), 100, "2026-12-14");
        budget(fx, 2026, 12);
        budget(fx, 2027, 1);
        String budgetsBefore = jdbc.queryForList("SELECT * FROM budgets WHERE account_id = ? ORDER BY id", fx.accountId()).toString();
        String incomesBefore = jdbc.queryForList("SELECT * FROM incomes WHERE account_id = ? ORDER BY id", fx.accountId()).toString();

        config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1));

        assertThat(jdbc.queryForList("SELECT * FROM budgets WHERE account_id = ? ORDER BY id", fx.accountId()).toString()).isEqualTo(budgetsBefore);
        assertThat(jdbc.queryForList("SELECT * FROM incomes WHERE account_id = ? ORDER BY id", fx.accountId()).toString()).isEqualTo(incomesBefore);
    }

    @Test
    void pastEffectivityIsRejectedWithTheFixedClock() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        assertCode(() -> config.set(new SetPeriodConfig(fx.accountId(), 15, 2026, 12)), "PERIOD_CONFIG_EFFECTIVE_IN_PAST");
        assertCode(() -> config.set(new SetPeriodConfig(fx.accountId(), 15, 2026, 6)), "PERIOD_CONFIG_EFFECTIVE_IN_PAST");
    }

    @Test
    void calendarModeBudgetsAreTheCalendarMonth() {
        Fx fx = fixture();
        BudgetResponse b = budget(fx, 2028, 2);
        assertThat(b.periodType()).isEqualTo("CALENDAR_MONTH");
        assertThat(b.periodStart()).isEqualTo(d("2028-02-01"));
        assertThat(b.periodEnd()).isEqualTo(d("2028-02-29"));
        assertThat(b.transition()).isFalse();
        assertThat(getBudget.getBudget(fx.accountId(), 2028, 2).budget().periodEnd()).isEqualTo(d("2028-02-29"));
    }

    @Test
    void cycleBudgetsAreCreatedWithTheOperativeSnapshotAndNeverOverlap() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1));

        BudgetResponse dec = budget(fx, 2026, 12);
        assertThat(dec.periodType()).isEqualTo("FINANCIAL_CYCLE");
        assertThat(dec.periodStart()).isEqualTo(d("2026-12-01"));
        assertThat(dec.periodEnd()).isEqualTo(d("2026-12-14"));
        assertThat(dec.transition()).isTrue();
        BudgetResponse jan = budget(fx, 2027, 1);
        assertThat(jan.periodStart()).isEqualTo(d("2026-12-15"));
        assertThat(jan.periodEnd()).isEqualTo(d("2027-01-14"));
        BudgetResponse feb = budget(fx, 2027, 2);
        assertThat(feb.periodStart()).isEqualTo(d("2027-01-15"));
        assertThat(feb.periodEnd()).isEqualTo(d("2027-02-14"));

        // snapshot is immutable: re-upserting returns the same range
        assertThat(budget(fx, 2027, 1).periodStart()).isEqualTo(d("2026-12-15"));
        // an explicit, different type than the stored one is a conflict
        assertThatThrownBy(() -> upsert.upsertBudget(new UpsertBudgetCommand(fx.accountId(), 2027, 1, "x", BudgetStatus.ACTIVE, PeriodType.CALENDAR_MONTH)))
                .isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo("BUDGET_PERIOD_TYPE_CONFLICT"));

        // duplicating forward uses the operative period of the target
        currentUser.as(fx.admin());
        var dup = duplicate.duplicateBudget(new DuplicateBudgetCommand(fx.accountId(), 2027, 2, 2027, 3, "dup"));
        assertThat(dup.budget().periodStart()).isEqualTo(d("2027-02-15"));
        assertThat(dup.budget().periodEnd()).isEqualTo(d("2027-03-14"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ?", Integer.class, fx.accountId())).isEqualTo(4);
    }

    @Test
    void legacyCalendarBudgetOverlappingANewCycleIsRejectedWithoutTouchingIt() {
        Fx fx = fixture();
        budget(fx, 2027, 1); // calendar 01-01..01-31 created before the configuration
        currentUser.as(fx.admin());
        config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1));
        // the feb cycle is 01-15..02-14, which overlaps the calendar January budget
        assertCode(() -> budget(fx, 2027, 2), "BUDGET_PERIOD_OVERLAP");
        assertThat(jdbc.queryForObject("SELECT period_end FROM budgets WHERE account_id = ? AND year = 2027 AND month = 1", java.sql.Date.class, fx.accountId()).toLocalDate()).isEqualTo(d("2027-01-31"));
    }

    @Test
    void adaptationProposalIsReadOnlyAndDescribesTheChange() {
        Fx fx = fixture();
        budget(fx, 2026, 12);
        budget(fx, 2027, 1);
        budget(fx, 2027, 2);
        String before = jdbc.queryForList("SELECT * FROM budgets WHERE account_id = ? ORDER BY id", fx.accountId()).toString();
        long audits = jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Long.class, fx.accountId());

        currentUser.as(fx.admin());
        CycleAdaptationProposalResponse p = proposal.propose(fx.accountId(), 15, 2027, 1);

        assertThat(p.items()).extracting(CycleAdaptationProposalResponse.Item::month).contains(12, 1, 2);
        var jan = p.items().stream().filter(i -> i.year() == 2027 && i.month() == 1).findFirst().orElseThrow();
        assertThat(jan.proposedStart()).isEqualTo(d("2026-12-15"));
        assertThat(jan.proposedEnd()).isEqualTo(d("2027-01-14"));
        assertThat(jan.currentStart()).isEqualTo(d("2027-01-01"));
        assertThat(jan.suggestedAction()).isEqualTo("REPLACE_EMPTY");
        assertThat(jdbc.queryForList("SELECT * FROM budgets WHERE account_id = ? ORDER BY id", fx.accountId()).toString()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Long.class, fx.accountId())).isEqualTo(audits);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, fx.accountId())).isZero();
        assertCode(() -> proposal.propose(fx.accountId(), 29, 2027, 1), "PERIOD_CONFIG_INVALID_DAY");
    }

    @Test
    void analyticsKeepCalendarParityAndReadTheCycleWhenAsked() {
        Fx fx = fixture();
        long cat = category(fx.accountId(), "INCOME");
        income(fx.accountId(), cat, fx.admin(), 100, "2026-12-14");
        income(fx.accountId(), cat, fx.admin(), 200, "2026-12-15");
        income(fx.accountId(), cat, fx.admin(), 400, "2027-01-14");
        income(fx.accountId(), cat, fx.admin(), 800, "2027-01-15");
        currentUser.as(fx.admin());
        config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1));

        // default (no periodType) = calendar month, unchanged by the configuration
        MonthlySummaryResponse calendar = monthly.getMonthlySummary(new MonthlyAnalyticsQuery(fx.accountId(), 2027, 1, null, null, com.easyfinance.income.application.query.IncomeBasis.RECEIVED)); // this test protects window parity by RECEIVED date
        assertThat(calendar.totalIncome()).isEqualByComparingTo("1200"); // 01-14 + 01-15
        assertThat(calendar.periodType()).isEqualTo("CALENDAR_MONTH");
        assertThat(calendar.periodStart()).isEqualTo(d("2027-01-01"));
        assertThat(calendar.periodEnd()).isEqualTo(d("2027-01-31"));

        MonthlySummaryResponse cycle = monthly.getMonthlySummary(new MonthlyAnalyticsQuery(fx.accountId(), 2027, 1, PeriodType.FINANCIAL_CYCLE, null, com.easyfinance.income.application.query.IncomeBasis.RECEIVED));
        assertThat(cycle.totalIncome()).isEqualByComparingTo("600"); // 12-15 .. 01-14
        assertThat(cycle.periodType()).isEqualTo("FINANCIAL_CYCLE");
        assertThat(cycle.periodStart()).isEqualTo(d("2026-12-15"));
        assertThat(cycle.periodEnd()).isEqualTo(d("2027-01-14"));

        MonthlySummaryResponse retro = monthly.getMonthlySummary(new MonthlyAnalyticsQuery(fx.accountId(), 2027, 1, PeriodType.RETROSPECTIVE_CYCLE, 15, com.easyfinance.income.application.query.IncomeBasis.RECEIVED));
        assertThat(retro.totalIncome()).isEqualByComparingTo("600");
        assertThat(retro.cycleStartDay()).isEqualTo(15);

        CashflowResponse byCycle = cashflow.getCashflow(new CashflowQuery(fx.accountId(), d("2026-12-01"), d("2027-02-14"), CashflowGroupBy.CYCLE, null, null, null, com.easyfinance.income.application.query.IncomeBasis.RECEIVED)); // protects cycle cuts by received date
        assertThat(byCycle.items()).hasSize(3);
        assertThat(byCycle.items().get(0).periodStart()).isEqualTo(d("2026-12-01"));
        assertThat(byCycle.items().get(0).periodEnd()).isEqualTo(d("2026-12-14"));
        assertThat(byCycle.items().get(0).totalIncome()).isEqualByComparingTo("100");
        assertThat(byCycle.items().get(1).totalIncome()).isEqualByComparingTo("600");
        assertThat(byCycle.items().get(2).totalIncome()).isEqualByComparingTo("800");

        CashflowResponse byMonth = cashflow.getCashflow(new CashflowQuery(fx.accountId(), d("2026-12-01"), d("2027-01-31"), CashflowGroupBy.MONTH, null));
        assertThat(byMonth.periodType()).isEqualTo("CALENDAR_MONTH");
        assertThat(byMonth.items()).hasSize(2);
        assertThat(byMonth.items().get(0).totalIncome()).isEqualByComparingTo("300");
        assertThat(byMonth.items().get(1).totalIncome()).isEqualByComparingTo("1200");
    }

    @Test
    void cycleCashflowOfACalendarAccountEqualsTheMonthGrouping() {
        Fx fx = fixture();
        long cat = category(fx.accountId(), "INCOME");
        income(fx.accountId(), cat, fx.admin(), 100, "2026-10-31");
        income(fx.accountId(), cat, fx.admin(), 200, "2026-11-01");
        income(fx.accountId(), cat, fx.admin(), 400, "2026-11-30");
        currentUser.as(fx.admin());
        var cycle = cashflow.getCashflow(new CashflowQuery(fx.accountId(), d("2026-10-01"), d("2026-11-30"), CashflowGroupBy.CYCLE, null, null, null, com.easyfinance.income.application.query.IncomeBasis.RECEIVED)); // protects cycle cuts by received date
        var month = cashflow.getCashflow(new CashflowQuery(fx.accountId(), d("2026-10-01"), d("2026-11-30"), CashflowGroupBy.MONTH, null));
        assertThat(cycle.items()).extracting(i -> i.totalIncome().intValue()).isEqualTo(month.items().stream().map(i -> i.totalIncome().intValue()).toList());
        assertThat(cycle.items()).extracting(i -> i.totalIncome().intValue()).containsExactly(100, 600);
    }

    @Test
    void budgetExecutionUsesTheSnapshotRange() {
        Fx fx = fixture();
        long cat = category(fx.accountId(), "EXPENSE");
        long pm = paymentMethod(fx.accountId());
        currentUser.as(fx.admin());
        config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1));
        BudgetResponse jan = budget(fx, 2027, 1); // 12-15 .. 01-14
        jdbc.update("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, planned_currency, spent_amount, spent_currency, status, source_type) VALUES (?,?,?,?,?,?,?,?,?,?)",
                fx.accountId(), jan.id(), cat, "Food", 1000, "COP", 0, "COP", "ACTIVE", "MANUAL");
        expense(fx.accountId(), cat, pm, fx.admin(), 100, "2026-12-14"); // outside (belongs to the transition budget)
        expense(fx.accountId(), cat, pm, fx.admin(), 200, "2026-12-15"); // inside
        expense(fx.accountId(), cat, pm, fx.admin(), 400, "2027-01-14"); // inside
        expense(fx.accountId(), cat, pm, fx.admin(), 800, "2027-01-15"); // outside

        var detail = getBudget.getBudget(fx.accountId(), 2027, 1);
        assertThat(detail.subBudgets()).hasSize(1);
        assertThat(detail.subBudgets().get(0).spentAmount()).isEqualByComparingTo("600");
    }

    @Test
    void installmentImpactsGoToTheBudgetWhoseSnapshotContainsTheDueDate() {
        Fx fx = fixture();
        long cat = category(fx.accountId(), "EXPENSE");
        long card = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class,
                fx.accountId(), "Card" + System.nanoTime(), "card" + System.nanoTime(), "CREDIT_CARD", "ACTIVE");
        currentUser.as(fx.admin());
        config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1));

        installments.createInstallmentExpense(new CreateInstallmentExpenseCommand(fx.accountId(), null, cat, card, "Laptop", Money.cop(new java.math.BigDecimal("250000")),
                d("2026-12-01"), 3, Money.cop(new java.math.BigDecimal("100000")), d("2026-12-20"), "Debt", null));

        // due 12-20 -> cycle 12-15..01-14 (label 2027-01); 01-20 -> 2027-02; 02-20 -> 2027-03
        var rows = jdbc.queryForList("SELECT b.year, b.month, b.period_start, b.period_end FROM budget_impacts bi JOIN budgets b ON b.id = bi.budget_id WHERE bi.account_id = ? ORDER BY b.period_start", fx.accountId());
        assertThat(rows).hasSize(3);
        assertThat(rows).extracting(r -> r.get("year") + "-" + r.get("month")).containsExactly("2027-1", "2027-2", "2027-3");
        assertThat(rows.get(0).get("period_start").toString()).isEqualTo("2026-12-15");
        assertThat(rows.get(0).get("period_end").toString()).isEqualTo("2027-01-14");
        assertThat(rows.get(1).get("period_start").toString()).isEqualTo("2027-01-15");
    }
}
