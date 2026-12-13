package com.easyfinance.debts.application.usecase;

import com.easyfinance.expenses.application.command.CreateExpenseCommand;
import com.easyfinance.expenses.application.command.CreateInstallmentExpenseCommand;
import com.easyfinance.expenses.application.command.DuplicateExpenseCommand;
import com.easyfinance.expenses.application.port.in.CreateExpensePort;
import com.easyfinance.expenses.application.port.in.CreateInstallmentExpensePort;
import com.easyfinance.expenses.application.port.in.DuplicateExpensePort;
import com.easyfinance.expenses.application.response.ExpenseResponse;
import com.easyfinance.expenses.domain.model.ExpensePaymentState;
import com.easyfinance.income.application.command.CreateIncomeCommand;
import com.easyfinance.income.application.port.in.CreateIncomePort;
import com.easyfinance.income.application.port.in.CancelIncomePort;
import com.easyfinance.income.application.port.in.DuplicateIncomePort;
import com.easyfinance.income.application.response.IncomeResponse;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Ef15ExpenseIncomeIdempotencyIT extends InterestOnlyITSupport {
    @Autowired CreateExpensePort createExpensePort;
    @Autowired CreateInstallmentExpensePort createInstallmentExpensePort;
    @Autowired DuplicateExpensePort duplicateExpensePort;
    @Autowired CreateIncomePort createIncomePort;
    @Autowired CancelIncomePort cancelIncomePort;
    @Autowired DuplicateIncomePort duplicateIncomePort;

    @AfterEach void clearKey() { RequestIdempotencyContext.clear(); }

    @Test
    void expensesReplayAndConcurrentRequestsCreateOneRow() throws Exception {
        Fx fx = fixture();
        ExpenseResponse first = expense(fx, "ef15-expense-001", "90000");
        ExpenseResponse replay = expense(fx, "ef15-expense-001", "90000");
        assertThat(replay.id()).isEqualTo(first.id());
        assertThatThrownBy(() -> expense(fx, "ef15-expense-001", "91000")).hasMessageContaining("idempotency");
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 6; i++) calls.add(() -> expense(fx, "ef15-expense-race", "70000"));
        List<Object> results = raceAll(calls);
        assertThat(results.stream().map(r -> ((ExpenseResponse) r).id()).distinct()).hasSize(1);
    }

    @Test
    void incomesReplayAndContentConflictAreAccountScoped() {
        Fx fx = fixture();
        IncomeResponse first = income(fx, "ef15-income-001", "120000");
        assertThat(income(fx, "ef15-income-001", "120000").id()).isEqualTo(first.id());
        assertThatThrownBy(() -> income(fx, "ef15-income-001", "130000")).hasMessageContaining("idempotency");
    }

    @Test
    void installmentAndDuplicateExpensesReplayWithoutCreatingSecondFinancialRecords() {
        Fx fx = fixture();
        ExpenseResponse installment = installment(fx, "ef15-installment-001");
        assertThat(installment(fx, "ef15-installment-001").id()).isEqualTo(installment.id());
        assertThat(count("expenses WHERE id = " + installment.id())).isEqualTo(1);

        ExpenseResponse source = expense(fx, "ef15-source-001", "80000");
        ExpenseResponse duplicate = duplicate(fx, source.id(), "ef15-duplicate-001");
        assertThat(duplicate(fx, source.id(), "ef15-duplicate-001").id()).isEqualTo(duplicate.id());
        assertThat(count("expenses WHERE account_id = " + fx.accountId() + " AND description = 'Duplicado EF15'")).isEqualTo(1);
    }

    @Test
    void duplicateIncomeIsIdempotentAndCancelledReplaySkipsActiveValidation() {
        Fx fx = fixture();
        IncomeResponse source = income(fx, "ef15-income-source-01", "120000");
        IncomeResponse duplicate = duplicateIncome(fx, source.id(), "ef15-income-duplicate-01");
        assertThat(duplicateIncome(fx, source.id(), "ef15-income-duplicate-01").id()).isEqualTo(duplicate.id());
        assertThat(count("incomes WHERE account_id = " + fx.accountId() + " AND description = 'Duplicado EF15'")).isEqualTo(1);

        RequestIdempotencyContext.set("ef15-income-cancel-01");
        cancelIncomePort.cancelIncome(fx.accountId(), source.id());
        cancelIncomePort.cancelIncome(fx.accountId(), source.id());
        assertThat(count("incomes WHERE id = " + source.id() + " AND status = 'CANCELLED'")).isEqualTo(1);
        assertThat(count("audit_events WHERE aggregate_type = 'INCOME' AND aggregate_id = " + source.id() + " AND event_type = 'INCOME_CANCELLED'")).isEqualTo(1);
    }

    private ExpenseResponse expense(Fx fx, String key, String amount) {
        currentUser.set(fx.partA()); RequestIdempotencyContext.set(key);
        return createExpensePort.createExpense(new CreateExpenseCommand(fx.accountId(), fx.partA(), fx.catHouse(), fx.pmDebit(), "EF15", cop(amount), LocalDate.of(2026, 6, 2), ExpensePaymentState.PAID));
    }

    private IncomeResponse income(Fx fx, String key, String amount) {
        currentUser.set(fx.partA()); RequestIdempotencyContext.set(key);
        return createIncomePort.createIncome(new CreateIncomeCommand(fx.accountId(), fx.partA(), fx.catIncome(), "EF15", cop(amount), LocalDate.of(2026, 6, 3)));
    }

    private ExpenseResponse installment(Fx fx, String key) {
        currentUser.set(fx.partA()); RequestIdempotencyContext.set(key);
        return createInstallmentExpensePort.createInstallmentExpense(new CreateInstallmentExpenseCommand(
                fx.accountId(), fx.partA(), fx.catHouse(), fx.pmDebit(), "Compra EF15", cop("300000"),
                LocalDate.of(2026, 6, 4), 3, cop("110000"), LocalDate.of(2026, 7, 4), "Compra EF15", "EF15"));
    }

    private ExpenseResponse duplicate(Fx fx, long sourceId, String key) {
        currentUser.set(fx.partA()); RequestIdempotencyContext.set(key);
        return duplicateExpensePort.duplicateExpense(new DuplicateExpenseCommand(fx.accountId(), sourceId,
                LocalDate.of(2026, 6, 5), cop("80000"), "Duplicado EF15", ExpensePaymentState.PAID));
    }

    private IncomeResponse duplicateIncome(Fx fx, long sourceId, String key) {
        currentUser.set(fx.partA()); RequestIdempotencyContext.set(key);
        return duplicateIncomePort.duplicateIncome(new com.easyfinance.income.application.command.DuplicateIncomeCommand(
                fx.accountId(), sourceId, LocalDate.of(2026, 6, 6), cop("120000"), "Duplicado EF15"));
    }
}
