package com.easyfinance.expenses.application.service;

import com.easyfinance.expenses.application.port.out.InstallmentDebtFactsPort;
import com.easyfinance.expenses.domain.model.Expense;
import com.easyfinance.expenses.domain.model.ExpensePaymentState;
import com.easyfinance.expenses.domain.model.ExpenseSourceType;
import com.easyfinance.expenses.domain.model.ExpenseStatus;
import com.easyfinance.expenses.domain.model.ExpenseType;
import com.easyfinance.expenses.domain.model.InstallmentDebtFacts;
import com.easyfinance.expenses.domain.model.InstallmentDebtState;
import com.easyfinance.expenses.domain.model.InstallmentFinancialState;
import com.easyfinance.shared.domain.Money;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class InstallmentFinancialStateServiceTest {

    private static Expense installment(long id) {
        return Expense.restore(id, 1L, 2L, 3L, 4L, "Compra " + id, Money.cop(new BigDecimal("1000")), LocalDate.of(2026, 5, 1),
                ExpensePaymentState.PENDING, ExpenseStatus.ACTIVE, ExpenseType.INSTALLMENT,
                ExpenseSourceType.MANUAL, null, null, null, null);
    }

    private static Expense simple(long id) {
        return Expense.restore(id, 1L, 2L, 3L, 4L, "Simple " + id, Money.cop(new BigDecimal("1000")), LocalDate.of(2026, 5, 1),
                ExpensePaymentState.PAID, ExpenseStatus.ACTIVE, ExpenseType.SIMPLE,
                ExpenseSourceType.MANUAL, null, null, null, null);
    }

    private static final class CountingPort implements InstallmentDebtFactsPort {
        final List<Collection<Long>> calls = new ArrayList<>();

        @Override
        public Map<Long, InstallmentDebtFacts> findByOriginExpenseIds(Long accountId, Collection<Long> expenseIds) {
            calls.add(List.copyOf(expenseIds));
            Map<Long, InstallmentDebtFacts> result = new HashMap<>();
            for (Long id : expenseIds) {
                if (id % 2 == 0) {
                    result.put(id, new InstallmentDebtFacts(id + 100, InstallmentDebtState.ACTIVE, new BigDecimal("1000"), new BigDecimal("1000"), BigDecimal.ZERO, BigDecimal.ZERO));
                }
            }
            return result;
        }
    }

    @Test
    void pageIsResolvedWithASingleGroupedReadAndSimpleExpensesAreSkipped() {
        CountingPort port = new CountingPort();
        var service = new InstallmentFinancialStateService(port);
        List<Expense> page = new ArrayList<>();
        for (long id = 1; id <= 100; id++) {
            page.add(id % 10 == 0 ? simple(id) : installment(id));
        }

        var result = service.assess(1L, page);

        assertThat(port.calls).hasSize(1);
        assertThat(port.calls.get(0)).hasSize(90).doesNotContain(10L, 20L);
        assertThat(result).hasSize(90).doesNotContainKeys(10L, 20L);
        assertThat(result.get(2L).state()).isEqualTo(InstallmentFinancialState.PENDING);
        assertThat(result.get(1L).state()).isEqualTo(InstallmentFinancialState.REQUIRES_REVIEW);
        assertThat(result.get(1L).debt()).isNull();
    }

    @Test
    void onlySimpleExpensesDoNotQueryAtAll() {
        CountingPort port = new CountingPort();
        assertThat(new InstallmentFinancialStateService(port).assess(1L, List.of(simple(1), simple(2)))).isEmpty();
        assertThat(port.calls).isEmpty();
    }
}
