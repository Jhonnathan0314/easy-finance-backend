package com.easyfinance.debts.application.usecase;

import com.easyfinance.analytics.application.query.CashflowSummaryQuery;
import com.easyfinance.analytics.application.response.CashflowSummaryResponse;
import com.easyfinance.analytics.application.response.MonthlySummaryResponse;
import com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort;
import com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort.CategoryParticipantKey;
import com.easyfinance.debts.application.command.ReconcileExpenseRequestData;
import com.easyfinance.debts.application.command.ReconciliationPreviewCommand;
import com.easyfinance.debts.application.command.RegisterDebtPaymentCommand;
import com.easyfinance.debts.application.port.in.DebtPaymentReconciliationPort;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.ReconciliationPreviewResponse;
import com.easyfinance.debts.domain.model.CapitalMovementDatePrecision;
import com.easyfinance.debts.domain.model.DebtPaymentCashflowTreatment;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.debts.domain.model.ReconciliationDifferenceTreatment;
import com.easyfinance.expenses.application.command.UpdateExpenseCommand;
import com.easyfinance.expenses.application.port.in.UpdateExpensePort;
import com.easyfinance.expenses.domain.model.ExpensePaymentState;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * EF-05 full rehearsal with synthetic data that mirrors the shape of the real case: two participants (P1 and P2), a budget with
 * sub-budgets per category and participant, 15 imported expenses (two of them recorded under the wrong participant), the correction
 * of those two through the real expense edit use case, one INTEREST_ONLY debt (30M + 20M) and the 15 historical interest payments
 * reconciled with their expenses (EF-03) without duplicating cash.
 */
class DebtInterestOnlyRehearsalIT extends InterestOnlyITSupport {

    @Autowired private UpdateExpensePort updateExpensePort;
    @Autowired private DebtPaymentReconciliationPort reconciliationPort;
    @Autowired private BudgetExpenseExecutionQueryPort budgetExecution;

    private record Spec(String label, LocalDate date, String amount, boolean wrongParticipant, String category) {
    }

    private static final List<Spec> SPECS = List.of(
            new Spec("548", LocalDate.of(2024, 11, 23), "300000", false, "CARRO"),
            new Spec("885", LocalDate.of(2025, 4, 1), "300000", false, "CARRO"),
            new Spec("1026", LocalDate.of(2025, 6, 1), "300000", false, "CARRO"),
            new Spec("1124", LocalDate.of(2025, 6, 30), "300000", false, "CARRO"),
            new Spec("1205", LocalDate.of(2025, 7, 31), "300000", true, "CARRO"),
            new Spec("1297", LocalDate.of(2025, 8, 30), "300000", false, "CARRO"),
            new Spec("1559", LocalDate.of(2025, 12, 2), "300000", true, "CARRO"),
            new Spec("1651", LocalDate.of(2025, 12, 30), "500000", false, "FIJOS"),
            new Spec("1826", LocalDate.of(2026, 2, 28), "500000", false, "CASA"),
            new Spec("1902", LocalDate.of(2026, 3, 27), "500000", false, "CASA"),
            new Spec("2116", LocalDate.of(2026, 6, 3), "500000", false, "CASA"),
            new Spec("2479", LocalDate.of(2026, 9, 1), "500000", false, "CASA"),
            new Spec("2639", LocalDate.of(2026, 10, 12), "500000", false, "CASA"),
            new Spec("2704", LocalDate.of(2026, 11, 1), "500000", false, "CASA"),
            new Spec("2846", LocalDate.of(2026, 12, 1), "500000", false, "CASA"));

    @Test
    void fullRehearsalOfTheInterestOnlyLoanWithHistoricalInterestReconciliation() {
        Fx fx = fixture();
        asAdmin(fx, fx.partA()); // P1 administers the account: reassigning an expense of another participant needs ACCOUNT_ADMIN
        long catFixed = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, fx.accountId(), "Gastos fijos", "gastos fijos", "EXPENSE", "ACTIVE");
        Map<String, Long> categories = Map.of("CARRO", fx.catCar(), "CASA", fx.catHouse(), "FIJOS", catFixed);

        // ---------------------------------------------------------------- data: budget with sub-budgets per category + participant, 15 expenses
        for (YearMonth month : List.of(YearMonth.of(2025, 7), YearMonth.of(2025, 12))) {
            long budget = jdbc.queryForObject("INSERT INTO budgets (account_id, year, month, status) VALUES (?,?,?,?) RETURNING id", Long.class, fx.accountId(), month.getYear(), month.getMonthValue(), "ACTIVE");
            for (long participant : new long[]{fx.partA(), fx.partB()}) {
                jdbc.update("INSERT INTO sub_budgets (account_id, budget_id, category_id, participant_id, name, planned_amount, planned_currency, spent_amount, spent_currency, status, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                        fx.accountId(), budget, fx.catCar(), participant, "Cuota carro " + participant, 300000, "COP", 0, "COP", "ACTIVE", "MANUAL");
            }
        }
        Map<String, Long> expenseIds = new LinkedHashMap<>();
        for (Spec spec : SPECS) {
            long participant = spec.wrongParticipant() ? fx.partB() : fx.partA();
            expenseIds.put(spec.label(), jdbc.queryForObject(
                    "INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                    Long.class, fx.accountId(), categories.get(spec.category()), fx.pmDebit(), participant, "Cuota " + spec.label(), new BigDecimal(spec.amount()), "COP", spec.date(), "PAID", "ACTIVE", "SIMPLE", spec.label().equals("2639") || spec.label().equals("2704") ? "MANUAL" : "IMPORT"));
        }
        assertThat(expenseIds).hasSize(15);
        BigDecimal total = SPECS.stream().map(s -> new BigDecimal(s.amount())).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(total).isEqualByComparingTo("6100000");

        // ---------------------------------------------------------------- step 1: correct the participant of 1205 and 1559 (real edit use case)
        Measures beforeFix = measures(fx);
        Map<Long, String> rowsBeforeFix = new LinkedHashMap<>();
        expenseIds.values().forEach(id -> rowsBeforeFix.put(id, expenseCore(id)));
        assertThat(beforeFix.budgetByCategoryParticipant.get("2025-07 CARRO P2")).isEqualByComparingTo("300000");
        assertThat(beforeFix.budgetByCategoryParticipant.get("2025-07 CARRO P1")).isEqualByComparingTo("0");
        assertThat(beforeFix.budgetByCategoryParticipant.get("2025-12 CARRO P2")).isEqualByComparingTo("300000");

        // restrictions: a plain member cannot move another participant's expense, and cannot assign it to somebody else either
        jdbc.update("UPDATE account_participants SET role = 'ACCOUNT_MEMBER' WHERE account_id = ? AND participant_id = ?", fx.accountId(), fx.partA());
        long e1205 = expenseIds.get("1205");
        currentUser.set(fx.partA());
        assertThatThrownBy(() -> editParticipant(fx, e1205, fx.partA())).isInstanceOfSatisfying(ForbiddenOperationException.class, ex -> assertThat(ex.code()).isEqualTo("EXPENSE_UPDATE_NOT_ALLOWED"));
        currentUser.set(fx.partB());
        assertThatThrownBy(() -> editParticipant(fx, e1205, fx.partA())).isInstanceOfSatisfying(ForbiddenOperationException.class, ex -> assertThat(ex.code()).isEqualTo("ASSIGNED_PARTICIPANT_NOT_ALLOWED"));
        assertThat(expenseCore(e1205)).isEqualTo(rowsBeforeFix.get(e1205));
        asAdmin(fx, fx.partA());

        currentUser.set(fx.partA());
        for (String label : List.of("1205", "1559")) {
            var edited = editParticipant(fx, expenseIds.get(label), fx.partA());
            assertThat(edited.participantId()).isEqualTo(fx.partA());
        }
        Measures afterFix = measures(fx);
        for (Spec spec : SPECS) {
            long id = expenseIds.get(spec.label());
            Map<String, Object> row = jdbc.queryForMap("SELECT category_id, payment_method_id, participant_id, description, amount, expense_date, payment_state, status, expense_type, source_type FROM expenses WHERE id = ?", id);
            assertThat(row.get("participant_id")).isEqualTo(fx.partA());                       // every expense is now P1
            assertThat(((BigDecimal) row.get("amount"))).isEqualByComparingTo(spec.amount());   // amount, date, category and method are preserved
            assertThat(row.get("expense_date").toString()).isEqualTo(spec.date().toString());
            assertThat(row.get("category_id")).isEqualTo(categories.get(spec.category()));
            assertThat(row.get("payment_method_id")).isEqualTo(fx.pmDebit());
            assertThat(row.get("source_type")).isEqualTo(spec.label().equals("2639") || spec.label().equals("2704") ? "MANUAL" : "IMPORT");
            if (!spec.wrongParticipant()) {
                assertThat(expenseCore(id)).isEqualTo(rowsBeforeFix.get(id));                  // untouched expenses are byte-identical
            }
        }
        // financial totals do not change, only the budget attribution between P2 and P1 (jul-2025 and dec-2025, CARRO)
        assertThat(afterFix.financialSignature).isEqualTo(beforeFix.financialSignature);
        assertThat(afterFix.monthlySignature).isEqualTo(beforeFix.monthlySignature);
        assertThat(afterFix.budgetByCategory).isEqualTo(beforeFix.budgetByCategory);
        Map<String, BigDecimal> expectedBudget = new LinkedHashMap<>(beforeFix.budgetByCategoryParticipant);
        expectedBudget.put("2025-07 CARRO P2", BigDecimal.ZERO);
        expectedBudget.put("2025-07 CARRO P1", new BigDecimal("300000"));
        expectedBudget.put("2025-12 CARRO P2", BigDecimal.ZERO);
        expectedBudget.put("2025-12 CARRO P1", new BigDecimal("300000"));
        assertThat(normalize(afterFix.budgetByCategoryParticipant)).isEqualTo(normalize(expectedBudget));
        report("PARTICIPANT FIX", "budget before=" + beforeFix.budgetByCategoryParticipant + " after=" + afterFix.budgetByCategoryParticipant);

        // ---------------------------------------------------------------- step 2: one INTEREST_ONLY debt, 30M initial + 20M additional
        Measures beforeDebt = measures(fx);
        DebtResponse created = createInterestOnly(fx, "30000000", LocalDate.of(2024, 11, 23), CapitalMovementDatePrecision.UNKNOWN, null);
        assertThat(created.participantId()).isEqualTo(fx.partA());
        var movement = disburse(fx, created.id(), "20000000", LocalDate.of(2025, 12, 1), CapitalMovementDatePrecision.APPROXIMATE);
        long debtId = created.id();
        assertThat(movement.debt().totalAmount()).isEqualByComparingTo("50000000");
        assertThat(movement.debt().capital().consistent()).isTrue();
        Measures afterDebt = measures(fx);
        assertThat(afterDebt.financialSignature).isEqualTo(beforeDebt.financialSignature);   // creating the debt and the disbursement moves no cash
        assertThat(afterDebt.expenseCount).isEqualTo(beforeDebt.expenseCount);
        assertThat(afterDebt.incomeCount).isEqualTo(beforeDebt.incomeCount);

        // ---------------------------------------------------------------- step 3: 15 interest payments reconciled with their expenses, chronologically
        Measures beforeReconcile = measures(fx);
        long reconciliationEventsBefore = auditCount(fx.accountId(), "DEBT_PAYMENT_EXPENSE_RECONCILED");
        Map<Long, String> rowsBeforeReconcile = new LinkedHashMap<>();
        expenseIds.values().forEach(id -> rowsBeforeReconcile.put(id, expenseCore(id)));
        currentUser.set(fx.partA());
        List<Spec> chronological = new ArrayList<>(SPECS);
        chronological.sort((a, b) -> a.date().compareTo(b.date()));
        for (Spec spec : chronological) {
            long expenseId = expenseIds.get(spec.label());
            var proposed = new ReconciliationPreviewCommand.ProposedPayment(DebtPaymentType.INSTALLMENT, Money.zeroCop(), cop(spec.amount()), spec.date(), fx.partA());
            ReconciliationPreviewResponse preview = reconciliationPort.preview(new ReconciliationPreviewCommand(fx.accountId(), debtId, null, expenseId, ReconciliationDifferenceTreatment.PAYMENT_ONLY, proposed));
            assertThat(preview.eligible()).as("expense " + spec.label() + " eligible").isTrue();
            assertThat(preview.requiredAcknowledgements()).as("no acknowledgements once the participant is corrected: " + spec.label()).isEmpty();
            var data = new ReconcileExpenseRequestData(expenseId, "Interés histórico del préstamo (gasto " + spec.label() + ")", ReconciliationDifferenceTreatment.PAYMENT_ONLY,
                    new LinkedHashSet<>(preview.requiredAcknowledgements()), preview.previewFingerprint());
            var response = registerPaymentPort.registerDebtPayment(new RegisterDebtPaymentCommand(fx.accountId(), debtId, DebtPaymentType.INSTALLMENT,
                    Money.zeroCop(), cop(spec.amount()), spec.date(), "Interés mensual", false, null, null, null, DebtPaymentCashflowTreatment.CASH_OUTFLOW, data));
            assertThat(response.payment().paymentKind()).isEqualTo("INTEREST_ONLY");
            assertThat(response.createdExpenseId()).isNull();
            assertThat(response.payment().reconciledExpenseId()).isEqualTo(expenseId);
        }

        // ---------------------------------------------------------------- step 4: assertions
        DebtResponse debt = debt(fx, debtId);
        assertThat(debt.capital().totalDisbursed()).isEqualByComparingTo("50000000");
        assertThat(debt.capital().initialPrincipal()).isEqualByComparingTo("30000000");
        assertThat(debt.capital().additionalDisbursementsTotal()).isEqualByComparingTo("20000000");
        assertThat(debt.capital().capitalAmortized()).isEqualByComparingTo("0");
        assertThat(debt.capital().pendingCapital()).isEqualByComparingTo("50000000");
        assertThat(debt.capital().consistent()).isTrue();
        assertThat(debt.remainingAmount()).isEqualByComparingTo("50000000");
        assertThat(debt.state()).isEqualTo("ACTIVE");
        assertThat(debt.interest().interestPaidTotal()).isEqualByComparingTo("6100000");
        assertThat(debt.interest().interestPaymentsCount()).isEqualTo(15);
        assertThat(debt.interest().lastInterestPaymentDate()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(debt.interest().expectedInterestPerPeriod()).isEqualByComparingTo("500000");
        assertThat(interestByYear(debtId, 2024)).isEqualByComparingTo("300000");
        assertThat(interestByYear(debtId, 2025)).isEqualByComparingTo("2300000");
        assertThat(interestByYear(debtId, 2026)).isEqualByComparingTo("3500000");

        assertThat(count("expenses WHERE account_id = " + fx.accountId() + " AND reconciled_debt_payment_id IS NOT NULL")).isEqualTo(15);
        assertThat(count("debt_payments WHERE debt_id = " + debtId + " AND status = 'ACTIVE'")).isEqualTo(15);
        assertThat(auditCount(fx.accountId(), "DEBT_PAYMENT_EXPENSE_RECONCILED") - reconciliationEventsBefore).isEqualTo(15);
        assertThat(count("expenses WHERE account_id = " + fx.accountId() + " AND source_type = 'DEBT_PAYMENT'")).isZero();

        Measures afterReconcile = measures(fx);
        assertThat(afterReconcile.expenseCount).isEqualTo(beforeReconcile.expenseCount);    // 0 new expenses
        assertThat(afterReconcile.incomeCount).isEqualTo(beforeReconcile.incomeCount);      // 0 new incomes
        assertThat(afterReconcile.cashTotals).isEqualTo(beforeReconcile.cashTotals);        // cash is identical: no duplicate
        assertThat(afterReconcile.monthlyCash).isEqualTo(beforeReconcile.monthlyCash);
        assertThat(afterReconcile.budgetByCategoryParticipant).isEqualTo(beforeReconcile.budgetByCategoryParticipant); // budget execution is identical
        assertThat(afterReconcile.budgetByCategory).isEqualTo(beforeReconcile.budgetByCategory);
        assertThat(afterReconcile.conceptual).isEqualTo(beforeReconcile.conceptual);
        for (var entry : rowsBeforeReconcile.entrySet()) {
            assertThat(expenseCore(entry.getKey())).as("original expense intact").isEqualTo(entry.getValue()); // date, amount, category, method, participant
        }
        report("RECONCILE", "cash=" + afterReconcile.cashTotals + " budgetP=" + afterReconcile.budgetByCategoryParticipant);
    }

    @Test
    void anExpenseLeftUnderAnotherParticipantRequiresAnExplicitAcknowledgementBeforeReconciling() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "50000000");
        long wrong = jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), fx.catCar(), fx.pmDebit(), fx.partB(), "Cuota carro", new BigDecimal("300000"), "COP", LocalDate.of(2025, 7, 31), "PAID", "ACTIVE", "SIMPLE", "IMPORT");
        currentUser.set(fx.partA());
        var proposed = new ReconciliationPreviewCommand.ProposedPayment(DebtPaymentType.INSTALLMENT, Money.zeroCop(), cop("300000"), LocalDate.of(2025, 7, 31), fx.partA());
        ReconciliationPreviewResponse preview = reconciliationPort.preview(new ReconciliationPreviewCommand(fx.accountId(), debt.id(), null, wrong, ReconciliationDifferenceTreatment.PAYMENT_ONLY, proposed));
        report("PARTICIPANT ACKNOWLEDGEMENT", "eligible=" + preview.eligible() + " required=" + preview.requiredAcknowledgements());
        assertThat(preview.requiredAcknowledgements()).contains("PARTICIPANT");
        var data = new ReconcileExpenseRequestData(wrong, "Sin reconocer la diferencia", ReconciliationDifferenceTreatment.PAYMENT_ONLY, new LinkedHashSet<>(), preview.previewFingerprint());
        assertThatThrownBy(() -> registerPaymentPort.registerDebtPayment(new RegisterDebtPaymentCommand(fx.accountId(), debt.id(), DebtPaymentType.INSTALLMENT,
                Money.zeroCop(), cop("300000"), LocalDate.of(2025, 7, 31), "Interés", false, null, null, null, DebtPaymentCashflowTreatment.CASH_OUTFLOW, data)))
                .isInstanceOf(DomainException.class);
        assertThat(count("debt_payments WHERE debt_id = " + debt.id())).isZero();
    }

    // ------------------------------------------------------------------------------------------ helpers

    private com.easyfinance.expenses.application.response.ExpenseResponse editParticipant(Fx fx, long expenseId, long participantId) {
        Map<String, Object> row = jdbc.queryForMap("SELECT category_id, payment_method_id, description, amount, expense_date FROM expenses WHERE id = ?", expenseId);
        return updateExpensePort.updateExpense(new UpdateExpenseCommand(fx.accountId(), expenseId, participantId, (Long) row.get("category_id"), (Long) row.get("payment_method_id"),
                (String) row.get("description"), Money.cop((BigDecimal) row.get("amount")), ((java.sql.Date) row.get("expense_date")).toLocalDate(), ExpensePaymentState.PAID));
    }

    private BigDecimal interestByYear(long debtId, int year) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(interest_amount), 0) FROM debt_payments WHERE debt_id = ? AND status = 'ACTIVE' AND EXTRACT(YEAR FROM payment_date) = ?", BigDecimal.class, debtId, year);
    }

    private String expenseCore(long id) {
        return jdbc.queryForMap("SELECT id, account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type, source_debt_payment_id, source_debt_id FROM expenses WHERE id = ?", id).toString();
    }

    private static Map<String, BigDecimal> normalize(Map<String, BigDecimal> map) {
        Map<String, BigDecimal> normalized = new LinkedHashMap<>();
        map.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> normalized.put(e.getKey(), e.getValue().setScale(2)));
        return normalized;
    }

    private void report(String title, String detail) {
        System.out.println("EF05-REHEARSAL [" + title + "] " + detail);
    }

    /** Every figure the rehearsal compares before and after each step. Participant-independent except the budget attribution. */
    private record Measures(String financialSignature, String monthlySignature, String cashTotals, String monthlyCash, String conceptual,
                            Map<String, BigDecimal> budgetByCategoryParticipant, Map<String, BigDecimal> budgetByCategory, long expenseCount, long incomeCount) {
    }

    private Measures measures(Fx fx) {
        StringBuilder cashTotals = new StringBuilder();
        StringBuilder conceptual = new StringBuilder();
        for (int year = 2024; year <= 2026; year++) {
            LocalDate from = LocalDate.of(year, 1, 1), to = LocalDate.of(year, 12, 31);
            CashflowSummaryResponse cash = analytics.getCashflowSummary(new CashflowSummaryQuery(fx.accountId(), from, to, null, null, null));
            cashTotals.append(year).append(':').append(cash.totalIncome().toPlainString()).append('|').append(cash.totalOutflow().toPlainString()).append('|').append(cash.netCashflow().toPlainString()).append(';');
            conceptual.append(analytics.getExpenseSummary(new com.easyfinance.analytics.application.query.ExpenseSummaryQuery(fx.accountId(), from, to, null, null, null, null, null, null)).totalExpensesConceptual().toPlainString()).append(';');
        }
        StringBuilder monthly = new StringBuilder();
        StringBuilder monthlyCash = new StringBuilder();
        for (YearMonth month = YearMonth.of(2024, 11); !month.isAfter(YearMonth.of(2026, 12)); month = month.plusMonths(1)) {
            MonthlySummaryResponse m = analytics.getMonthlySummary(fx.accountId(), month.getYear(), month.getMonthValue(), month.atDay(1), month.atEndOfMonth());
            monthly.append(month).append(':').append(m.totalIncome()).append('|').append(m.totalExpenses()).append('|').append(m.netBalance()).append('|').append(m.netCashBalance())
                    .append('|').append(m.totalDebtRemaining()).append('|').append(m.totalDebtPaidInMonth()).append(';');
            monthlyCash.append(month).append(':').append(m.totalIncome()).append('|').append(m.netCashBalance()).append(';');
        }
        Map<String, BigDecimal> byCategoryParticipant = new LinkedHashMap<>();
        Map<String, BigDecimal> byCategory = new LinkedHashMap<>();
        Map<Long, String> categoryNames = Map.of(fx.catCar(), "CARRO", fx.catHouse(), "CASA");
        for (YearMonth month : List.of(YearMonth.of(2025, 7), YearMonth.of(2025, 12))) {
            Map<CategoryParticipantKey, BigDecimal> sums = budgetExecution.sumManualExecutionByCategoryAndParticipant(fx.accountId(), month.atDay(1), month.atEndOfMonth(),
                    List.of(new CategoryParticipantKey(fx.catCar(), fx.partA()), new CategoryParticipantKey(fx.catCar(), fx.partB())));
            byCategoryParticipant.put(month + " CARRO P1", sums.getOrDefault(new CategoryParticipantKey(fx.catCar(), fx.partA()), BigDecimal.ZERO));
            byCategoryParticipant.put(month + " CARRO P2", sums.getOrDefault(new CategoryParticipantKey(fx.catCar(), fx.partB()), BigDecimal.ZERO));
        }
        for (YearMonth month = YearMonth.of(2024, 11); !month.isAfter(YearMonth.of(2026, 12)); month = month.plusMonths(1)) {
            Map<Long, BigDecimal> sums = budgetExecution.sumManualExecutionByCategory(fx.accountId(), month.atDay(1), month.atEndOfMonth(), List.copyOf(categoryNames.keySet()));
            for (Long category : categoryNames.keySet()) {
                byCategory.put(month + " " + categoryNames.get(category), sums.getOrDefault(category, BigDecimal.ZERO).setScale(2));
            }
        }
        return new Measures(analyticsSignatureWithoutDebtBlocks(fx), monthly.toString(), cashTotals.toString(), monthlyCash.toString(), conceptual.toString(),
                byCategoryParticipant, byCategory, count("expenses WHERE account_id = " + fx.accountId()), count("incomes WHERE account_id = " + fx.accountId()));
    }

    /** The shared signature (cash, conceptual, breakdowns by category/method and monthly series), measured per year. */
    private String analyticsSignatureWithoutDebtBlocks(Fx fx) {
        return analyticsSignature(fx.accountId());
    }
}
