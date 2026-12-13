package com.easyfinance.debts.application.usecase;

import com.easyfinance.expenses.application.command.CreateExpenseCommand;
import com.easyfinance.expenses.application.port.in.CreateExpensePort;
import com.easyfinance.expenses.application.response.ExpenseResponse;
import com.easyfinance.expenses.domain.model.ExpensePaymentState;
import com.easyfinance.income.application.command.CreateIncomeCommand;
import com.easyfinance.income.application.port.in.CreateIncomePort;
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
    @Autowired CreateIncomePort createIncomePort;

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

    private ExpenseResponse expense(Fx fx, String key, String amount) {
        currentUser.set(fx.partA()); RequestIdempotencyContext.set(key);
        return createExpensePort.createExpense(new CreateExpenseCommand(fx.accountId(), fx.partA(), fx.catHouse(), fx.pmDebit(), "EF15", cop(amount), LocalDate.of(2026, 6, 2), ExpensePaymentState.PAID));
    }

    private IncomeResponse income(Fx fx, String key, String amount) {
        currentUser.set(fx.partA()); RequestIdempotencyContext.set(key);
        return createIncomePort.createIncome(new CreateIncomeCommand(fx.accountId(), fx.partA(), fx.catIncome(), "EF15", cop(amount), LocalDate.of(2026, 6, 3)));
    }
}
