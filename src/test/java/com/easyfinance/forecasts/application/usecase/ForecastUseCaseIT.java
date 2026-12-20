package com.easyfinance.forecasts.application.usecase;

import com.easyfinance.periods.PeriodsITSupport;
import com.easyfinance.periods.domain.PeriodType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-17 query/calculation coverage against the real PostgreSQL schema and views. */
class ForecastUseCaseIT extends PeriodsITSupport {

    @Autowired
    private ForecastUseCase forecasts;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void openingLiquidityDoesNotDoubleCountHistoricalFlowsAndUsesFutureConfirmedEvents() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        long incomeCategory = jdbc.queryForObject(
                "INSERT INTO categories (account_id,name,normalized_name,type,status) VALUES (?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), "Forecast income " + System.nanoTime(), "forecast-income-" + System.nanoTime(), "INCOME", "ACTIVE");
        long financialAccount = jdbc.queryForObject(
                "INSERT INTO financial_accounts (account_id,name,normalized_name,kind,owner_participant_id,status) VALUES (?,?,?,?,?,'ACTIVE') RETURNING id",
                Long.class, fx.accountId(), "Forecast bank " + System.nanoTime(), "forecast-bank-" + System.nanoTime(), "BANK_ACCOUNT", fx.admin());
        long userId = jdbc.queryForObject("SELECT user_id FROM participants WHERE id=?", Long.class, fx.admin());
        jdbc.update("INSERT INTO financial_account_opening_balances (account_id,financial_account_id,balance_date,amount,idempotency_key,request_hash,created_by) VALUES (?,?,?,?,'forecast-open-" + System.nanoTime() + "','" + "a".repeat(64) + "',?)",
                fx.accountId(), financialAccount, LocalDate.of(2026, 12, 10), new BigDecimal("1000"), userId);
        jdbc.update("INSERT INTO incomes (account_id,category_id,participant_id,description,amount,currency,income_date,status,financial_account_id) VALUES (?,?,?,?,?,'COP',?,'ACTIVE',?)",
                fx.accountId(), incomeCategory, fx.admin(), "Historical already in opening", new BigDecimal("200"), LocalDate.of(2026, 12, 9), financialAccount);
        for (int day = 11; day <= 13; day++) {
            jdbc.update("INSERT INTO incomes (account_id,category_id,participant_id,description,amount,currency,income_date,status,financial_account_id) VALUES (?,?,?,?,?,'COP',?,'ACTIVE',?)",
                    fx.accountId(), incomeCategory, fx.admin(), "Future income", new BigDecimal("100"), LocalDate.of(2026, 12, day), financialAccount);
        }

        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null,
                LocalDate.of(2026, 12, 10), null, null, null, null);

        assertThat(view.openingLiquidity().value()).isEqualByComparingTo("1000.00");
        assertThat(view.accumulatedDelta().value()).isEqualByComparingTo("300.00");
        assertThat(view.projectedLiquidity().value()).isEqualByComparingTo("1300.00");
        // budgetary income follows the automatic period (reception month + 1): the three December incomes belong to January; cash (accumulatedDelta) stays by received date
        assertThat(view.periods().get(0).confirmed().income().value()).isEqualByComparingTo("0.00");
        assertThat(view.periods().get(1).confirmed().income().value()).as("300 future + the 200 of 12-09 (already in the opening cash, but its period starts after asOf)").isEqualByComparingTo("500.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE account_id=?", Integer.class, fx.accountId())).isEqualTo(4);
    }

    @Test
    void pendingBudgetSubtractsExecutionAndOpenCommitmentsAndCashDeltaIncludesManualIncome() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        opening(fx, new BigDecimal("1000"));
        long budget = jdbc.queryForObject("INSERT INTO budgets (account_id,year,month,status) VALUES (?,?,?,'ACTIVE') RETURNING id",
                Long.class, fx.accountId(), 2026, 12);
        long category = jdbc.queryForObject("INSERT INTO categories (account_id,name,normalized_name,type,status) VALUES (?,?,?,'EXPENSE','ACTIVE') RETURNING id",
                Long.class, fx.accountId(), "Forecast pending " + System.nanoTime(), "forecast-pending-" + System.nanoTime());
        long paymentMethod = paymentMethod(fx.accountId());
        expense(fx.accountId(), category, paymentMethod, fx.admin(), 20, "2026-12-09");
        jdbc.update("INSERT INTO sub_budgets (account_id,budget_id,category_id,name,planned_amount,spent_amount,status,source_type) VALUES (?,?,?,?, ?,?,'ACTIVE','MANUAL')",
                fx.accountId(), budget, category, "Forecast pending", new BigDecimal("100"), BigDecimal.ZERO);
        long project = jdbc.queryForObject("INSERT INTO projects (account_id,name,state,scope,idempotency_key,request_hash) VALUES (?,?,'ACTIVE','FAMILY',?,?) RETURNING id",
                Long.class, fx.accountId(), "Forecast project", "forecast-project-" + System.nanoTime(), "a".repeat(64));
        jdbc.update("INSERT INTO project_commitments (account_id,project_id,description,expected_amount,expected_date,status,idempotency_key,request_hash) VALUES (?,?,?, ?,?,'COMMITTED',?,?)",
                fx.accountId(), project, "Open commitment", new BigDecimal("30"), LocalDate.of(2026, 12, 11),
                "forecast-commitment-" + System.nanoTime(), "b".repeat(64));

        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null,
                LocalDate.of(2026, 12, 10), null, null, new BigDecimal("100"), null);
        var estimated = view.periods().get(0).estimated();

        assertThat(estimated.budgetPlanned().value()).isEqualByComparingTo("100");
        assertThat(estimated.executed().value()).isEqualByComparingTo("20");
        assertThat(estimated.committed().value()).isEqualByComparingTo("30");
        assertThat(estimated.pendingBudget().value()).isEqualByComparingTo("80");
        assertThat(estimated.income().value()).isEqualByComparingTo("100");
        assertThat(estimated.cashIn().value()).isEqualByComparingTo("100");
        assertThat(estimated.cashOut().value()).isEqualByComparingTo("80");
        assertThat(estimated.consumption().value()).isEqualByComparingTo("80");
        assertThat(view.accumulatedDelta().value()).isEqualByComparingTo("220");
        assertThat(view.projectedLiquidity().value()).isEqualByComparingTo("1220");
    }

    @Test
    void budgetForecastUsesEffectiveExactDescendantAndParticipantExecution() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        opening(fx, new BigDecimal("1000"));
        long root = jdbc.queryForObject("INSERT INTO categories (account_id,name,normalized_name,type,status) VALUES (?,?,?,'EXPENSE','ACTIVE') RETURNING id",
                Long.class, fx.accountId(), "Forecast root " + System.nanoTime(), "forecast-root-" + System.nanoTime());
        long child = jdbc.queryForObject("INSERT INTO categories (account_id,parent_category_id,name,normalized_name,type,status) VALUES (?,?,?,?,'EXPENSE','ACTIVE') RETURNING id",
                Long.class, fx.accountId(), root, "Forecast child " + System.nanoTime(), "forecast-child-" + System.nanoTime());
        long assigned = category(fx.accountId(), "EXPENSE");
        int paymentMethod = (int) paymentMethod(fx.accountId());
        expense(fx.accountId(), child, paymentMethod, fx.admin(), 30, "2026-12-09");
        expense(fx.accountId(), assigned, paymentMethod, fx.admin(), 20, "2026-12-09");
        long budget = jdbc.queryForObject("INSERT INTO budgets (account_id,year,month,status) VALUES (?,?,?,'ACTIVE') RETURNING id",
                Long.class, fx.accountId(), 2026, 12);
        jdbc.update("INSERT INTO sub_budgets (account_id,budget_id,category_id,category_scope,name,planned_amount,status,source_type) VALUES (?,?,?,?,?,?, 'ACTIVE','MANUAL')",
                fx.accountId(), budget, root, "DESCENDANTS", "Root plan", new BigDecimal("100"));
        jdbc.update("INSERT INTO sub_budgets (account_id,budget_id,category_id,category_scope,participant_id,name,planned_amount,status,source_type) VALUES (?,?,?,?,?,?,?,'ACTIVE','MANUAL')",
                fx.accountId(), budget, assigned, "EXACT", fx.admin(), "Participant plan", new BigDecimal("50"));

        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null,
                LocalDate.of(2026, 12, 10), null, null, null, null);
        var estimated = view.periods().get(0).estimated();

        assertThat(estimated.budgetPlanned().value()).isEqualByComparingTo("150");
        assertThat(estimated.executed().value()).isEqualByComparingTo("50");
        assertThat(estimated.pendingBudget().value()).isEqualByComparingTo("100");
        assertThat(estimated.cashOut().value()).isEqualByComparingTo("100");
        assertThat(estimated.consumption().value()).isEqualByComparingTo("100");
        assertThat(view.projectedLiquidity().value()).isEqualByComparingTo("900");
    }

    @Test
    void budgetForecastUsesFinancialCycleRangeInsteadOfCalendarMonth() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        opening(fx, new BigDecimal("1000"));
        long category = category(fx.accountId(), "EXPENSE");
        long paymentMethod = paymentMethod(fx.accountId());
        expense(fx.accountId(), category, paymentMethod, fx.admin(), 40, "2026-11-20");
        long budget = jdbc.queryForObject("INSERT INTO budgets (account_id,year,month,status,period_type,period_start,period_end) VALUES (?,?,?,'ACTIVE','FINANCIAL_CYCLE',?,?) RETURNING id",
                Long.class, fx.accountId(), 2026, 12, LocalDate.of(2026, 11, 15), LocalDate.of(2026, 12, 14));
        jdbc.update("INSERT INTO sub_budgets (account_id,budget_id,category_id,category_scope,name,planned_amount,status,source_type) VALUES (?,?,?,?,?,?, 'ACTIVE','MANUAL')",
                fx.accountId(), budget, category, "EXACT", "Cycle plan", new BigDecimal("100"));

        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.RETROSPECTIVE_CYCLE, 15,
                LocalDate.of(2026, 12, 10), null, null, null, null);
        var estimated = view.periods().get(0).estimated();

        assertThat(view.periods().get(0).start()).isEqualTo(LocalDate.of(2026, 11, 15));
        assertThat(view.periods().get(0).end()).isEqualTo(LocalDate.of(2026, 12, 14));
        assertThat(estimated.executed().value()).isEqualByComparingTo("40");
        assertThat(estimated.pendingBudget().value()).isEqualByComparingTo("60");
        assertThat(estimated.cashOut().value()).isEqualByComparingTo("60");
        assertThat(view.projectedLiquidity().value()).isEqualByComparingTo("940");
    }

    @Test
    void receivableCapitalIsCappedByOutstandingAndDoesNotBecomeOperatingIncome() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        opening(fx, new BigDecimal("1000"));
        long counterparty = jdbc.queryForObject("INSERT INTO counterparties (account_id,name,normalized_name) VALUES (?,?,?) RETURNING id",
                Long.class, fx.accountId(), "Forecast counterparty", "forecast-counterparty-" + System.nanoTime());
        long receivable = jdbc.queryForObject("INSERT INTO receivables (account_id,counterparty_id,owner_participant_id,name,state,opening_principal,principal_outstanding) VALUES (?,?,?,?,'ACTIVE',?,?) RETURNING id",
                Long.class, fx.accountId(), counterparty, fx.admin(), "Capped receivable", new BigDecimal("100"), new BigDecimal("100"));
        jdbc.update("INSERT INTO receivable_terms (account_id,receivable_id,version_number,logical_position,scope,schedule_kind,agreed_installment_count,installment_amount,periodicity,interest_policy,effective_on,effective_precision,reason) VALUES (?,?,1,0,'ORIGINAL','FIXED_INSTALLMENTS',3,100,'MONTHLY','NONE',?,'EXACT','forecast terms')",
                fx.accountId(), receivable, LocalDate.of(2026, 12, 11));

        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null,
                LocalDate.of(2026, 12, 10), new BigDecimal("2"), null, null, null);
        var estimated = view.periods().stream().map(p -> p.estimated()).toList();
        BigDecimal capital = estimated.stream().map(t -> t.receivablesCapital().value()).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal cashIn = estimated.stream().map(t -> t.cashIn().value()).reduce(BigDecimal.ZERO, BigDecimal::add);

        assertThat(capital).isEqualByComparingTo("100");
        assertThat(cashIn).isEqualByComparingTo("100");
        assertThat(estimated.stream().map(t -> t.operationalDeficit().value()).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("0");
    }

    @Test
    void debtProjectionHonoursWithheldCashflowHasNoInterestOnlyMaturityAndStopsAtRemainingBalance() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        opening(fx, new BigDecimal("1000"));
        long withheldDebt = jdbc.queryForObject("INSERT INTO debts (account_id,participant_id,source_type,name,total_amount,remaining_amount,scheduled_total_amount,start_date,state,repayment_mode,periodic_interest_rate,interest_period) VALUES (?,?,'MANUAL',?,?,?,?,?,'ACTIVE','INTEREST_ONLY',0.01,'MONTHLY') RETURNING id",
                Long.class, fx.accountId(), fx.admin(), "Withheld interest", new BigDecimal("1000"), new BigDecimal("1000"), new BigDecimal("1000"), LocalDate.of(2026, 1, 1));
        jdbc.update("INSERT INTO debt_payments (account_id,debt_id,participant_id,payment_type,amount,capital_amount,interest_amount,currency,payment_date,status,cashflow_treatment) VALUES (?,?,?,'INSTALLMENT',11,10,1,'COP',?,'ACTIVE','ALREADY_WITHHELD')",
                fx.accountId(), withheldDebt, fx.admin(), LocalDate.of(2026, 12, 9));
        jdbc.queryForObject("INSERT INTO debts (account_id,participant_id,source_type,name,total_amount,remaining_amount,scheduled_total_amount,installment_count,installment_amount,start_date,state) VALUES (?,?,'MANUAL',?,?,?,?,?,?,?,'ACTIVE') RETURNING id",
                Long.class, fx.accountId(), fx.admin(), "Partially paid", new BigDecimal("100"), new BigDecimal("50"), new BigDecimal("100"), 2, new BigDecimal("100"), LocalDate.of(2026, 12, 1));

        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null,
                LocalDate.of(2026, 12, 10), null, null, null, null);
        BigDecimal interest = view.periods().stream().map(p -> p.estimated().interest().value()).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal cashOut = view.periods().stream().map(p -> p.estimated().cashOut().value()).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal unknownCashOut = view.periods().stream().map(p -> p.unknown().cashOut().value()).filter(v -> v != null).reduce(BigDecimal.ZERO, BigDecimal::add);

        assertThat(interest).isEqualByComparingTo("20"); // January and February only; no synthetic 120-month maturity.
        assertThat(cashOut).isEqualByComparingTo("100"); // withheld interest has no cash outflow; standard fee remains contractual.
        assertThat(unknownCashOut).isEqualByComparingTo("100");
        assertThat(view.completeness()).isEqualTo("PARTIAL");
    }

    @Test
    void partialAndExtraordinaryDebtPaymentsDoNotCompleteContractualSchedule() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        opening(fx, new BigDecimal("1000"));
        long debt = jdbc.queryForObject("INSERT INTO debts (account_id,participant_id,source_type,name,total_amount,remaining_amount,scheduled_total_amount,installment_count,installment_amount,start_date,state) VALUES (?,?,'MANUAL',?,?,?,?,?,?,?,'ACTIVE') RETURNING id",
                Long.class, fx.accountId(), fx.admin(), "Uncertain schedule", new BigDecimal("300"), new BigDecimal("300"), new BigDecimal("300"), 3, new BigDecimal("100"), LocalDate.of(2026, 12, 1));
        jdbc.update("INSERT INTO debt_payments (account_id,debt_id,participant_id,payment_type,amount,capital_amount,interest_amount,currency,payment_date,status,cashflow_treatment) VALUES (?,?,?,'INSTALLMENT',40,40,0,'COP',?,'ACTIVE','CASH_OUTFLOW')",
                fx.accountId(), debt, fx.admin(), LocalDate.of(2026, 12, 1));
        jdbc.update("INSERT INTO debt_payments (account_id,debt_id,participant_id,payment_type,amount,capital_amount,interest_amount,currency,payment_date,status,cashflow_treatment) VALUES (?,?,?,'CAPITAL_PAYMENT',50,50,0,'COP',?,'ACTIVE','CASH_OUTFLOW')",
                fx.accountId(), debt, fx.admin(), LocalDate.of(2026, 12, 5));

        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null,
                LocalDate.of(2026, 12, 10), null, null, null, null);
        BigDecimal cashOut = view.periods().stream().map(p -> p.estimated().cashOut().value()).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal unknownCashOut = view.periods().stream().map(p -> p.unknown().cashOut().value()).filter(v -> v != null).reduce(BigDecimal.ZERO, BigDecimal::add);

        assertThat(cashOut).isEqualByComparingTo("0");
        assertThat(unknownCashOut).isEqualByComparingTo("300");
        assertThat(view.warnings()).contains("DEBT_PENDING_SCHEDULE_UNKNOWN");
        assertThat(view.completeness()).isEqualTo("PARTIAL");
        assertThat(view.projectedLiquidity().value()).isEqualByComparingTo("1000");
    }

    @Test
    void unknownReceivableCompositionDoesNotCreateAccumulatedCashOrOperatingIncome() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        opening(fx, new BigDecimal("1000"));
        long counterparty = jdbc.queryForObject("INSERT INTO counterparties (account_id,name,normalized_name) VALUES (?,?,?) RETURNING id",
                Long.class, fx.accountId(), "Unknown forecast counterparty", "unknown-forecast-counterparty-" + System.nanoTime());
        jdbc.queryForObject("INSERT INTO receivables (account_id,counterparty_id,owner_participant_id,name,state,opening_principal,principal_outstanding) VALUES (?,?,?,?,'ACTIVE',?,?) RETURNING id",
                Long.class, fx.accountId(), counterparty, fx.admin(), "Unknown schedule", new BigDecimal("100"), new BigDecimal("100"));

        var view = forecasts.forecast(fx.accountId(), "CONSERVATIVE", 3, PeriodType.CALENDAR_MONTH, null,
                LocalDate.of(2026, 12, 10), null, new BigDecimal("2"), null, null);
        BigDecimal estimatedCashIn = view.periods().stream().map(p -> p.estimated().cashIn().value()).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal unknownCashIn = view.periods().stream().map(p -> p.unknown().cashIn().value()).filter(v -> v != null).reduce(BigDecimal.ZERO, BigDecimal::add);

        assertThat(estimatedCashIn).isEqualByComparingTo("0");
        assertThat(unknownCashIn).isEqualByComparingTo("100");
        assertThat(view.projectedLiquidity().value()).isEqualByComparingTo("1000");
        assertThat(view.completeness()).isEqualTo("PARTIAL");
    }

    private void opening(Fx fx, BigDecimal amount) {
        long financialAccount = jdbc.queryForObject(
                "INSERT INTO financial_accounts (account_id,name,normalized_name,kind,owner_participant_id,status) VALUES (?,?,?,?,?,'ACTIVE') RETURNING id",
                Long.class, fx.accountId(), "Forecast bank " + System.nanoTime(), "forecast-bank-" + System.nanoTime(), "BANK_ACCOUNT", fx.admin());
        long userId = jdbc.queryForObject("SELECT user_id FROM participants WHERE id=?", Long.class, fx.admin());
        jdbc.update("INSERT INTO financial_account_opening_balances (account_id,financial_account_id,balance_date,amount,idempotency_key,request_hash,created_by) VALUES (?,?,?,? ,?,?,?)",
                fx.accountId(), financialAccount, LocalDate.of(2026, 12, 10), amount, "forecast-open-" + System.nanoTime(), "c".repeat(64), userId);
    }

    // ---------------------------------------------------------------- CICLOS-01 F4: ingreso confirmado por período asignado

    private long incomeCategory(Fx fx) {
        return jdbc.queryForObject("INSERT INTO categories (account_id,name,normalized_name,type,status) VALUES (?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), "F4 income " + System.nanoTime(), "f4-income-" + System.nanoTime(), "INCOME", "ACTIVE");
    }

    private void income(Fx fx, long category, String amount, String date, Integer year, Integer month) {
        jdbc.update("INSERT INTO incomes (account_id,category_id,participant_id,description,amount,currency,income_date,status,assigned_period_year,assigned_period_month) VALUES (?,?,?,?,?,'COP',?,'ACTIVE',?,?)",
                fx.accountId(), category, fx.admin(), "F4", new BigDecimal(amount), LocalDate.parse(date), year, month);
    }

    @Test
    void confirmedIncomeFollowsTheAssignedPeriodWhileEveryCashMagnitudeStaysByReceivedDate() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        opening(fx, new BigDecimal("1000"));
        long cat = incomeCategory(fx);
        income(fx, cat, "300", "2026-12-12", 2027, 1);   // received in 2026-12, assigned forward to 2027-01
        income(fx, cat, "100", "2026-12-15", null, null); // automatic
        income(fx, cat, "50", "2027-01-05", 2026, 12);   // received in 2027-01, assigned back to 2026-12
        long expenseCategory = jdbc.queryForObject("INSERT INTO categories (account_id,name,normalized_name,type,status) VALUES (?,?,?,'EXPENSE','ACTIVE') RETURNING id",
                Long.class, fx.accountId(), "F4 gasto " + System.nanoTime(), "f4-gasto-" + System.nanoTime());
        expense(fx.accountId(), expenseCategory, paymentMethod(fx.accountId()), fx.admin(), 200, "2026-12-20");

        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null, LocalDate.of(2026, 12, 10), null, null, null, null);
        var dec = view.periods().get(0).confirmed();
        var jan = view.periods().get(1).confirmed();

        // budgetary magnitudes: by effective period (Dec = only the 50 assigned back; Jan = 300 assigned forward + the automatic 100, received 12-15 -> reception month + 1)
        assertThat(dec.income().value()).isEqualByComparingTo("50");
        assertThat(jan.income().value()).isEqualByComparingTo("400");
        assertThat(dec.income().value().add(jan.income().value())).as("each income counts once").isEqualByComparingTo("450");
        // the deficit is recalculated from that income: 200 consumption against 50 assigned income
        assertThat(dec.consumption().value()).isEqualByComparingTo("200");
        assertThat(dec.operationalDeficit().value()).isEqualByComparingTo("150");
        assertThat(jan.operationalDeficit().value()).isEqualByComparingTo("0");
        // cash magnitudes: by received date, exactly as before
        assertThat(dec.cashIn().value()).as("net liquidity change: 300 + 100 received, minus the 200 expense").isEqualByComparingTo("200");
        assertThat(jan.cashIn().value()).isEqualByComparingTo("50");
        assertThat(view.openingLiquidity().value()).isEqualByComparingTo("1000");
        assertThat(view.accumulatedDelta().value()).isEqualByComparingTo("250");
        assertThat(view.projectedLiquidity().value()).isEqualByComparingTo("1250");
        assertThat(view.assumptions()).contains("INCOME_BASIS=ASSIGNED");
    }

    @Test
    void withoutExplicitAssignmentsTheForecastUsesReceptionMonthPlusOneWhileCashStaysByReceivedDate() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        opening(fx, new BigDecimal("1000"));
        long cat = incomeCategory(fx);
        income(fx, cat, "300", "2026-12-12", null, null);
        income(fx, cat, "50", "2027-01-05", null, null);

        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null, LocalDate.of(2026, 12, 10), null, null, null, null);
        assertThat(view.periods().get(0).confirmed().income().value()).isEqualByComparingTo("0");
        assertThat(view.periods().get(0).confirmed().cashIn().value()).isEqualByComparingTo("300");
        assertThat(view.periods().get(1).confirmed().income().value()).isEqualByComparingTo("300");
        assertThat(view.periods().get(1).confirmed().cashIn().value()).isEqualByComparingTo("50");
        assertThat(view.periods().get(2).confirmed().income().value()).isEqualByComparingTo("50");
        assertThat(view.periods().get(2).confirmed().cashIn().value()).isEqualByComparingTo("0");
    }

    @Test
    void anAssignmentToAPeriodOutsideTheHorizonLeavesTheProjectionAndKeepsItsCash() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        opening(fx, new BigDecimal("1000"));
        long cat = incomeCategory(fx);
        income(fx, cat, "300", "2026-12-12", 2030, 6);

        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null, LocalDate.of(2026, 12, 10), null, null, null, null);
        assertThat(view.periods().stream().map(pp -> pp.confirmed().income().value()).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("0");
        assertThat(view.periods().get(0).confirmed().cashIn().value()).as("the money did arrive on 2026-12-12").isEqualByComparingTo("300");
        assertThat(view.projectedLiquidity().value()).isEqualByComparingTo("1300");
    }

    @Test
    void budgetaryCutIsSeparateFromTheCashCutForIncomesReceivedBeforeDuringAndAfterAsOf() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        opening(fx, new BigDecimal("1000"));
        long cat = incomeCategory(fx);
        // asOf = 2026-12-10, calendar months: 2026-12 is the current period, 2027-01 and 2027-02 are future
        income(fx, cat, "1", "2026-12-05", 2026, 11);   // before asOf -> previous period: not in the horizon
        income(fx, cat, "2", "2026-12-05", 2026, 12);   // before asOf -> current period: already in the opening, like an automatic one
        income(fx, cat, "4", "2026-12-05", 2027, 1);    // before asOf -> FUTURE period: counts there (the review finding)
        income(fx, cat, "8", "2026-12-10", 2027, 2);    // on asOf -> future period: counts there
        income(fx, cat, "16", "2026-12-10", 2026, 12);  // on asOf -> current period: not counted
        income(fx, cat, "32", "2026-12-20", 2026, 11);  // after asOf -> previous period: leaves the projection
        income(fx, cat, "64", "2026-12-20", 2026, 12);  // after asOf -> current period: stays
        income(fx, cat, "128", "2026-12-20", 2027, 2);  // after asOf -> future period: leaves December, lands in February
        income(fx, cat, "256", "2026-12-22", null, null); // automatic after asOf
        income(fx, cat, "512", "2026-12-03", null, null); // automatic before asOf: already in the opening

        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null, LocalDate.of(2026, 12, 10), null, null, null, null);
        var dec = view.periods().get(0).confirmed();
        var jan = view.periods().get(1).confirmed();
        var feb = view.periods().get(2).confirmed();

        // automatic ones follow reception month + 1: 256 (12-22) and 512 (12-03, already received but its period starts after asOf) land in January
        assertThat(dec.income().value()).isEqualByComparingTo("64");
        assertThat(jan.income().value()).isEqualByComparingTo("772");  // 4 + 256 + 512
        assertThat(feb.income().value()).isEqualByComparingTo("136");  // 8 + 128
        // cash is by received date and never counts the already-received ones twice: only the four events after asOf (32+64+128+256)
        assertThat(dec.cashIn().value()).isEqualByComparingTo("480");
        assertThat(jan.cashIn().value()).isEqualByComparingTo("0");
        assertThat(feb.cashIn().value()).isEqualByComparingTo("0");
        assertThat(view.openingLiquidity().value()).isEqualByComparingTo("1000");
        assertThat(view.accumulatedDelta().value()).isEqualByComparingTo("480");
        assertThat(view.projectedLiquidity().value()).isEqualByComparingTo("1480");
    }

    @Test
    void incomesOfOctoberAreAllNovemberInTheForecastWhileCashStaysByReceivedDate() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        opening(fx, new BigDecimal("1000"));
        jdbc.update("INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month) VALUES (?,15,2020,1)", fx.accountId());
        long cat = incomeCategory(fx);
        for (String day : new String[]{"01", "10", "14", "15", "20", "31"}) {
            income(fx, cat, "100", "2026-10-" + day, null, null);
        }
        // asOf 2026-09-30 (opening balance dated 2026-12-10 is irrelevant to the budgetary income): periods Oct, Nov, Dec
        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.FINANCIAL_CYCLE, null, LocalDate.of(2026, 9, 30), null, null, null, null);
        assertThat(view.periods().get(0).confirmed().income().value()).as("Oct label").isEqualByComparingTo("0");
        assertThat(view.periods().get(1).confirmed().income().value()).as("Nov label: the six October incomes").isEqualByComparingTo("600");
        assertThat(view.periods().get(2).confirmed().income().value()).isEqualByComparingTo("0");
    }
}
