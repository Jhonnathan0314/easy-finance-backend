package com.easyfinance.debts.application.usecase;

import com.easyfinance.analytics.application.port.out.AnalyticsQueryPort;
import com.easyfinance.analytics.application.query.CashflowSummaryQuery;
import com.easyfinance.analytics.application.query.ExpenseBreakdownQuery;
import com.easyfinance.analytics.application.query.ExpenseSummaryQuery;
import com.easyfinance.analytics.application.response.CashflowSummaryResponse;
import com.easyfinance.analytics.application.response.MonthlySummaryResponse;
import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort;
import com.easyfinance.debts.application.command.ReclassifyDebtPaymentCashflowTreatmentCommand;
import com.easyfinance.debts.application.command.ReconcileDebtPaymentExpenseCommand;
import com.easyfinance.debts.application.command.ReconcileExpenseRequestData;
import com.easyfinance.debts.application.command.ReconciliationPreviewCommand;
import com.easyfinance.debts.application.command.RegisterDebtPaymentCommand;
import com.easyfinance.debts.application.command.UnlinkDebtPaymentExpenseCommand;
import com.easyfinance.debts.application.command.UpdateDebtPaymentCommand;
import com.easyfinance.debts.application.port.in.CancelDebtPaymentPort;
import com.easyfinance.debts.application.port.in.CancelDebtPort;
import com.easyfinance.debts.application.port.in.DebtPaymentReconciliationPort;
import com.easyfinance.debts.application.port.in.ReclassifyDebtPaymentCashflowTreatmentPort;
import com.easyfinance.debts.application.port.in.RegisterDebtPaymentPort;
import com.easyfinance.debts.application.port.in.UpdateDebtPaymentPort;
import com.easyfinance.debts.application.response.DebtPaymentReconciliationResponse;
import com.easyfinance.debts.application.response.ReconciliationPreviewResponse;
import com.easyfinance.debts.domain.model.DebtPaymentCashflowTreatment;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.debts.domain.model.ReconciliationDifferenceTreatment;
import com.easyfinance.expenses.application.command.CreditCardClosingCommand;
import com.easyfinance.expenses.application.command.DuplicateExpenseCommand;
import com.easyfinance.expenses.application.command.UpdateExpenseCommand;
import com.easyfinance.expenses.application.port.in.CancelExpensePort;
import com.easyfinance.expenses.application.port.in.ConfirmCreditCardClosingPort;
import com.easyfinance.expenses.application.port.in.DuplicateExpensePort;
import com.easyfinance.expenses.application.port.in.UpdateExpensePort;
import com.easyfinance.expenses.application.port.out.ExpenseRepositoryPort;
import com.easyfinance.expenses.domain.model.Expense;
import com.easyfinance.expenses.domain.model.ExpenseReconciliation;
import com.easyfinance.expenses.domain.model.ExpensePaymentState;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.Money;
import com.easyfinance.shared.domain.NotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-03: reconciliation of an existing expense with an existing debt payment, against a real PostgreSQL (synthetic data only). */
@SpringBootTest(classes = {EasyFinanceApplication.class, DebtPaymentReconciliationIT.TestConfig.class})
@ActiveProfiles("test")
@Testcontainers
class DebtPaymentReconciliationIT {

    private static final LocalDate MAY_FROM = LocalDate.of(2026, 5, 1);
    private static final LocalDate MAY_TO = LocalDate.of(2026, 5, 31);
    private static final LocalDate PAY_DATE = LocalDate.of(2026, 5, 22);

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired private DebtPaymentReconciliationPort port;
    @Autowired private RegisterDebtPaymentPort registerPort;
    @Autowired private UpdateDebtPaymentPort updatePaymentPort;
    @Autowired private CancelDebtPaymentPort cancelPaymentPort;
    @Autowired private CancelDebtPort cancelDebtPort;
    @Autowired private ReclassifyDebtPaymentCashflowTreatmentPort reclassifyPort;
    @Autowired private UpdateExpensePort updateExpensePort;
    @Autowired private CancelExpensePort cancelExpensePort;
    @Autowired private DuplicateExpensePort duplicateExpensePort;
    @Autowired private ConfirmCreditCardClosingPort closingPort;
    @Autowired private ExpenseRepositoryPort expenseRepository;
    @Autowired private AnalyticsQueryPort analytics;
    @Autowired private BudgetExpenseExecutionQueryPort budgetExecution;
    @Autowired private TestCurrentUserProvider currentUser;
    @Autowired private FailingAuditPort auditPort;
    @Autowired private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @AfterEach
    void reset() {
        auditPort.fail.set(false);
        currentUser.clear();
        RequestIdempotencyContext.clear();
    }

    // ------------------------------------------------------------------------------------------ monetary scenarios

    @Test
    void equalAmountsCountASingleCashOutflowAndUnlinkRestoresEverythingExactly() {
        Fx fx = fixture(false);
        baseData(fx);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        long generated = generated(fx, payment, "1699442", PAY_DATE);
        long expense = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
        currentUser.set(fx.partA());

        String paymentRow = row("debt_payments", payment);
        String generatedRow = row("expenses", generated);
        String debtRow = row("debts", fx.debtId());
        String expenseCoreBefore = expenseCore(expense);
        Totals before = totals(fx, MAY_FROM, MAY_TO);
        Map<Long, BigDecimal> budgetBefore = budgetExecution.sumManualExecutionByCategory(fx.accountId(), MAY_FROM, MAY_TO, List.of(fx.catHouse(), fx.catOther()));
        assertThat(before.simpleOutflow).isEqualByComparingTo("2199442");
        assertThat(before.debtOutflow).isEqualByComparingTo("1699442");
        assertThat(before.net).isEqualByComparingTo("6101116");
        assertThat(before.conceptual).isEqualByComparingTo("3898884");
        assertThat(before.reconciliation.reconciledExpensesAmount()).isEqualByComparingTo("0");

        ReconciliationPreviewResponse preview = preview(fx, payment, expense, null);
        assertThat(preview.eligible()).isTrue();
        assertThat(preview.treatmentRequired()).isFalse();
        assertThat(preview.requiredAcknowledgements()).isEmpty();
        assertThat(preview.amounts().cashOutflowAmount()).isEqualByComparingTo("1699442");
        assertThat(preview.impact().range().cashBefore()).isEqualByComparingTo("3398884");
        assertThat(preview.impact().range().cashAfter()).isEqualByComparingTo("1699442");
        assertThat(preview.impact().range().conceptualBefore()).isEqualByComparingTo("3398884");
        assertThat(preview.impact().range().conceptualAfter()).isEqualByComparingTo("1699442");
        assertThat(preview.impact().budget().changes()).isFalse();

        DebtPaymentReconciliationResponse linked = reconcile(fx, payment, expense, null, preview, "Misma cuota hipotecaria");
        assertThat(linked.differenceTreatment()).isEqualTo("PAYMENT_ONLY");

        Totals after = totals(fx, MAY_FROM, MAY_TO);
        assertThat(after.simpleOutflow).isEqualByComparingTo("500000");
        assertThat(after.debtOutflow).isEqualByComparingTo("1699442");
        assertThat(after.net).isEqualByComparingTo("7800558");
        assertThat(after.conceptual).isEqualByComparingTo("2199442");
        assertThat(after.monthly.totalExpenses()).isEqualByComparingTo("2199442");
        assertThat(after.monthly.netBalance()).isEqualByComparingTo("7800558");
        assertThat(after.monthly.netCashBalance()).isEqualByComparingTo("7800558");
        assertThat(after.reconciliation.reconciledExpensesAmount()).isEqualByComparingTo("1699442");
        assertThat(after.reconciliation.cashDuplicateRemovedAmount()).isEqualByComparingTo("1699442");
        assertThat(after.reconciliation.excessPaidAmount()).isEqualByComparingTo("0");
        assertThat(after.reconciliation.recordDifferenceAmount()).isEqualByComparingTo("0");
        assertThat(after.reconciliation.paymentAboveExpenseAmount()).isEqualByComparingTo("0");

        // nothing financial was touched: payment, generated expense, debt, and the expense's own data
        assertThat(row("debt_payments", payment)).isEqualTo(paymentRow);
        assertThat(row("expenses", generated)).isEqualTo(generatedRow);
        assertThat(row("debts", fx.debtId())).isEqualTo(debtRow);
        assertThat(expenseCore(expense)).isEqualTo(expenseCoreBefore);
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).isEqualTo(3);
        // the legitimate manual budget execution is preserved (neither removed nor duplicated)
        assertThat(budgetExecution.sumManualExecutionByCategory(fx.accountId(), MAY_FROM, MAY_TO, List.of(fx.catHouse(), fx.catOther()))).isEqualTo(budgetBefore);
        assertThat(budgetExecution.sumManualExecutionByCategory(fx.accountId(), MAY_FROM, MAY_TO, List.of(fx.catHouse())).get(fx.catHouse())).isEqualByComparingTo("1699442");

        port.unlink(unlinkCmd(fx, payment, "Revertir la conciliación"));

        Totals restored = totals(fx, MAY_FROM, MAY_TO);
        assertThat(restored.signature()).isEqualTo(before.signature());
        assertThat(row("debt_payments", payment)).isEqualTo(paymentRow);
        assertThat(row("expenses", generated)).isEqualTo(generatedRow);
        assertThat(expenseCore(expense)).isEqualTo(expenseCoreBefore);
        assertThat(budgetExecution.sumManualExecutionByCategory(fx.accountId(), MAY_FROM, MAY_TO, List.of(fx.catHouse(), fx.catOther()))).isEqualTo(budgetBefore);
        assertThat(jdbc.queryForObject("SELECT reconciled_debt_payment_id FROM expenses WHERE id = ?", Long.class, expense)).isNull();
    }

    @Test
    void expenseGreaterThanPaymentSupportsBothExplicitTreatments() {
        for (ReconciliationDifferenceTreatment treatment : ReconciliationDifferenceTreatment.values()) {
            Fx fx = fixture(false);
            baseData(fx);
            long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
            generated(fx, payment, "1699442", PAY_DATE);
            long expense = expense(fx, "1699633", PAY_DATE, fx.partA(), fx.pmA());
            currentUser.set(fx.partA());

            // a treatment is mandatory when the amounts differ (never inferred)
            ReconciliationPreviewResponse undecided = preview(fx, payment, expense, null);
            assertThat(undecided.treatmentRequired()).isTrue();
            assertThat(undecided.differenceTreatment()).isNull();
            assertThat(undecided.allowedTreatments()).containsExactly("PAYMENT_ONLY", "PAYMENT_PLUS_EXCESS");
            assertThat(undecided.requiredAcknowledgements()).containsExactly("AMOUNT");
            assertThatThrownBy(() -> reconcile(fx, payment, expense, null, undecided, "Sin tratamiento"))
                    .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("RECONCILIATION_TREATMENT_REQUIRED"));

            ReconciliationPreviewResponse preview = preview(fx, payment, expense, treatment);
            reconcile(fx, payment, expense, treatment, preview, "Diferencia de 191 pesos revisada");

            Totals after = totals(fx, MAY_FROM, MAY_TO);
            boolean excess = treatment == ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS;
            assertThat(after.simpleOutflow).isEqualByComparingTo(excess ? "500191" : "500000");
            assertThat(after.debtOutflow).isEqualByComparingTo("1699442");
            assertThat(after.net).isEqualByComparingTo(excess ? "7800367" : "7800558");
            assertThat(after.conceptual).isEqualByComparingTo("2199633"); // original expense is the conceptual representative
            assertThat(after.reconciliation.reconciledExpensesAmount()).isEqualByComparingTo("1699633");
            assertThat(after.reconciliation.excessPaidAmount()).isEqualByComparingTo(excess ? "191" : "0");
            assertThat(after.reconciliation.recordDifferenceAmount()).isEqualByComparingTo(excess ? "0" : "191");
            assertThat(after.reconciliation.cashDuplicateRemovedAmount()).isEqualByComparingTo(excess ? "1699442" : "1699633");
            assertThat(after.reconciliation.paymentAboveExpenseAmount()).isEqualByComparingTo("0");
            // capital, interest and balance intact
            assertThat(jdbc.queryForObject("SELECT capital_amount FROM debt_payments WHERE id = ?", BigDecimal.class, payment)).isEqualByComparingTo("394111");
            assertThat(jdbc.queryForObject("SELECT interest_amount FROM debt_payments WHERE id = ?", BigDecimal.class, payment)).isEqualByComparingTo("1305331");
            assertThat(jdbc.queryForObject("SELECT remaining_amount FROM debts WHERE id = ?", BigDecimal.class, fx.debtId())).isEqualByComparingTo("100000000");
            // the excess is counted on the expense date, in cash by day
            var byDay = analytics.getCashflow(fx.accountId(), MAY_FROM, MAY_TO, com.easyfinance.analytics.application.query.CashflowGroupBy.DAY, null);
            assertThat(byDay.stream().map(i -> i.totalOutflow()).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(excess ? "2199633" : "2199442");
        }
    }

    @Test
    void paymentGreaterThanExpenseKeepsTheWholePaymentInCashAndOnlyAllowsPaymentOnly() {
        Fx fx = fixture(false);
        baseData(fx);
        long payment = payment(fx, "394111", "1305522", PAY_DATE, fx.partA()); // 1,699,633
        generated(fx, payment, "1699633", PAY_DATE);
        long expense = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
        currentUser.set(fx.partA());

        ReconciliationPreviewResponse preview = preview(fx, payment, expense, null);
        assertThat(preview.allowedTreatments()).containsExactly("PAYMENT_ONLY");
        assertThat(preview.treatmentRequired()).isTrue();
        assertThatThrownBy(() -> preview(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("RECONCILIATION_TREATMENT_INVALID"));

        ReconciliationPreviewResponse chosen = preview(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_ONLY);
        reconcile(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_ONLY, chosen, "El pago es el importe real");

        Totals after = totals(fx, MAY_FROM, MAY_TO);
        assertThat(after.debtOutflow).isEqualByComparingTo("1699633");
        assertThat(after.simpleOutflow).isEqualByComparingTo("500000");
        assertThat(after.net).isEqualByComparingTo("7800367");
        assertThat(after.conceptual).isEqualByComparingTo("2199442");
        assertThat(after.reconciliation.paymentAboveExpenseAmount()).isEqualByComparingTo("191");
        assertThat(after.reconciliation.recordDifferenceAmount()).isEqualByComparingTo("0");
        assertThat(after.reconciliation.excessPaidAmount()).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT capital_amount + interest_amount FROM debt_payments WHERE id = ?", BigDecimal.class, payment)).isEqualByComparingTo("1699633");
    }

    @Test
    void differentMonthsAreCountedOnceInTheirOwnPeriodsAndInTheRange() {
        Fx fx = fixture(false);
        long payment = payment(fx, "800000", "899800", LocalDate.of(2026, 6, 28), fx.partA()); // 1,699,800
        generated(fx, payment, "1699800", LocalDate.of(2026, 6, 28));
        long expense = expense(fx, "1700000", LocalDate.of(2026, 7, 2), fx.partA(), fx.pmA());
        currentUser.set(fx.partA());
        LocalDate jun1 = LocalDate.of(2026, 6, 1), jun30 = LocalDate.of(2026, 6, 30), jul1 = LocalDate.of(2026, 7, 1), jul31 = LocalDate.of(2026, 7, 31);

        Totals juneBefore = totals(fx, jun1, jun30), julyBefore = totals(fx, jul1, jul31), rangeBefore = totals(fx, jun1, jul31);
        assertThat(juneBefore.simpleOutflow).isEqualByComparingTo("0");
        assertThat(juneBefore.conceptual).isEqualByComparingTo("1699800");
        assertThat(julyBefore.simpleOutflow).isEqualByComparingTo("1700000");
        assertThat(rangeBefore.totalOutflow).isEqualByComparingTo("3399800");
        assertThat(rangeBefore.conceptual).isEqualByComparingTo("3399800");

        ReconciliationPreviewResponse preview = preview(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS);
        assertThat(preview.differences().monthDifferent()).isTrue();
        assertThat(preview.requiredAcknowledgements()).containsExactly("AMOUNT", "DATE", "MONTH_DIFFERENT");
        assertThat(preview.impact().periods()).extracting("period").containsExactly("2026-06", "2026-07");
        assertThat(preview.impact().paymentCashDate()).isEqualTo(LocalDate.of(2026, 6, 28));
        assertThat(preview.impact().excessCashDate()).isEqualTo(LocalDate.of(2026, 7, 2));
        assertThat(preview.impact().range().cashAfter()).isEqualByComparingTo("1700000");
        reconcile(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS, preview, "Pago a fin de mes");

        Totals juneAfter = totals(fx, jun1, jun30), julyAfter = totals(fx, jul1, jul31), rangeAfter = totals(fx, jun1, jul31);
        assertThat(juneAfter.debtOutflow).isEqualByComparingTo("1699800");
        assertThat(juneAfter.simpleOutflow).isEqualByComparingTo("0");
        assertThat(juneAfter.conceptual).isEqualByComparingTo("0");
        assertThat(julyAfter.simpleOutflow).isEqualByComparingTo("200"); // the excess lands on the expense date
        assertThat(julyAfter.conceptual).isEqualByComparingTo("1700000");
        assertThat(rangeAfter.totalOutflow).isEqualByComparingTo("1700000");
        assertThat(rangeAfter.conceptual).isEqualByComparingTo("1700000");
        // periods add up to the range: no double counting and nothing lost
        assertThat(juneAfter.totalOutflow.add(julyAfter.totalOutflow)).isEqualByComparingTo(rangeAfter.totalOutflow);
        assertThat(juneAfter.conceptual.add(julyAfter.conceptual)).isEqualByComparingTo(rangeAfter.conceptual);
        // payment-above-expense is attributed to the payment date, expense-based figures to the expense date
        assertThat(juneAfter.reconciliation.reconciledExpensesAmount()).isEqualByComparingTo("0");
        assertThat(julyAfter.reconciliation.reconciledExpensesAmount()).isEqualByComparingTo("1700000");
        assertThat(julyAfter.reconciliation.excessPaidAmount()).isEqualByComparingTo("200");
        assertThat(rangeAfter.reconciliation.excessPaidAmount()).isEqualByComparingTo("200");

        port.unlink(unlinkCmd(fx, payment, "Revisar tratamiento"));
        assertThat(totals(fx, jun1, jul31).signature()).isEqualTo(rangeBefore.signature());
        assertThat(totals(fx, jun1, jun30).signature()).isEqualTo(juneBefore.signature());
        assertThat(totals(fx, jul1, jul31).signature()).isEqualTo(julyBefore.signature());
    }

    @Test
    void differencesOfOppositeSignAreReportedSeparatelyAndNeverNetted() {
        Fx fx = fixture(false);
        long p1 = payment(fx, "100000", "600000", PAY_DATE, fx.partA());            // 700,000 vs expense 700,300 (+300, record difference)
        long e1 = expense(fx, "700300", PAY_DATE, fx.partA(), fx.pmA());
        long p2 = payment(fx, "100000", "700000", PAY_DATE.plusDays(1), fx.partA()); // 800,000 vs expense 799,700 (-300, payment above)
        long e2 = expense(fx, "799700", PAY_DATE.plusDays(1), fx.partA(), fx.pmA());
        currentUser.set(fx.partA());
        reconcile(fx, p1, e1, ReconciliationDifferenceTreatment.PAYMENT_ONLY, preview(fx, p1, e1, ReconciliationDifferenceTreatment.PAYMENT_ONLY), "Diferencia de registro");
        reconcile(fx, p2, e2, ReconciliationDifferenceTreatment.PAYMENT_ONLY, preview(fx, p2, e2, ReconciliationDifferenceTreatment.PAYMENT_ONLY), "Pago superior al gasto");

        var info = totals(fx, MAY_FROM, MAY_TO).reconciliation;
        assertThat(info.recordDifferenceAmount()).isEqualByComparingTo("300");
        assertThat(info.paymentAboveExpenseAmount()).isEqualByComparingTo("300");
        assertThat(info.reconciledExpensesAmount()).isEqualByComparingTo("1500000");
        assertThat(info.cashDuplicateRemovedAmount()).isEqualByComparingTo("1500000");
        assertThat(info.excessPaidAmount()).isEqualByComparingTo("0");
    }

    // ------------------------------------------------------------------------------------------ attribution / filters

    @Test
    void reconciledOperationFollowsTheOriginalExpenseAttributesAndFiltersPartitionTheTotal() {
        Fx fx = fixture(false);
        baseData(fx);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());       // the payment belongs to participant A
        generated(fx, payment, "1699442", PAY_DATE);
        long expense = expense(fx, "1699442", PAY_DATE, fx.partB(), fx.pmB());         // the original expense: participant B, method B
        currentUser.set(fx.partA());
        asAdmin(fx);

        CashflowSummaryResponse beforeA = cashflow(fx, fx.partA(), null, null);
        assertThat(beforeA.totalOutflow()).isEqualByComparingTo("2199442"); // Mercado + the payment (payment participant)

        ReconciliationPreviewResponse preview = preview(fx, payment, expense, null);
        assertThat(preview.requiredAcknowledgements()).containsExactly("PARTICIPANT", "PAYMENT_METHOD");
        reconcile(fx, payment, expense, null, preview, "Participante y medio distintos");

        CashflowSummaryResponse all = cashflow(fx, null, null, null);
        CashflowSummaryResponse a = cashflow(fx, fx.partA(), null, null);
        CashflowSummaryResponse b = cashflow(fx, fx.partB(), null, null);
        assertThat(b.totalDebtPaymentOutflow()).isEqualByComparingTo("1699442"); // cash follows the original expense (D2)
        assertThat(a.totalDebtPaymentOutflow()).isEqualByComparingTo("0");
        assertThat(a.totalOutflow().add(b.totalOutflow())).isEqualByComparingTo(all.totalOutflow());

        CashflowSummaryResponse pmA = cashflow(fx, null, null, fx.pmA());
        CashflowSummaryResponse pmB = cashflow(fx, null, null, fx.pmB());
        assertThat(pmB.totalDebtPaymentOutflow()).isEqualByComparingTo("1699442");
        assertThat(pmA.totalOutflow().add(pmB.totalOutflow())).isEqualByComparingTo(all.totalOutflow());

        CashflowSummaryResponse house = cashflow(fx, null, fx.catHouse(), null);
        CashflowSummaryResponse other = cashflow(fx, null, fx.catOther(), null);
        assertThat(house.totalDebtPaymentOutflow()).isEqualByComparingTo("1699442");
        assertThat(house.totalOutflow().add(other.totalOutflow())).isEqualByComparingTo(all.totalOutflow());

        // conceptual breakdowns: the original expense is counted once under its own attributes
        var byCategory = analytics.getExpensesByCategory(breakdown(fx, null, null, null));
        assertThat(byCategory).filteredOn(i -> i.categoryId().equals(fx.catHouse())).singleElement().satisfies(i -> assertThat(i.amount()).isEqualByComparingTo("1699442"));
        var byMethod = analytics.getExpensesByPaymentMethod(breakdown(fx, null, null, null));
        assertThat(byMethod).filteredOn(i -> i.paymentMethodId().equals(fx.pmB())).singleElement().satisfies(i -> assertThat(i.amount()).isEqualByComparingTo("1699442"));
        assertThat(byMethod.stream().map(i -> i.amount()).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(expenseSummary(fx, null).totalExpensesConceptual());
        var summaryB = expenseSummary(fx, fx.partB());
        var summaryA = expenseSummary(fx, fx.partA());
        assertThat(summaryB.totalExpensesConceptual().add(summaryA.totalExpensesConceptual())).isEqualByComparingTo(expenseSummary(fx, null).totalExpensesConceptual());
        // debt service keeps the payment's attributes (the payment participant), not the expense's
        assertThat(jdbc.queryForObject("SELECT participant_id FROM debt_payments WHERE id = ?", Long.class, payment)).isEqualTo(fx.partA());
    }

    @Test
    void globalBudgetExecutionKeepsCountingTheOriginalExpenseRegardlessOfParticipants() {
        Fx fx = fixture(false);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        generated(fx, payment, "1699442", PAY_DATE);
        long expense = expense(fx, "1699442", PAY_DATE, fx.partB(), fx.pmB());
        currentUser.set(fx.partA());
        asAdmin(fx);
        var keys = List.of(new BudgetExpenseExecutionQueryPort.CategoryParticipantKey(fx.catHouse(), fx.partA()), new BudgetExpenseExecutionQueryPort.CategoryParticipantKey(fx.catHouse(), fx.partB()));
        var before = budgetExecution.sumManualExecutionByCategoryAndParticipant(fx.accountId(), MAY_FROM, MAY_TO, keys);
        var byCategoryBefore = budgetExecution.sumManualExecutionByCategory(fx.accountId(), MAY_FROM, MAY_TO, List.of(fx.catHouse()));

        reconcile(fx, payment, expense, null, preview(fx, payment, expense, null), "Presupuesto sin cambios");

        assertThat(budgetExecution.sumManualExecutionByCategoryAndParticipant(fx.accountId(), MAY_FROM, MAY_TO, keys)).isEqualTo(before);
        assertThat(budgetExecution.sumManualExecutionByCategory(fx.accountId(), MAY_FROM, MAY_TO, List.of(fx.catHouse()))).isEqualTo(byCategoryBefore);
        assertThat(before.get(keys.get(1))).isEqualByComparingTo("1699442");
        assertThat(before).doesNotContainKey(keys.get(0)); // the payment's participant is not charged
    }

    // ------------------------------------------------------------------------------------------ stale previews

    @Test
    void aPreviewWithTheSameKindsOfDifferencesButDifferentAmountsOrDatesIsStale() {
        Fx fx = fixture(false);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        long expense = expense(fx, "1699633", PAY_DATE, fx.partA(), fx.pmA()); // +191
        currentUser.set(fx.partA());
        ReconciliationPreviewResponse preview = preview(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_ONLY);
        assertThat(preview.requiredAcknowledgements()).containsExactly("AMOUNT");

        jdbc.update("UPDATE expenses SET amount = 1699642 WHERE id = ?", expense); // now +200: same "AMOUNT" kind, other value
        assertThatThrownBy(() -> reconcile(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_ONLY, preview, "Confirmación vieja"))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("RECONCILIATION_PREVIEW_STALE"));
        assertThat(reconciledPayment(expense)).isNull();

        ReconciliationPreviewResponse fresh = preview(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_ONLY);
        assertThat(fresh.previewFingerprint()).isNotEqualTo(preview.previewFingerprint());
        jdbc.update("UPDATE expenses SET expense_date = ? WHERE id = ?", PAY_DATE.plusDays(1), expense); // a date change after the preview
        assertThatThrownBy(() -> reconcile(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_ONLY, fresh, "Fecha cambiada"))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("RECONCILIATION_PREVIEW_STALE"));

        // the fingerprint depends on the selected treatment too
        ReconciliationPreviewResponse onlyPayment = preview(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_ONLY);
        ReconciliationPreviewResponse plusExcess = preview(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS);
        assertThat(onlyPayment.previewFingerprint()).isNotEqualTo(plusExcess.previewFingerprint());
        assertThatThrownBy(() -> reconcile(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS, onlyPayment, "Huella de otro tratamiento"))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("RECONCILIATION_PREVIEW_STALE"));
        // the acknowledgements must match what the server computes
        assertThatThrownBy(() -> port.reconcile(new ReconcileDebtPaymentExpenseCommand(fx.accountId(), fx.debtId(), payment, new ReconcileExpenseRequestData(
                expense, "Sin confirmar diferencias", ReconciliationDifferenceTreatment.PAYMENT_ONLY, Set.of("AMOUNT"), onlyPayment.previewFingerprint()))))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("RECONCILIATION_DIFFERENCES_NOT_ACKNOWLEDGED"));
        assertThat(auditCountForAccount(fx.accountId())).isZero();
    }

    // ------------------------------------------------------------------------------------------ idempotency / conflicts

    @Test
    void repeatedRequestsAreIdempotentButADifferentTreatmentOrExpenseIsRejected() {
        Fx fx = fixture(false);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        long expense = expense(fx, "1699633", PAY_DATE, fx.partA(), fx.pmA());
        long other = expense(fx, "1699500", PAY_DATE, fx.partA(), fx.pmA());
        currentUser.set(fx.partA());
        ReconciliationPreviewResponse preview = preview(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS);
        DebtPaymentReconciliationResponse first = reconcile(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS, preview, "Excedente de seguro");
        Object reconciledAt = jdbc.queryForObject("SELECT reconciled_at FROM expenses WHERE id = ?", Object.class, expense);

        DebtPaymentReconciliationResponse again = reconcile(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS, preview, "Excedente de seguro");
        assertThat(again.expenseId()).isEqualTo(first.expenseId());
        assertThat(again.differenceTreatment()).isEqualTo("PAYMENT_PLUS_EXCESS");
        assertThat(jdbc.queryForObject("SELECT reconciled_at FROM expenses WHERE id = ?", Object.class, expense)).isEqualTo(reconciledAt);
        assertThat(auditCountForAccount(fx.accountId())).isEqualTo(1); // no duplicated audit event

        ReconciliationPreviewResponse samePairOtherTreatment = preview(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_ONLY);
        assertThatThrownBy(() -> reconcile(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_ONLY, samePairOtherTreatment, "Cambio silencioso"))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_PAYMENT_RECONCILIATION_TREATMENT_CONFLICT"));
        assertThatThrownBy(() -> reconcile(fx, payment, other, ReconciliationDifferenceTreatment.PAYMENT_ONLY, preview(fx, payment, other, ReconciliationDifferenceTreatment.PAYMENT_ONLY), "Otro gasto"))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_PAYMENT_ALREADY_RECONCILED"));
        assertThat(jdbc.queryForObject("SELECT reconciliation_difference_treatment FROM expenses WHERE id = ?", String.class, expense)).isEqualTo("PAYMENT_PLUS_EXCESS");
        assertThat(reconciledPayment(other)).isNull();

        // an expense already linked to another payment cannot be linked again
        long payment2 = payment(fx, "1", "1699499", PAY_DATE, fx.partA());
        ReconciliationPreviewResponse blocked = preview(fx, payment2, expense, ReconciliationDifferenceTreatment.PAYMENT_ONLY);
        assertThat(blocked.eligible()).isFalse();
        assertThat(blocked.blockingReasons()).contains("EXPENSE_ALREADY_RECONCILED");
        assertThatThrownBy(() -> reconcile(fx, payment2, expense, ReconciliationDifferenceTreatment.PAYMENT_ONLY, blocked, "Gasto ya conciliado"))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("EXPENSE_ALREADY_RECONCILED"));

        // unlink and a repeated unlink
        port.unlink(unlinkCmd(fx, payment, "Desvincular"));
        assertThatThrownBy(() -> port.unlink(unlinkCmd(fx, payment, "Desvincular otra vez")))
                .isInstanceOfSatisfying(NotFoundException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_PAYMENT_RECONCILIATION_NOT_FOUND"));
        assertThatThrownBy(() -> port.getReconciliation(fx.accountId(), fx.debtId(), payment))
                .isInstanceOfSatisfying(NotFoundException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_PAYMENT_RECONCILIATION_NOT_FOUND"));
        assertThat(auditCountForAccount(fx.accountId())).isEqualTo(2);
    }

    @Test
    void onlyTheKnownUniqueConstraintIsMappedToConflictAndOtherIntegrityViolationsKeepPropagating() {
        Fx fx = fixture(false);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        long e1 = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
        long e2 = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
        long userId = fx.userA();
        currentUser.set(fx.partA());
        ExpenseReconciliation toPayment = new ExpenseReconciliation(payment, com.easyfinance.expenses.domain.model.ReconciliationDifferenceTreatment.PAYMENT_ONLY, Instant.now(), userId);

        expenseRepository.saveReconciliation(expenseRepository.findByAccountIdAndId(fx.accountId(), e1).orElseThrow().reconcile(toPayment));
        assertThatThrownBy(() -> expenseRepository.saveReconciliation(expenseRepository.findByAccountIdAndId(fx.accountId(), e2).orElseThrow().reconcile(toPayment)))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_PAYMENT_ALREADY_RECONCILED"));

        ExpenseReconciliation toMissing = new ExpenseReconciliation(987654321L, com.easyfinance.expenses.domain.model.ReconciliationDifferenceTreatment.PAYMENT_ONLY, Instant.now(), userId);
        assertThatThrownBy(() -> expenseRepository.saveReconciliation(expenseRepository.findByAccountIdAndId(fx.accountId(), e2).orElseThrow().reconcile(toMissing)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .isNotInstanceOf(ConflictException.class);
    }

    // ------------------------------------------------------------------------------------------ eligibility

    @Test
    void ineligibleRecordsAreReportedInThePreviewAndRejectedOnConfirmation() {
        Fx fx = fixture(false);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        currentUser.set(fx.partA());
        Map<String, Long> expenses = new java.util.LinkedHashMap<>();
        expenses.put("EXPENSE_RECONCILIATION_EXPENSE_NOT_PAID", expenseWith(fx, "1699442", "PENDING", "ACTIVE", "SIMPLE", "MANUAL"));
        expenses.put("EXPENSE_RECONCILIATION_EXPENSE_NOT_ACTIVE", expenseWith(fx, "1699442", "PAID", "CANCELLED", "SIMPLE", "MANUAL"));
        expenses.put("EXPENSE_RECONCILIATION_EXPENSE_NOT_SIMPLE", expenseWith(fx, "1699442", "PENDING", "ACTIVE", "INSTALLMENT", "MANUAL"));
        long generatedExpense = generated(fx, payment(fx, "1", "1", PAY_DATE, fx.partA()), "2", PAY_DATE);
        expenses.put("EXPENSE_RECONCILIATION_EXPENSE_ORIGIN_NOT_ALLOWED", generatedExpense);
        for (var entry : expenses.entrySet()) {
            ReconciliationPreviewResponse p = preview(fx, payment, entry.getValue(), ReconciliationDifferenceTreatment.PAYMENT_ONLY);
            assertThat(p.eligible()).as(entry.getKey()).isFalse();
            assertThat(p.blockingReasons()).as(entry.getKey()).contains(entry.getKey());
            assertThatThrownBy(() -> reconcile(fx, payment, entry.getValue(), ReconciliationDifferenceTreatment.PAYMENT_ONLY, p, "Gasto no elegible"))
                    .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo(entry.getKey()));
            assertThat(reconciledPayment(entry.getValue())).isNull();
        }
        // the database also rejects an ineligible expense even if a path forgot to check
        long pending = expenses.get("EXPENSE_RECONCILIATION_EXPENSE_NOT_PAID");
        assertThatThrownBy(() -> jdbc.update("UPDATE expenses SET reconciled_debt_payment_id = ?, reconciliation_difference_treatment = 'PAYMENT_ONLY', reconciled_at = now(), reconciled_by = ? WHERE id = ?", payment, fx.userA(), pending))
                .isInstanceOf(DataIntegrityViolationException.class);

        // payment side
        Fx fx2 = fixture(false);
        currentUser.set(fx2.partA());
        long withheld = payment(fx2, "100", "0", PAY_DATE, fx2.partA());
        jdbc.update("UPDATE debt_payments SET cashflow_treatment = 'ALREADY_WITHHELD' WHERE id = ?", withheld);
        long cancelledPayment = payment(fx2, "100", "0", PAY_DATE, fx2.partA());
        jdbc.update("UPDATE debt_payments SET status = 'CANCELLED' WHERE id = ?", cancelledPayment);
        long exp = expense(fx2, "100", PAY_DATE, fx2.partA(), fx2.pmA());
        assertThat(preview(fx2, withheld, exp, null).blockingReasons()).contains("DEBT_PAYMENT_RECONCILIATION_PAYMENT_NOT_CASH_OUTFLOW");
        assertThat(preview(fx2, cancelledPayment, exp, null).blockingReasons()).contains("DEBT_PAYMENT_RECONCILIATION_PAYMENT_NOT_ACTIVE");
        assertThatThrownBy(() -> reconcile(fx2, withheld, exp, null, preview(fx2, withheld, exp, null), "Retenido en nómina"))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_PAYMENT_RECONCILIATION_PAYMENT_NOT_CASH_OUTFLOW"));

        // debt side: cancelled, derived (installment expense) and manual debt with budget impacts
        Fx cancelledDebt = fixture(false);
        currentUser.set(cancelledDebt.partA());
        long cdPayment = payment(cancelledDebt, "100", "0", PAY_DATE, cancelledDebt.partA());
        jdbc.update("UPDATE debts SET state = 'CANCELLED' WHERE id = ?", cancelledDebt.debtId());
        long cdExpense = expense(cancelledDebt, "100", PAY_DATE, cancelledDebt.partA(), cancelledDebt.pmA());
        assertThat(preview(cancelledDebt, cdPayment, cdExpense, null).blockingReasons()).contains("DEBT_RECONCILIATION_DEBT_CANCELLED");

        Fx derived = fixture(true);
        currentUser.set(derived.partA());
        long dPayment = payment(derived, "100", "0", PAY_DATE, derived.partA());
        long dExpense = expense(derived, "100", PAY_DATE, derived.partA(), derived.pmA());
        ReconciliationPreviewResponse dp = preview(derived, dPayment, dExpense, null);
        assertThat(dp.blockingReasons()).contains("DEBT_RECONCILIATION_DEBT_NOT_MANUAL", "DEBT_RECONCILIATION_BUDGET_IMPACT_NOT_SUPPORTED");
        assertThatThrownBy(() -> reconcile(derived, dPayment, dExpense, null, dp, "Deuda derivada"))
                .isInstanceOf(BusinessRuleViolationException.class);

        Fx impacted = fixture(false);
        currentUser.set(impacted.partA());
        long iPayment = payment(impacted, "100", "0", PAY_DATE, impacted.partA());
        long iExpense = expense(impacted, "100", PAY_DATE, impacted.partA(), impacted.pmA());
        long budget = jdbc.queryForObject("INSERT INTO budgets (account_id, year, month, status) VALUES (?,?,?,?) RETURNING id", Long.class, impacted.accountId(), 2026, 5, "ACTIVE");
        long sub = jdbc.queryForObject("INSERT INTO sub_budgets (account_id, budget_id, debt_id, name, planned_amount, planned_currency, spent_amount, spent_currency, status, source_type) VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, impacted.accountId(), budget, impacted.debtId(), "Derived", 500, "COP", 0, "COP", "ACTIVE", "DEBT_DERIVED");
        jdbc.update("INSERT INTO budget_impacts (account_id, budget_id, sub_budget_id, debt_id, period_year, period_month, expected_amount, expected_currency, paid_amount, paid_currency, status, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                impacted.accountId(), budget, sub, impacted.debtId(), 2026, 5, 500, "COP", 100, "COP", "ACTIVE", "DEBT_INSTALLMENT");
        assertThat(preview(impacted, iPayment, iExpense, null).blockingReasons()).contains("DEBT_RECONCILIATION_BUDGET_IMPACT_NOT_SUPPORTED");
    }

    @Test
    void securityIsolationAndOwnership() {
        Fx fx = fixture(false);
        Fx foreign = fixture(false);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        long expense = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
        long foreignExpense = expense(foreign, "1699442", PAY_DATE, foreign.partA(), foreign.pmA());
        long othersExpense = expense(fx, "1699442", PAY_DATE, fx.partB(), fx.pmA());

        currentUser.set(foreign.partA()); // not a member of fx's account
        assertThatThrownBy(() -> port.preview(new ReconciliationPreviewCommand(fx.accountId(), fx.debtId(), payment, expense, null, null)))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> port.findCandidates(fx.accountId(), fx.debtId(), payment, null, null)).isInstanceOf(NotFoundException.class);

        currentUser.set(fx.partA());
        // an expense of another account is never found through this account
        assertThatThrownBy(() -> port.preview(new ReconciliationPreviewCommand(fx.accountId(), fx.debtId(), payment, foreignExpense, null, null)))
                .isInstanceOfSatisfying(NotFoundException.class, ex -> assertThat(ex.code()).isEqualTo("EXPENSE_NOT_FOUND"));
        assertThatThrownBy(() -> reconcile(fx, payment, foreignExpense, null, preview(fx, payment, expense, null), "Cuenta cruzada"))
                .isInstanceOfSatisfying(NotFoundException.class, ex -> assertThat(ex.code()).isEqualTo("EXPENSE_NOT_FOUND"));
        // the composite FK forbids linking across accounts at the database level
        assertThatThrownBy(() -> jdbc.update("UPDATE expenses SET reconciled_debt_payment_id = ?, reconciliation_difference_treatment = 'PAYMENT_ONLY', reconciled_at = now(), reconciled_by = ? WHERE id = ?", payment, foreign.userA(), foreignExpense))
                .isInstanceOf(DataIntegrityViolationException.class);

        // a member who is not admin cannot reconcile somebody else's expense
        ReconciliationPreviewResponse p = preview(fx, payment, othersExpense, null);
        assertThatThrownBy(() -> reconcile(fx, payment, othersExpense, null, p, "Gasto ajeno"))
                .isInstanceOf(ForbiddenOperationException.class);
        asAdmin(fx);
        DebtPaymentReconciliationResponse byAdmin = reconcile(fx, payment, othersExpense, null, preview(fx, payment, othersExpense, null), "Administrador concilia");
        assertThat(byAdmin.expenseId()).isEqualTo(othersExpense);

        // candidates: the listing only contains expenses of this account, with reasons and differences, never auto-linked
        var candidates = port.findCandidates(fx.accountId(), fx.debtId(), payment, PAY_DATE.minusDays(5), PAY_DATE.plusDays(5));
        assertThat(candidates.candidates()).extracting(c -> c.expense().accountId()).containsOnly(fx.accountId());
        assertThat(candidates.paymentBlockingReasons()).contains("DEBT_PAYMENT_ALREADY_RECONCILED");
        assertThatThrownBy(() -> port.findCandidates(fx.accountId(), fx.debtId(), payment, PAY_DATE, PAY_DATE.plusDays(1000)))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("RECONCILIATION_CANDIDATE_RANGE_INVALID"));
    }

    @Test
    void candidatesAndDuplicateCheckAreInformationalOnly() {
        Fx fx = fixture(false);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        long near = expense(fx, "1699500", PAY_DATE.plusDays(1), fx.partA(), fx.pmA());
        expense(fx, "50000", PAY_DATE, fx.partA(), fx.pmA());
        long pending = expenseWith(fx, "1699442", "PENDING", "ACTIVE", "SIMPLE", "MANUAL");
        currentUser.set(fx.partA());

        var candidates = port.findCandidates(fx.accountId(), fx.debtId(), payment, null, null);
        assertThat(candidates.candidates()).extracting(c -> c.expense().id()).contains(near, pending);
        var nearCandidate = candidates.candidates().stream().filter(c -> c.expense().id().equals(near)).findFirst().orElseThrow();
        assertThat(nearCandidate.eligible()).isTrue();
        assertThat(nearCandidate.daysDifference()).isEqualTo(1);
        assertThat(nearCandidate.amountDifference()).isEqualByComparingTo("58");
        assertThat(candidates.candidates().stream().filter(c -> c.expense().id().equals(pending)).findFirst().orElseThrow().blockingReasons())
                .containsExactly("EXPENSE_RECONCILIATION_EXPENSE_NOT_PAID");
        // nothing was linked automatically
        assertThat(count("expenses WHERE account_id = " + fx.accountId() + " AND reconciled_debt_payment_id IS NOT NULL")).isZero();

        var duplicates = port.duplicateCheck(fx.accountId(), fx.debtId(), PAY_DATE, new BigDecimal("1699442"));
        assertThat(duplicates.possibleMatches()).extracting(m -> m.expense().id()).containsExactly(near);
        assertThat(auditCountForAccount(fx.accountId())).isZero();
    }

    // ------------------------------------------------------------------------------------------ mutation protection

    @Test
    void everyMutationPathIsBlockedWhileReconciledAndAllowedAfterUnlinking() {
        Fx fx = fixture(false);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        // The fixture inserts the payment directly; mirror the persisted debt balance that a real registration has
        // already reduced so the edit exercises the revert/apply path rather than a malformed payment state.
        jdbc.update("UPDATE debts SET remaining_amount = ? WHERE id = ?", new BigDecimal("98300558"), fx.debtId());
        long expense = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
        generated(fx, payment, "1699442", PAY_DATE);
        currentUser.set(fx.partA());
        asAdmin(fx);
        reconcile(fx, payment, expense, null, preview(fx, payment, expense, null), "Cuota hipotecaria");
        String expenseBefore = expenseCore(expense);

        // expense: financial edit / cancel / duplicate blocked; description allowed
        assertCode(() -> updateExpensePort.updateExpense(new UpdateExpenseCommand(fx.accountId(), expense, null, fx.catHouse(), fx.pmA(), "x", Money.cop(new BigDecimal("1699443")), PAY_DATE, ExpensePaymentState.PAID)), "EXPENSE_RECONCILED_FINANCIAL_EDIT_NOT_ALLOWED");
        assertCode(() -> updateExpensePort.updateExpense(new UpdateExpenseCommand(fx.accountId(), expense, null, fx.catOther(), fx.pmA(), "x", Money.cop(new BigDecimal("1699442")), PAY_DATE, ExpensePaymentState.PAID)), "EXPENSE_RECONCILED_FINANCIAL_EDIT_NOT_ALLOWED");
        assertCode(() -> updateExpensePort.updateExpense(new UpdateExpenseCommand(fx.accountId(), expense, null, fx.catHouse(), fx.pmB(), "x", Money.cop(new BigDecimal("1699442")), PAY_DATE, ExpensePaymentState.PAID)), "EXPENSE_RECONCILED_FINANCIAL_EDIT_NOT_ALLOWED");
        assertCode(() -> updateExpensePort.updateExpense(new UpdateExpenseCommand(fx.accountId(), expense, fx.partB(), fx.catHouse(), fx.pmA(), "x", Money.cop(new BigDecimal("1699442")), PAY_DATE, ExpensePaymentState.PAID)), "EXPENSE_RECONCILED_FINANCIAL_EDIT_NOT_ALLOWED");
        assertCode(() -> updateExpensePort.updateExpense(new UpdateExpenseCommand(fx.accountId(), expense, null, fx.catHouse(), fx.pmA(), "x", Money.cop(new BigDecimal("1699442")), PAY_DATE.plusDays(1), ExpensePaymentState.PAID)), "EXPENSE_RECONCILED_FINANCIAL_EDIT_NOT_ALLOWED");
        assertCode(() -> updateExpensePort.updateExpense(new UpdateExpenseCommand(fx.accountId(), expense, null, fx.catHouse(), fx.pmA(), "x", Money.cop(new BigDecimal("1699442")), PAY_DATE, ExpensePaymentState.PENDING)), "EXPENSE_RECONCILED_FINANCIAL_EDIT_NOT_ALLOWED");
        assertCode(() -> cancelExpensePort.cancelExpense(fx.accountId(), expense), "EXPENSE_RECONCILED_CANCEL_NOT_ALLOWED");
        assertCode(() -> duplicateExpensePort.duplicateExpense(new DuplicateExpenseCommand(fx.accountId(), expense, PAY_DATE, null, null, null)), "EXPENSE_RECONCILED_DUPLICATE_NOT_ALLOWED");
        assertThat(expenseCore(expense)).isEqualTo(expenseBefore);
        var renamed = updateExpensePort.updateExpense(new UpdateExpenseCommand(fx.accountId(), expense, null, fx.catHouse(), fx.pmA(), "Nueva descripción", Money.cop(new BigDecimal("1699442")), PAY_DATE, ExpensePaymentState.PAID));
        assertThat(renamed.description()).isEqualTo("Nueva descripción");
        assertThat(renamed.reconciledDebtPaymentId()).isEqualTo(payment);
        assertThat(expenseCore(expense)).isEqualTo(expenseBefore);

        // payment: financial edits flow through the payment as the single source of truth; cancellation remains blocked
        String debtBefore = row("debts", fx.debtId());
        var financialEdit = updatePaymentPort.updateDebtPayment(new UpdateDebtPaymentCommand(fx.accountId(), fx.debtId(), payment,
                DebtPaymentType.INSTALLMENT, Money.cop(new BigDecimal("394112")), Money.cop(new BigDecimal("1305331")), PAY_DATE, "n", fx.pmB(), "Descripción corregida"));
        assertThat(financialEdit.payment().amount()).isEqualByComparingTo("1699443");
        assertThat(jdbc.queryForObject("SELECT amount FROM expenses WHERE id = ?", BigDecimal.class, expense)).isEqualByComparingTo("1699443");
        assertThat(jdbc.queryForObject("SELECT description FROM expenses WHERE id = ?", String.class, expense)).isEqualTo("Descripción corregida");
        assertThat(jdbc.queryForObject("SELECT payment_method_id FROM expenses WHERE id = ?", Long.class, expense)).isEqualTo(fx.pmB());
        String debtAfterFinancialEdit = row("debts", fx.debtId());
        assertCode(() -> cancelPaymentPort.cancelDebtPayment(fx.accountId(), fx.debtId(), payment), "DEBT_PAYMENT_RECONCILED_CANCEL_NOT_ALLOWED");
        RequestIdempotencyContext.set("ef15-reconciled-update-01");
        var notesCommand = new UpdateDebtPaymentCommand(fx.accountId(), fx.debtId(), payment, DebtPaymentType.INSTALLMENT, Money.cop(new BigDecimal("394112")), Money.cop(new BigDecimal("1305331")), PAY_DATE, "Solo notas");
        var notes = updatePaymentPort.updateDebtPayment(notesCommand);
        var notesReplay = updatePaymentPort.updateDebtPayment(notesCommand);
        assertThat(notes.payment().notes()).isEqualTo("Solo notas");
        assertThat(notes.payment().reconciledExpenseId()).isEqualTo(expense);
        assertThat(notesReplay.payment().notes()).isEqualTo("Solo notas");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE aggregate_type = 'DEBT_PAYMENT' AND aggregate_id = ? AND event_type = 'DEBT_PAYMENT_UPDATED'", Long.class, payment)).isEqualTo(2);
        assertThat(row("debts", fx.debtId())).isEqualTo(debtAfterFinancialEdit);

        // debt cancellation and the EF-02 reclassification
        assertCode(() -> cancelDebtPort.cancelDebt(fx.accountId(), fx.debtId()), "DEBT_RECONCILED_CANCEL_NOT_ALLOWED");
        assertCode(() -> reclassifyPort.reclassifyCashflowTreatment(new ReclassifyDebtPaymentCashflowTreatmentCommand(fx.accountId(), fx.debtId(), payment, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Intento de retención")), "DEBT_PAYMENT_RECONCILED_CASHFLOW_TREATMENT_NOT_ALLOWED");
        assertThat(jdbc.queryForObject("SELECT cashflow_treatment FROM debt_payments WHERE id = ?", String.class, payment)).isEqualTo("CASH_OUTFLOW");
        assertThat(jdbc.queryForObject("SELECT state FROM debts WHERE id = ?", String.class, fx.debtId())).isEqualTo("ACTIVE");

        // after unlinking everything works again
        port.unlink(unlinkCmd(fx, payment, "Corregir datos"));
        cancelExpensePort.cancelExpense(fx.accountId(), expense);
        assertThat(jdbc.queryForObject("SELECT status FROM expenses WHERE id = ?", String.class, expense)).isEqualTo("CANCELLED");
    }

    @Test
    void creditCardClosingNeverTouchesReconciledExpenses() {
        Fx fx = fixture(false);
        asAdmin(fx);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        long reconciled = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.cardPm());
        long pending = expenseWithMethod(fx, "20000", "PENDING", fx.cardPm());
        currentUser.set(fx.partA());
        reconcile(fx, payment, reconciled, null, preview(fx, payment, reconciled, null), "Pagado con tarjeta");

        var result = closingPort.confirmClosing(new CreditCardClosingCommand(fx.accountId(), fx.cardPm(), MAY_FROM, MAY_TO, null, ExpensePaymentState.PAID, null));
        assertThat(result.updatedCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT payment_state FROM expenses WHERE id = ?", String.class, pending)).isEqualTo("PAID");
        assertThat(reconciledPayment(reconciled)).isEqualTo(payment);
        assertThat(jdbc.queryForObject("SELECT payment_state FROM expenses WHERE id = ?", String.class, reconciled)).isEqualTo("PAID");
    }

    // ------------------------------------------------------------------------------------------ new payments

    @Test
    void registeringAPaymentCanReconcileAnExistingExpenseInOneTransaction() {
        Fx fx = fixture(false);
        baseData(fx);
        long expense = expense(fx, "1699633", PAY_DATE, fx.partA(), fx.pmA());
        currentUser.set(fx.partA());

        var proposed = new ReconciliationPreviewCommand.ProposedPayment(DebtPaymentType.INSTALLMENT, Money.cop(new BigDecimal("394111")), Money.cop(new BigDecimal("1305331")), PAY_DATE, null);
        ReconciliationPreviewResponse preview = port.preview(new ReconciliationPreviewCommand(fx.accountId(), fx.debtId(), null, expense, ReconciliationDifferenceTreatment.PAYMENT_ONLY, proposed));
        assertThat(preview.eligible()).isTrue();
        assertThat(preview.paymentId()).isNull();
        assertThat(preview.payment().hasGeneratedExpense()).isFalse();
        String debtBefore = row("debts", fx.debtId());
        var data = new ReconcileExpenseRequestData(expense, "Pago ya digitado como gasto", ReconciliationDifferenceTreatment.PAYMENT_ONLY, new LinkedHashSet<>(preview.requiredAcknowledgements()), preview.previewFingerprint());

        // a stale preview rolls back the whole registration
        var stale = new ReconcileExpenseRequestData(expense, "Pago ya digitado como gasto", ReconciliationDifferenceTreatment.PAYMENT_ONLY, new LinkedHashSet<>(preview.requiredAcknowledgements()), "0".repeat(64));
        assertThatThrownBy(() -> registerPort.registerDebtPayment(registerCommand(fx, stale, false, null)))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("RECONCILIATION_PREVIEW_STALE"));
        assertThat(count("debt_payments WHERE debt_id = " + fx.debtId())).isZero();
        assertThat(row("debts", fx.debtId())).isEqualTo(debtBefore);

        // incompatible combinations are rejected before anything is persisted
        assertCode(() -> registerPort.registerDebtPayment(registerCommand(fx, data, true, null)), "DEBT_PAYMENT_RECONCILIATION_CREATE_EXPENSE_NOT_ALLOWED");
        assertCode(() -> registerPort.registerDebtPayment(registerCommand(fx, data, false, DebtPaymentCashflowTreatment.ALREADY_WITHHELD)), "DEBT_PAYMENT_RECONCILIATION_PAYMENT_NOT_CASH_OUTFLOW");
        assertThat(count("debt_payments WHERE debt_id = " + fx.debtId())).isZero();

        // audit failure rolls back the payment, the debt balance and the link
        auditPort.fail.set(true);
        assertThatThrownBy(() -> registerPort.registerDebtPayment(registerCommand(fx, data, false, null)))
                .isInstanceOf(IllegalStateException.class).hasMessage("Forced audit failure.");
        auditPort.fail.set(false);
        assertThat(count("debt_payments WHERE debt_id = " + fx.debtId())).isZero();
        assertThat(row("debts", fx.debtId())).isEqualTo(debtBefore);
        assertThat(reconciledPayment(expense)).isNull();
        assertThat(auditCountForAccount(fx.accountId())).isZero();

        // success: payment + balance + link + audit, and no generated expense
        var response = registerPort.registerDebtPayment(registerCommand(fx, data, false, null));
        long paymentId = response.payment().id();
        assertThat(response.createdExpenseId()).isNull();
        assertThat(response.payment().reconciledExpenseId()).isEqualTo(expense);
        assertThat(reconciledPayment(expense)).isEqualTo(paymentId);
        assertThat(count("expenses WHERE source_debt_payment_id = " + paymentId)).isZero();
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM debts WHERE id = ?", BigDecimal.class, fx.debtId())).isEqualByComparingTo("99605889");
        assertThat(jdbc.queryForObject("SELECT metadata_json->>'origin' FROM audit_events WHERE aggregate_id = ? AND metadata_json->>'origin' = 'REGISTER_PAYMENT'", String.class, paymentId)).isEqualTo("REGISTER_PAYMENT");
        Totals after = totals(fx, MAY_FROM, MAY_TO);
        assertThat(after.debtOutflow).isEqualByComparingTo("1699442");
        assertThat(after.simpleOutflow).isEqualByComparingTo("500000");
        assertThat(after.conceptual).isEqualByComparingTo("2199633");
    }

    // ------------------------------------------------------------------------------------------ audit

    @Test
    void linkAndUnlinkAreAuditedWithEveryRelevantFieldAndRollBackIfAuditFails() {
        Fx fx = fixture(false);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        long expense = expense(fx, "1699633", PAY_DATE.plusDays(2), fx.partB(), fx.pmB());
        asAdmin(fx);
        currentUser.set(fx.partA());
        ReconciliationPreviewResponse preview = preview(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS);

        auditPort.fail.set(true);
        assertThatThrownBy(() -> reconcile(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS, preview, "Fallará la auditoría"))
                .isInstanceOf(IllegalStateException.class);
        auditPort.fail.set(false);
        assertThat(reconciledPayment(expense)).isNull();
        assertThat(auditCountForAccount(fx.accountId())).isZero();

        reconcile(fx, payment, expense, ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS, preview, "  Seguro de la cuota  ");
        Map<String, Object> event = jdbc.queryForMap("SELECT * FROM audit_events WHERE aggregate_id = ? ORDER BY id DESC LIMIT 1", payment);
        assertThat(event.get("event_type")).isEqualTo("DEBT_PAYMENT_EXPENSE_RECONCILED");
        assertThat(event.get("aggregate_type")).isEqualTo("DEBT_PAYMENT");
        assertThat(((Number) event.get("actor_user_id")).longValue()).isEqualTo(fx.userA());
        assertThat(((Number) event.get("actor_participant_id")).longValue()).isEqualTo(fx.partA());
        assertThat(((Number) event.get("account_id")).longValue()).isEqualTo(fx.accountId());
        String metadata = event.get("metadata_json").toString();
        assertThat(metadata).contains("Seguro de la cuota").doesNotContain("  Seguro")
                .contains("\"expenseId\"").contains("\"paymentId\"").contains("\"debtId\"")
                .contains("PAYMENT_PLUS_EXCESS").contains("\"excessCashAmount\": \"191.00\"").contains("\"coveredAmount\": \"1699442.00\"")
                .contains("AMOUNT").contains("DATE").contains("PARTICIPANT")
                .contains(preview.previewFingerprint());
        assertThat(event.get("previous_state_json").toString()).contains("reconciledDebtPaymentId");
        assertThat(event.get("new_state_json").toString()).contains("PAYMENT_PLUS_EXCESS");
        assertThat(metadata.toLowerCase()).doesNotContain("password").doesNotContain("token");

        auditPort.fail.set(true);
        assertThatThrownBy(() -> port.unlink(unlinkCmd(fx, payment, "Fallará al desvincular")))
                .isInstanceOf(IllegalStateException.class);
        auditPort.fail.set(false);
        assertThat(reconciledPayment(expense)).isEqualTo(payment); // still linked: the unlink was rolled back
        assertThatThrownBy(() -> port.unlink(unlinkCmd(fx, payment, "  ")))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_PAYMENT_RECONCILIATION_REASON_INVALID"));
        port.unlink(unlinkCmd(fx, payment, "Desvinculación correcta"));
        Map<String, Object> reverted = jdbc.queryForMap("SELECT * FROM audit_events WHERE aggregate_id = ? ORDER BY id DESC LIMIT 1", payment);
        assertThat(reverted.get("event_type")).isEqualTo("DEBT_PAYMENT_EXPENSE_RECONCILIATION_REVERTED");
        assertThat(reverted.get("previous_state_json").toString()).contains("PAYMENT_PLUS_EXCESS");
        assertThat(reverted.get("metadata_json").toString()).contains("Desvinculación correcta");
        assertThat(auditCountForAccount(fx.accountId())).isEqualTo(2);
    }

    @Test
    void reasonsAreValidatedAfterTrimming() {
        Fx fx = fixture(false);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        long expense = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
        currentUser.set(fx.partA());
        ReconciliationPreviewResponse preview = preview(fx, payment, expense, null);
        for (String bad : new String[]{null, "", "    ", "  abc ", "x".repeat(501)}) {
            assertThatThrownBy(() -> reconcile(fx, payment, expense, null, preview, bad))
                    .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_PAYMENT_RECONCILIATION_REASON_INVALID"));
        }
        assertThat(reconciledPayment(expense)).isNull();
    }

    // ------------------------------------------------------------------------------------------ concurrency

    @Test
    void concurrentLinkAndExpenseCancellationNeverLeaveAReconciledCancelledExpense() throws Exception {
        for (int i = 0; i < 4; i++) {
            Fx fx = fixture(false);
            long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
            long expense = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
            currentUser.set(fx.partA());
            ReconciliationPreviewResponse preview = preview(fx, payment, expense, null);
            race(
                    () -> reconcile(fx, payment, expense, null, preview, "Concurrencia"),
                    () -> { cancelExpensePort.cancelExpense(fx.accountId(), expense); return null; });
            boolean reconciled = reconciledPayment(expense) != null;
            boolean cancelled = "CANCELLED".equals(jdbc.queryForObject("SELECT status FROM expenses WHERE id = ?", String.class, expense));
            assertThat(reconciled && cancelled).isFalse();
            assertThat(reconciled || cancelled).isTrue();
        }
    }

    @Test
    void concurrentLinkAndDebtCancellationOrReclassificationNeverLeaveInconsistentState() throws Exception {
        for (int i = 0; i < 4; i++) {
            Fx fx = fixture(false);
            long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
            long expense = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
            currentUser.set(fx.partA());
            ReconciliationPreviewResponse preview = preview(fx, payment, expense, null);
            race(
                    () -> reconcile(fx, payment, expense, null, preview, "Concurrencia con deuda"),
                    () -> { cancelDebtPort.cancelDebt(fx.accountId(), fx.debtId()); return null; });
            boolean reconciled = reconciledPayment(expense) != null;
            boolean debtCancelled = "CANCELLED".equals(jdbc.queryForObject("SELECT state FROM debts WHERE id = ?", String.class, fx.debtId()));
            assertThat(reconciled && debtCancelled).isFalse();
            assertThat(reconciled || debtCancelled).isTrue();
        }
        for (int i = 0; i < 4; i++) {
            Fx fx = fixture(false);
            long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
            long expense = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
            currentUser.set(fx.partA());
            ReconciliationPreviewResponse preview = preview(fx, payment, expense, null);
            race(
                    () -> reconcile(fx, payment, expense, null, preview, "Concurrencia con EF-02"),
                    () -> { reclassifyPort.reclassifyCashflowTreatment(new ReclassifyDebtPaymentCashflowTreatmentCommand(fx.accountId(), fx.debtId(), payment, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Retención en nómina")); return null; });
            boolean reconciled = reconciledPayment(expense) != null;
            boolean withheld = "ALREADY_WITHHELD".equals(jdbc.queryForObject("SELECT cashflow_treatment FROM debt_payments WHERE id = ?", String.class, payment));
            assertThat(reconciled && withheld).isFalse();
            assertThat(reconciled || withheld).isTrue();
        }
    }

    @Test
    void concurrentLinksOfTheSamePaymentWithDifferentExpensesLetExactlyOneWin() throws Exception {
        for (int i = 0; i < 4; i++) {
            Fx fx = fixture(false);
            long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
            long e1 = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
            long e2 = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
            currentUser.set(fx.partA());
            ReconciliationPreviewResponse p1 = preview(fx, payment, e1, null);
            ReconciliationPreviewResponse p2 = preview(fx, payment, e2, null);
            List<Object> results = race(
                    () -> reconcile(fx, payment, e1, null, p1, "Primero"),
                    () -> reconcile(fx, payment, e2, null, p2, "Segundo"));
            assertThat(results.stream().filter(r -> r instanceof DebtPaymentReconciliationResponse)).hasSize(1);
            assertThat(results.stream().filter(r -> r instanceof ConflictException)).hasSize(1);
            assertThat(count("expenses WHERE account_id = " + fx.accountId() + " AND reconciled_debt_payment_id IS NOT NULL")).isEqualTo(1);
            assertThat(auditCountForAccount(fx.accountId())).isEqualTo(1);
        }
    }

    @Test
    void concurrentLinkAndCreditCardClosingKeepStateConsistent() throws Exception {
        for (int i = 0; i < 4; i++) {
            Fx fx = fixture(false);
            asAdmin(fx);
            long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
            long expense = expenseWithMethod(fx, "1699442", "PENDING", fx.cardPm());
            currentUser.set(fx.partA());
            long paidSibling = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.cardPm());
            ReconciliationPreviewResponse preview = preview(fx, payment, paidSibling, null);
            race(
                    () -> reconcile(fx, payment, paidSibling, null, preview, "Concurrencia con cierre"),
                    () -> closingPort.confirmClosing(new CreditCardClosingCommand(fx.accountId(), fx.cardPm(), MAY_FROM, MAY_TO, null, ExpensePaymentState.PAID, null)));
            assertThat(reconciledPayment(paidSibling)).isEqualTo(payment); // the closing never undoes a link
            assertThat(jdbc.queryForObject("SELECT payment_state FROM expenses WHERE id = ?", String.class, paidSibling)).isEqualTo("PAID");
            assertThat(jdbc.queryForObject("SELECT payment_state FROM expenses WHERE id = ?", String.class, expense)).isEqualTo("PAID");
        }
    }


    // ------------------------------------------------------------------------------------------ review: isolated June/July case

    @Test
    void isolatedJuneJulyCaseIsConsistentForBothTreatmentsAcrossEveryAnalyticsView() {
        LocalDate jun1 = LocalDate.of(2026, 6, 1), jun30 = LocalDate.of(2026, 6, 30), jul1 = LocalDate.of(2026, 7, 1), jul31 = LocalDate.of(2026, 7, 31);
        for (ReconciliationDifferenceTreatment treatment : ReconciliationDifferenceTreatment.values()) {
            boolean excess = treatment == ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS;
            Fx fx = fixture(false);
            long payment = payment(fx, "800000", "899800", LocalDate.of(2026, 6, 28), fx.partA()); // 1,699,800
            generated(fx, payment, "1699800", LocalDate.of(2026, 6, 28));
            long expense = expense(fx, "1700000", LocalDate.of(2026, 7, 2), fx.partB(), fx.pmB());   // category: Casa
            currentUser.set(fx.partA());
            asAdmin(fx);
            var keys = List.of(fx.catHouse(), fx.catOther());
            var budgetJuneBefore = budgetExecution.sumManualExecutionByCategory(fx.accountId(), jun1, jun30, keys);
            var budgetJulyBefore = budgetExecution.sumManualExecutionByCategory(fx.accountId(), jul1, jul31, keys);
            Totals juneBefore = totals(fx, jun1, jun30), julyBefore = totals(fx, jul1, jul31), rangeBefore = totals(fx, jun1, jul31);

            reconcile(fx, payment, expense, treatment, preview(fx, payment, expense, treatment), "Caso aislado junio/julio");

            String expectedJulyCash = excess ? "200" : "0";
            String expectedRange = excess ? "1700000" : "1699800";
            // cashflow-summary
            for (Object[] period : new Object[][]{{jun1, jun30, "1699800", "0", "1699800"}, {jul1, jul31, "0", expectedJulyCash, expectedJulyCash}, {jun1, jul31, "1699800", expectedJulyCash, expectedRange}}) {
                CashflowSummaryResponse c = analytics.getCashflowSummary(new CashflowSummaryQuery(fx.accountId(), (LocalDate) period[0], (LocalDate) period[1], null, null, null));
                assertThat(c.totalDebtPaymentOutflow()).as("%s debt %s..%s", treatment, period[0], period[1]).isEqualByComparingTo((String) period[2]);
                assertThat(c.totalSimpleExpenseOutflow()).as("%s simple %s..%s", treatment, period[0], period[1]).isEqualByComparingTo((String) period[3]);
                assertThat(c.totalOutflow()).as("%s total %s..%s", treatment, period[0], period[1]).isEqualByComparingTo((String) period[4]).isEqualByComparingTo(c.totalDebtPaymentOutflow().add(c.totalSimpleExpenseOutflow()));
                assertThat(c.netCashflow()).isEqualByComparingTo(c.totalOutflow().negate());
                System.out.println("OBS|" + treatment + "|cashflow " + period[0] + ".." + period[1] + " debt=" + c.totalDebtPaymentOutflow() + " simple=" + c.totalSimpleExpenseOutflow() + " out=" + c.totalOutflow() + " net=" + c.netCashflow());
            }
            // monthly-summary / netCashBalance / conceptual
            MonthlySummaryResponse mJune = analytics.getMonthlySummary(fx.accountId(), 2026, 6, jun1, jun30).withIncomeBasis(true);
            MonthlySummaryResponse mJuly = analytics.getMonthlySummary(fx.accountId(), 2026, 7, jul1, jul31).withIncomeBasis(true);
            assertThat(mJune.netCashBalance()).isEqualByComparingTo("-1699800");
            assertThat(mJuly.netCashBalance()).isEqualByComparingTo(new BigDecimal(expectedJulyCash).negate());
            assertThat(mJune.totalExpenses()).isEqualByComparingTo("0");           // the generated expense is excluded, the original is in July
            assertThat(mJuly.totalExpenses()).isEqualByComparingTo("1700000");
            assertThat(mJune.netBalance()).isEqualByComparingTo("0");
            assertThat(mJuly.netBalance()).isEqualByComparingTo("-1700000");
            assertThat(mJune.totalDebtPaidInMonth()).isEqualByComparingTo("1699800");
            assertThat(mJuly.totalDebtPaidInMonth()).isEqualByComparingTo("0");
            System.out.println("OBS|" + treatment + "|monthly june cashBal=" + mJune.netCashBalance() + " expenses=" + mJune.totalExpenses() + " | july cashBal=" + mJuly.netCashBalance() + " expenses=" + mJuly.totalExpenses());
            // grouped flows
            var byMonth = analytics.getCashflow(fx.accountId(), jun1, jul31, com.easyfinance.analytics.application.query.CashflowGroupBy.MONTH, null);
            assertThat(byMonth).extracting("period").containsExactly("2026-06", "2026-07");
            assertThat(byMonth.get(0).totalOutflow()).isEqualByComparingTo("1699800");
            assertThat(byMonth.get(1).totalOutflow()).isEqualByComparingTo(expectedJulyCash);
            var byDay = analytics.getCashflow(fx.accountId(), jun1, jul31, com.easyfinance.analytics.application.query.CashflowGroupBy.DAY, null);
            assertThat(byDay.stream().map(i -> i.totalOutflow()).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(expectedRange);
            assertThat(byDay.stream().filter(i -> i.period().equals("2026-06-28")).findFirst().orElseThrow().debtPaymentOutflow()).isEqualByComparingTo("1699800");
            if (excess) {
                assertThat(byDay.stream().filter(i -> i.period().equals("2026-07-02")).findFirst().orElseThrow().simpleExpenseOutflow()).isEqualByComparingTo("200");
            } else {
                assertThat(byDay.stream().filter(i -> i.period().equals("2026-07-02")).findFirst().map(i -> i.totalOutflow()).orElse(BigDecimal.ZERO)).isEqualByComparingTo("0");
            }
            // filters: mutually exclusive groups add up to the unfiltered total; cash follows the ORIGINAL expense (participant B, method B)
            for (LocalDate[] range : new LocalDate[][]{{jun1, jun30}, {jul1, jul31}, {jun1, jul31}}) {
                BigDecimal all = flow(fx, range, null, null, null);
                assertThat(flow(fx, range, fx.partA(), null, null).add(flow(fx, range, fx.partB(), null, null))).isEqualByComparingTo(all);
                assertThat(flow(fx, range, null, fx.catHouse(), null).add(flow(fx, range, null, fx.catOther(), null))).isEqualByComparingTo(all);
                assertThat(flow(fx, range, null, null, fx.pmA()).add(flow(fx, range, null, null, fx.pmB()))).isEqualByComparingTo(all);
                assertThat(flow(fx, range, fx.partB(), null, null)).isEqualByComparingTo(all);
                assertThat(flow(fx, range, null, null, fx.pmB())).isEqualByComparingTo(all);
            }
            assertThat(flow(fx, new LocalDate[]{jun1, jul31}, fx.partA(), null, null)).isEqualByComparingTo("0");
            // conceptual breakdown over the range
            var byCategory = analytics.getExpensesByCategory(new ExpenseBreakdownQuery(fx.accountId(), jun1, jul31, null, null, null, null, null, null));
            assertThat(byCategory.stream().map(i -> i.amount()).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("1700000");
            assertThat(analytics.getExpenseSummary(new ExpenseSummaryQuery(fx.accountId(), jun1, jul31, null, null, null, null, null, null)).totalExpensesConceptual()).isEqualByComparingTo("1700000");
            // budget execution is unchanged (the original manual expense keeps executing the budget of July)
            assertThat(budgetExecution.sumManualExecutionByCategory(fx.accountId(), jun1, jun30, keys)).isEqualTo(budgetJuneBefore);
            assertThat(budgetExecution.sumManualExecutionByCategory(fx.accountId(), jul1, jul31, keys)).isEqualTo(budgetJulyBefore);
            assertThat(budgetJulyBefore.get(fx.catHouse())).isEqualByComparingTo("1700000");
            // informational fields, including ranges that contain only the payment date or only the expense date
            var june = totals(fx, jun1, jun30).reconciliation;
            var onlyPaymentDay = totals(fx, LocalDate.of(2026, 6, 28), LocalDate.of(2026, 6, 28)).reconciliation;
            var july = totals(fx, jul1, jul31).reconciliation;
            var onlyExpenseDay = totals(fx, LocalDate.of(2026, 7, 2), LocalDate.of(2026, 7, 2)).reconciliation;
            var range = totals(fx, jun1, jul31).reconciliation;
            for (var empty : List.of(june, onlyPaymentDay)) {
                assertThat(empty).isEqualTo(com.easyfinance.analytics.application.response.ReconciliationSummary.empty());
            }
            for (var full : List.of(july, onlyExpenseDay, range)) {
                assertThat(full.reconciledExpensesAmount()).isEqualByComparingTo("1700000");
                assertThat(full.cashDuplicateRemovedAmount()).isEqualByComparingTo(excess ? "1699800" : "1700000");
                assertThat(full.excessPaidAmount()).isEqualByComparingTo(excess ? "200" : "0");
                assertThat(full.recordDifferenceAmount()).isEqualByComparingTo(excess ? "0" : "200");
                assertThat(full.paymentAboveExpenseAmount()).isEqualByComparingTo("0");
            }
            System.out.println("OBS|" + treatment + "|info july=" + july);

            // reverting restores every view exactly
            port.unlink(unlinkCmd(fx, payment, "Revertir caso aislado"));
            assertThat(totals(fx, jun1, jun30).signature()).isEqualTo(juneBefore.signature());
            assertThat(totals(fx, jul1, jul31).signature()).isEqualTo(julyBefore.signature());
            assertThat(totals(fx, jun1, jul31).signature()).isEqualTo(rangeBefore.signature());
            assertThat(rangeBefore.totalOutflow).isEqualByComparingTo("3399800");
        }
    }

    // ------------------------------------------------------------------------------------------ review: candidates for any payment

    @Test
    void candidatesForAProposedPaymentUseTheSameServerEligibilityAndAnyRange() {
        Fx fx = fixture(false);
        asAdmin(fx);
        currentUser.set(fx.partA());
        long near = expense(fx, "1699500", PAY_DATE.plusDays(1), fx.partB(), fx.pmB());
        long far = expense(fx, "1699442", PAY_DATE.minusDays(45), fx.partA(), fx.pmA());
        long pending = expenseWith(fx, "1699442", "PENDING", "ACTIVE", "SIMPLE", "MANUAL");
        long generatedExpense = generated(fx, payment(fx, "1", "1", PAY_DATE, fx.partA()), "2", PAY_DATE);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        var proposed = new ReconciliationPreviewCommand.ProposedPayment(DebtPaymentType.INSTALLMENT, Money.cop(new BigDecimal("394111")), Money.cop(new BigDecimal("1305331")), PAY_DATE, null);

        var initial = port.findCandidatesForProposedPayment(fx.accountId(), fx.debtId(), proposed, null, null);
        assertThat(initial.from()).isEqualTo(PAY_DATE.minusDays(10));
        assertThat(initial.to()).isEqualTo(PAY_DATE.plusDays(10));
        assertThat(initial.paymentBlockingReasons()).isEmpty();
        assertThat(initial.candidates()).extracting(c -> c.expense().id()).contains(near, pending).doesNotContain(far, generatedExpense);
        var nearCandidate = initial.candidates().stream().filter(c -> c.expense().id().equals(near)).findFirst().orElseThrow();
        assertThat(nearCandidate.eligible()).isTrue();
        assertThat(nearCandidate.amountDifference()).isEqualByComparingTo("-58".replace("-", "")); // expense 1,699,500 - payment 1,699,442
        assertThat(nearCandidate.daysDifference()).isEqualTo(1);
        assertThat(nearCandidate.sameParticipant()).isFalse();
        assertThat(initial.candidates().stream().filter(c -> c.expense().id().equals(pending)).findFirst().orElseThrow().blockingReasons())
                .containsExactly("EXPENSE_RECONCILIATION_EXPENSE_NOT_PAID");

        // the window is only a starting point: a wider range finds the far expense, with no automatic amount tolerance
        var wide = port.findCandidatesForProposedPayment(fx.accountId(), fx.debtId(), proposed, PAY_DATE.minusDays(60), PAY_DATE.plusDays(10));
        assertThat(wide.candidates()).extracting(c -> c.expense().id()).contains(far);
        assertThat(wide.candidates().stream().filter(c -> c.expense().id().equals(far)).findFirst().orElseThrow().eligible()).isTrue();
        assertThat(wide.candidates().stream().filter(c -> c.expense().id().equals(far)).findFirst().orElseThrow().monthDifferent()).isTrue();

        // identical results as for the same payment once persisted
        var persisted = port.findCandidates(fx.accountId(), fx.debtId(), payment, null, null);
        assertThat(persisted.candidates().stream().map(c -> c.expense().id() + ":" + c.eligible() + ":" + c.amountDifference().toPlainString() + ":" + c.daysDifference()).toList())
                .isEqualTo(initial.candidates().stream().map(c -> c.expense().id() + ":" + c.eligible() + ":" + c.amountDifference().toPlainString() + ":" + c.daysDifference()).toList());

        // debt-level blocks come from the same service
        Fx derived = fixture(true);
        currentUser.set(derived.partA());
        var blocked = port.findCandidatesForProposedPayment(derived.accountId(), derived.debtId(), proposed, null, null);
        assertThat(blocked.paymentBlockingReasons()).contains("DEBT_RECONCILIATION_DEBT_NOT_MANUAL");
        // access control and validation
        currentUser.set(fx.partA());
        assertThatThrownBy(() -> port.findCandidatesForProposedPayment(fx.accountId(), fx.debtId(), proposed, PAY_DATE, PAY_DATE.plusDays(1000)))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("RECONCILIATION_CANDIDATE_RANGE_INVALID"));
        currentUser.set(derived.partA());
        assertThatThrownBy(() -> port.findCandidatesForProposedPayment(fx.accountId(), fx.debtId(), proposed, null, null)).isInstanceOf(NotFoundException.class);
        assertThat(count("expenses WHERE account_id = " + fx.accountId() + " AND reconciled_debt_payment_id IS NOT NULL")).isZero();
    }

    @Autowired private com.easyfinance.expenses.application.port.in.ListExpensesPort listExpensesPort;

    @Test
    void listExpensesHonoursTheDebtPaymentOriginFilter() {
        Fx fx = fixture(false);
        currentUser.set(fx.partA());
        long payment = payment(fx, "10", "0", PAY_DATE, fx.partA());
        long generatedExpense = generated(fx, payment, "10", PAY_DATE);
        long manual = expense(fx, "10", PAY_DATE, fx.partA(), fx.pmA());
        java.util.function.Function<Boolean, List<Long>> ids = origin -> listExpensesPort.listExpenses(new com.easyfinance.expenses.application.query.ListExpensesQuery(
                fx.accountId(), null, null, null, null, null, null, null, null, null, origin, new com.easyfinance.shared.application.PageQuery(0, 50), null)).content().stream().map(e -> e.id()).toList();
        assertThat(ids.apply(false)).containsExactly(manual);
        assertThat(ids.apply(true)).containsExactly(generatedExpense);
        assertThat(ids.apply(null)).containsExactlyInAnyOrder(manual, generatedExpense);
    }

    @Test
    void listExpensesUsesOneCanonicalRowForAReconciledPaymentBeforePagination() {
        Fx fx = fixture(false);
        currentUser.set(fx.partA());
        long payment = payment(fx, "10", "0", PAY_DATE, fx.partA());
        long generatedExpense = generated(fx, payment, "10", PAY_DATE);
        long originalExpense = expense(fx, "10", PAY_DATE, fx.partA(), fx.pmA());
        reconcile(fx, payment, originalExpense, null, preview(fx, payment, originalExpense, null), "Pago conciliado");

        var page = listExpensesPort.listExpenses(new com.easyfinance.expenses.application.query.ListExpensesQuery(
                fx.accountId(), null, null, null, null, null, null, null, null, null, null,
                new com.easyfinance.shared.application.PageQuery(0, 1), null));

        assertThat(page.totalElements()).isEqualTo(1);
        assertThat(page.content()).extracting(e -> e.id()).containsExactly(originalExpense);
        assertThat(page.content()).extracting(e -> e.id()).doesNotContain(generatedExpense);
    }

    // ------------------------------------------------------------------------------------------ review: stale unlink

    @Test
    void aDelayedUnlinkCannotRemoveADifferentCurrentReconciliation() {
        Fx fx = fixture(false);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        long first = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
        long second = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
        currentUser.set(fx.partA());
        reconcile(fx, payment, first, null, preview(fx, payment, first, null), "Primer vínculo");
        var reviewed = port.getReconciliation(fx.accountId(), fx.debtId(), payment); // what the first (delayed) request reviewed
        port.unlink(new UnlinkDebtPaymentExpenseCommand(fx.accountId(), fx.debtId(), payment, "Otro usuario desvincula", first, reviewed.reconciledAt()));
        reconcile(fx, payment, second, null, preview(fx, payment, second, null), "Nuevo vínculo distinto");
        long audits = auditCountForAccount(fx.accountId());

        // the delayed request still points to the first expense: it must NOT remove the new link
        assertThatThrownBy(() -> port.unlink(new UnlinkDebtPaymentExpenseCommand(fx.accountId(), fx.debtId(), payment, "Solicitud retrasada", first, reviewed.reconciledAt())))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("RECONCILIATION_LINK_STALE"));
        assertThat(reconciledPayment(second)).isEqualTo(payment);
        assertThat(auditCountForAccount(fx.accountId())).isEqualTo(audits);

        // same expense re-linked later: same expense id but a different link instance (reconciledAt) is also stale
        var current = port.getReconciliation(fx.accountId(), fx.debtId(), payment);
        assertThatThrownBy(() -> port.unlink(new UnlinkDebtPaymentExpenseCommand(fx.accountId(), fx.debtId(), payment, "Instante distinto", second, current.reconciledAt().minusSeconds(5))))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("RECONCILIATION_LINK_STALE"));
        assertThatThrownBy(() -> port.unlink(new UnlinkDebtPaymentExpenseCommand(fx.accountId(), fx.debtId(), payment, "Sin identidad", null, null)))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("RECONCILIATION_LINK_STALE"));
        assertThat(reconciledPayment(second)).isEqualTo(payment);
        port.unlink(new UnlinkDebtPaymentExpenseCommand(fx.accountId(), fx.debtId(), payment, "Vínculo revisado", second, current.reconciledAt()));
        assertThat(reconciledPayment(second)).isNull();
    }

    @Test
    void rapidConsecutiveLinksAlwaysHaveDistinctReconciledAtAtDatabasePrecision() {
        Fx fx = fixture(false);
        long payment = payment(fx, "394111", "1305331", PAY_DATE, fx.partA());
        long expense = expense(fx, "1699442", PAY_DATE, fx.partA(), fx.pmA());
        currentUser.set(fx.partA());
        java.util.Set<Instant> seen = new java.util.HashSet<>();
        for (int i = 0; i < 25; i++) {
            var linked = reconcile(fx, payment, expense, null, preview(fx, payment, expense, null), "Ciclo " + i + " de vinculación");
            assertThat(linked.reconciledAt()).isEqualTo(port.getReconciliation(fx.accountId(), fx.debtId(), payment).reconciledAt()); // response == stored value
            assertThat(seen.add(linked.reconciledAt())).as("cycle %d", i).isTrue();
            port.unlink(unlinkCmd(fx, payment, "Ciclo " + i + " de desvinculación"));
        }
    }

    @Test
    void paymentMethodComparisonIsNullWhenThePaymentHasNoGeneratedExpense() {
        Fx fx = fixture(false);
        long withGenerated = payment(fx, "100", "0", PAY_DATE, fx.partA());
        generated(fx, withGenerated, "100", PAY_DATE);
        long bare = payment(fx, "100", "0", PAY_DATE, fx.partA());
        long other = expense(fx, "100", PAY_DATE, fx.partA(), fx.pmB());
        currentUser.set(fx.partA());
        var compared = port.findCandidates(fx.accountId(), fx.debtId(), withGenerated, null, null).candidates().stream().filter(c -> c.expense().id().equals(other)).findFirst().orElseThrow();
        var notComparable = port.findCandidates(fx.accountId(), fx.debtId(), bare, null, null).candidates().stream().filter(c -> c.expense().id().equals(other)).findFirst().orElseThrow();
        var proposed = port.findCandidatesForProposedPayment(fx.accountId(), fx.debtId(), new ReconciliationPreviewCommand.ProposedPayment(DebtPaymentType.INSTALLMENT, Money.cop(new BigDecimal("100")), Money.cop(BigDecimal.ZERO), PAY_DATE, null), null, null)
                .candidates().stream().filter(c -> c.expense().id().equals(other)).findFirst().orElseThrow();
        assertThat(compared.samePaymentMethod()).isFalse();          // real, confirmed difference (generated expense uses pmA)
        assertThat(notComparable.samePaymentMethod()).isNull();      // unknown: not a difference
        assertThat(proposed.samePaymentMethod()).isNull();
        assertThat(preview(fx, bare, other, null).differences().paymentMethodDifferent()).isFalse();
        assertThat(preview(fx, bare, other, null).requiredAcknowledgements()).doesNotContain("PAYMENT_METHOD");
    }

    // ------------------------------------------------------------------------------------------ helpers

    private List<Object> race(Callable<Object> first, Callable<Object> second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> task : List.of(first, second)) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        return task.call();
                    } catch (DomainException ex) {
                        return ex;
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }

    private void assertCode(Callable<?> action, String code) {
        assertThatThrownBy(action::call).isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }

    private ReconciliationPreviewResponse preview(Fx fx, long paymentId, long expenseId, ReconciliationDifferenceTreatment treatment) {
        return port.preview(new ReconciliationPreviewCommand(fx.accountId(), fx.debtId(), paymentId, expenseId, treatment, null));
    }

    private DebtPaymentReconciliationResponse reconcile(Fx fx, long paymentId, long expenseId, ReconciliationDifferenceTreatment treatment, ReconciliationPreviewResponse preview, String reason) {
        return port.reconcile(new ReconcileDebtPaymentExpenseCommand(fx.accountId(), fx.debtId(), paymentId, new ReconcileExpenseRequestData(
                expenseId, reason, treatment, new LinkedHashSet<>(preview.requiredAcknowledgements()), preview.previewFingerprint())));
    }

    private RegisterDebtPaymentCommand registerCommand(Fx fx, ReconcileExpenseRequestData data, boolean createExpense, DebtPaymentCashflowTreatment treatment) {
        return new RegisterDebtPaymentCommand(fx.accountId(), fx.debtId(), DebtPaymentType.INSTALLMENT,
                Money.cop(new BigDecimal("394111")), Money.cop(new BigDecimal("1305331")), PAY_DATE, "Cuota", createExpense,
                createExpense ? fx.catHouse() : null, createExpense ? fx.pmA() : null, createExpense ? "Pago" : null, treatment, data);
    }

    private UnlinkDebtPaymentExpenseCommand unlinkCmd(Fx fx, long paymentId, String reason) {
        var current = port.getReconciliation(fx.accountId(), fx.debtId(), paymentId);
        return new UnlinkDebtPaymentExpenseCommand(fx.accountId(), fx.debtId(), paymentId, reason, current.expenseId(), current.reconciledAt());
    }

    private BigDecimal flow(Fx fx, LocalDate[] range, Long participantId, Long categoryId, Long paymentMethodId) {
        return analytics.getCashflowSummary(new CashflowSummaryQuery(fx.accountId(), range[0], range[1], participantId, categoryId, paymentMethodId)).totalOutflow();
    }

    private CashflowSummaryResponse cashflow(Fx fx, Long participantId, Long categoryId, Long paymentMethodId) {
        return analytics.getCashflowSummary(new CashflowSummaryQuery(fx.accountId(), MAY_FROM, MAY_TO, participantId, categoryId, paymentMethodId));
    }

    private ExpenseBreakdownQuery breakdown(Fx fx, Long categoryId, Long paymentMethodId, Long participantId) {
        return new ExpenseBreakdownQuery(fx.accountId(), MAY_FROM, MAY_TO, categoryId, paymentMethodId, participantId, null, null, null);
    }

    private com.easyfinance.analytics.application.response.ExpenseSummaryResponse expenseSummary(Fx fx, Long participantId) {
        return analytics.getExpenseSummary(new ExpenseSummaryQuery(fx.accountId(), MAY_FROM, MAY_TO, null, null, participantId, null, null, null));
    }

    /** Every figure that must return to its previous value when a reconciliation is reverted. */
    private Totals totals(Fx fx, LocalDate from, LocalDate to) {
        CashflowSummaryResponse cash = analytics.getCashflowSummary(new CashflowSummaryQuery(fx.accountId(), from, to, null, null, null));
        var expenses = analytics.getExpenseSummary(new ExpenseSummaryQuery(fx.accountId(), from, to, null, null, null, null, null, null));
        MonthlySummaryResponse monthly = analytics.getMonthlySummary(fx.accountId(), from.getYear(), from.getMonthValue(), from, to).withIncomeBasis(true); // cash/received view: these tests protect cash and legacy net balance, not income by period
        String categories = analytics.getExpensesByCategory(new ExpenseBreakdownQuery(fx.accountId(), from, to, null, null, null, null, null, null)).toString();
        String methods = analytics.getExpensesByPaymentMethod(new ExpenseBreakdownQuery(fx.accountId(), from, to, null, null, null, null, null, null)).toString();
        String series = analytics.getCashflow(fx.accountId(), from, to, com.easyfinance.analytics.application.query.CashflowGroupBy.DAY, null).toString();
        return new Totals(cash.totalSimpleExpenseOutflow(), cash.totalDebtPaymentOutflow(), cash.totalOutflow(), cash.netCashflow(), expenses.totalExpensesConceptual(), monthly, cash.reconciliation(),
                categories + methods + series);
    }

    private record Totals(BigDecimal simpleOutflow, BigDecimal debtOutflow, BigDecimal totalOutflow, BigDecimal net, BigDecimal conceptual,
                          MonthlySummaryResponse monthly, com.easyfinance.analytics.application.response.ReconciliationSummary reconciliation, String breakdowns) {
        /** Everything that is a pure function of the data (no timestamps), including the informational block. */
        String signature() {
            return simpleOutflow.toPlainString() + "|" + debtOutflow.toPlainString() + "|" + totalOutflow.toPlainString() + "|" + net.toPlainString() + "|" + conceptual.toPlainString()
                    + "|" + monthly.totalExpenses() + "|" + monthly.netBalance() + "|" + monthly.netCashBalance() + "|" + monthly.totalDebtPaidInMonth()
                    + "|" + reconciliation + "|" + monthly.reconciliation() + "|" + breakdowns;
        }
    }

    // ---- fixtures ----

    private Fx fixture(boolean derivedDebt) {
        long n = System.nanoTime();
        long userA = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?,?,?,?) RETURNING id", Long.class, "ef03a-" + n + "@example.com", "hash", "A", "ACTIVE");
        long partA = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, userA, "A", "ACTIVE");
        long userB = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?,?,?,?) RETURNING id", Long.class, "ef03b-" + n + "@example.com", "hash", "B", "ACTIVE");
        long partB = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, userB, "B", "ACTIVE");
        long accountId = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES (?,?) RETURNING id", Long.class, "EF03 " + n, "ACTIVE");
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", accountId, partA, "ACCOUNT_MEMBER", "ACTIVE");
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", accountId, partB, "ACCOUNT_MEMBER", "ACTIVE");
        long catHouse = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, accountId, "Casa" + n, "casa" + n, "EXPENSE", "ACTIVE");
        long catOther = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, accountId, "Otros" + n, "otros" + n, "EXPENSE", "ACTIVE");
        long catIncome = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, accountId, "Nomina" + n, "nomina" + n, "INCOME", "ACTIVE");
        long pmA = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, accountId, "DebitoA" + n, "debitoa" + n, "DEBIT_CARD", "ACTIVE");
        long pmB = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, accountId, "DebitoB" + n, "debitob" + n, "DEBIT_CARD", "ACTIVE");
        long card = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, accountId, "Tarjeta" + n, "tarjeta" + n, "CREDIT_CARD", "ACTIVE");
        long debtId;
        if (derivedDebt) {
            long origin = jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type) VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                    Long.class, accountId, catOther, pmA, partA, "Laptop", 1000, "COP", LocalDate.of(2026, 5, 1), "PENDING", "ACTIVE", "INSTALLMENT");
            debtId = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, origin_expense_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, installment_count, installment_amount, installment_currency, start_date, end_date, state) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                    Long.class, accountId, partA, origin, "INSTALLMENT_EXPENSE", "Laptop", 1000, 1000, "COP", 900, "COP", 2, 500, "COP", LocalDate.of(2026, 5, 1), LocalDate.of(2026, 7, 1), "ACTIVE");
            long budget = jdbc.queryForObject("INSERT INTO budgets (account_id, year, month, status) VALUES (?,?,?,?) RETURNING id", Long.class, accountId, 2026, 5, "ACTIVE");
            long sub = jdbc.queryForObject("INSERT INTO sub_budgets (account_id, budget_id, debt_id, name, planned_amount, planned_currency, spent_amount, spent_currency, status, source_type) VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id",
                    Long.class, accountId, budget, debtId, "Derived", 500, "COP", 0, "COP", "ACTIVE", "DEBT_DERIVED");
            jdbc.update("INSERT INTO budget_impacts (account_id, budget_id, sub_budget_id, debt_id, period_year, period_month, expected_amount, expected_currency, paid_amount, paid_currency, status, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    accountId, budget, sub, debtId, 2026, 5, 500, "COP", 100, "COP", "ACTIVE", "DEBT_INSTALLMENT");
        } else {
            debtId = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, start_date, state) VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                    Long.class, accountId, partA, "MANUAL", "Hipoteca sintética " + n, 100000000, 100000000, "COP", 100000000, "COP", LocalDate.of(2026, 1, 1), "ACTIVE");
        }
        return new Fx(accountId, debtId, partA, partB, userA, catHouse, catOther, catIncome, pmA, pmB, card);
    }

    private void asAdmin(Fx fx) {
        jdbc.update("UPDATE account_participants SET role = 'ACCOUNT_ADMIN' WHERE account_id = ? AND participant_id = ?", fx.accountId(), fx.partA());
    }

    private void baseData(Fx fx) {
        jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,?,?,?)",
                fx.accountId(), fx.catIncome(), fx.partA(), "Nómina", 10_000_000, "COP", LocalDate.of(2026, 5, 2), "ACTIVE");
        jdbc.update("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                fx.accountId(), fx.catOther(), fx.pmA(), fx.partA(), "Mercado", 500_000, "COP", LocalDate.of(2026, 5, 11), "PAID", "ACTIVE", "SIMPLE");
    }

    private long payment(Fx fx, String capital, String interest, LocalDate date, long participantId) {
        BigDecimal c = new BigDecimal(capital), i = new BigDecimal(interest);
        return jdbc.queryForObject("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, currency, payment_date, notes, status) VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), fx.debtId(), participantId, "INSTALLMENT", c.add(i), c, i, "COP", date, "Cuota", "ACTIVE");
    }

    /** The expense generated from a payment (source_type DEBT_PAYMENT), as created by the existing createExpense flow. */
    private long generated(Fx fx, long paymentId, String amount, LocalDate date) {
        return jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type, source_debt_payment_id, source_debt_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), fx.catHouse(), fx.pmA(), fx.partA(), "Pago deuda", new BigDecimal(amount), "COP", date, "PAID", "ACTIVE", "SIMPLE", "DEBT_PAYMENT", paymentId, fx.debtId());
    }

    private long expense(Fx fx, String amount, LocalDate date, long participantId, long paymentMethodId) {
        return jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), fx.catHouse(), paymentMethodId, participantId, "Cuota casa", new BigDecimal(amount), "COP", date, "PAID", "ACTIVE", "SIMPLE", "IMPORT");
    }

    private long expenseWith(Fx fx, String amount, String paymentState, String status, String type, String source) {
        return jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), fx.catHouse(), fx.pmA(), fx.partA(), "Gasto " + type, new BigDecimal(amount), "COP", PAY_DATE, paymentState, status, type, source);
    }

    private long expenseWithMethod(Fx fx, String amount, String paymentState, long methodId) {
        return jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), fx.catOther(), methodId, fx.partA(), "Tarjeta", new BigDecimal(amount), "COP", PAY_DATE, paymentState, "ACTIVE", "SIMPLE", "MANUAL");
    }

    private Long reconciledPayment(long expenseId) {
        return jdbc.queryForObject("SELECT reconciled_debt_payment_id FROM expenses WHERE id = ?", Long.class, expenseId);
    }

    private long count(String fromWhere) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + fromWhere, Long.class);
    }

    private long auditCountForAccount(long accountId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Long.class, accountId);
    }

    private String row(String table, long id) {
        return jdbc.queryForMap("SELECT * FROM " + table + " WHERE id = ?", id).toString();
    }

    /** Every column of the expense except updated_at (touched by the notes/description edit) and the reconciliation columns. */
    private String expenseCore(long id) {
        return jdbc.queryForMap("SELECT id, account_id, category_id, payment_method_id, participant_id, amount, currency, expense_date, payment_state, status, expense_type, source_type, source_debt_payment_id, source_debt_id FROM expenses WHERE id = ?", id).toString();
    }

    record Fx(long accountId, long debtId, long partA, long partB, long userA, long catHouse, long catOther, long catIncome, long pmA, long pmB, long cardPm) {
    }

    @TestConfiguration
    static class TestConfig {
        @Bean
        @Primary
        TestCurrentUserProvider testCurrentUserProvider(JdbcTemplate jdbc) {
            return new TestCurrentUserProvider(jdbc);
        }

        @Bean
        @Primary
        FailingAuditPort failingAuditPort(@Qualifier("jdbcAuditEventAdapter") AuditEventPort delegate) {
            return new FailingAuditPort(delegate);
        }
    }

    static class FailingAuditPort implements AuditEventPort {
        private final AuditEventPort delegate;
        final AtomicBoolean fail = new AtomicBoolean();

        FailingAuditPort(AuditEventPort delegate) {
            this.delegate = delegate;
        }

        @Override
        public void record(AuditEvent event) {
            delegate.record(event);
            if (fail.get()) {
                throw new IllegalStateException("Forced audit failure.");
            }
        }
    }

    static class TestCurrentUserProvider implements CurrentUserProvider {
        private final JdbcTemplate jdbc;
        private final AtomicReference<Long> participantId = new AtomicReference<>();

        TestCurrentUserProvider(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        void set(Long participantId) {
            this.participantId.set(participantId);
        }

        void clear() {
            participantId.set(null);
        }

        @Override
        public Optional<CurrentUser> currentUser() {
            Long pid = participantId.get();
            Long userId = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, pid);
            return Optional.of(new CurrentUser(userId, pid, "ef03@example.com", Set.of("USER"), true));
        }
    }
}
