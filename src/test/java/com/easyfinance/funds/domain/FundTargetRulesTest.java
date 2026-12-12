package com.easyfinance.funds.domain;

import com.easyfinance.funds.domain.FundTargetRules.Target;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FundTargetRulesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 20);

    private static BigDecimal n(String v) {
        return new BigDecimal(v);
    }

    @Test
    void aDateWithoutPrecisionIsExactAndMonthsAreStoredAsTheFirstDay() {
        Target t = FundTargetRules.normalize(FundKind.FUTURE_EXPENSE, n("1000000"), LocalDate.of(2027, 5, 17), null, null, null, TODAY, true);
        assertThat(t.precision()).isEqualTo(DatePrecision.EXACT);
        Target m = FundTargetRules.normalize(FundKind.FUTURE_EXPENSE, n("1000000"), LocalDate.of(2027, 5, 17), DatePrecision.MONTH, null, null, TODAY, true);
        assertThat(m.date()).isEqualTo(LocalDate.of(2027, 5, 1));
        Target none = FundTargetRules.normalize(FundKind.CONTINGENCY, n("500000"), null, null, null, null, TODAY, true);
        assertThat(none.precision()).isEqualTo(DatePrecision.NONE);
    }

    @Test
    void rejectsPastDatesInvalidAmountsAndInconsistentPrecision() {
        assertThatThrownBy(() -> FundTargetRules.normalize(FundKind.FUTURE_EXPENSE, n("10"), LocalDate.of(2026, 12, 19), null, null, null, TODAY, true)).isInstanceOf(BusinessRuleViolationException.class);
        // the current month is accepted with MONTH precision
        assertThat(FundTargetRules.normalize(FundKind.FUTURE_EXPENSE, n("10"), LocalDate.of(2026, 12, 1), DatePrecision.MONTH, null, null, TODAY, true).date()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThatThrownBy(() -> FundTargetRules.normalize(FundKind.FUTURE_EXPENSE, n("0"), null, null, null, null, TODAY, true)).hasMessageContaining("greater than zero");
        assertThatThrownBy(() -> FundTargetRules.normalize(FundKind.FUTURE_EXPENSE, n("1.234"), null, null, null, null, TODAY, true)).isInstanceOf(BusinessRuleViolationException.class);
        assertThatThrownBy(() -> FundTargetRules.normalize(FundKind.FUTURE_EXPENSE, n("10"), LocalDate.of(2027, 1, 1), DatePrecision.NONE, null, null, TODAY, true)).isInstanceOf(BusinessRuleViolationException.class);
        assertThatThrownBy(() -> FundTargetRules.normalize(FundKind.FUTURE_EXPENSE, n("10"), null, DatePrecision.EXACT, null, null, TODAY, true)).isInstanceOf(BusinessRuleViolationException.class);
    }

    @Test
    void recurringNeedsExpectedAmountMonthsAndDueDateAndItsTargetIsTheExpectedAmount() {
        Target t = FundTargetRules.normalize(FundKind.RECURRING, null, LocalDate.of(2027, 5, 17), null, n("600000"), 12, TODAY, true);
        assertThat(t.amount()).isEqualByComparingTo("600000");
        assertThat(t.recurrenceMonths()).isEqualTo(12);
        assertThatThrownBy(() -> FundTargetRules.normalize(FundKind.RECURRING, null, LocalDate.of(2027, 5, 17), null, null, 12, TODAY, true)).isInstanceOf(BusinessRuleViolationException.class);
        assertThatThrownBy(() -> FundTargetRules.normalize(FundKind.RECURRING, null, null, null, n("600000"), 12, TODAY, true)).isInstanceOf(BusinessRuleViolationException.class);
        assertThatThrownBy(() -> FundTargetRules.normalize(FundKind.RECURRING, n("1"), LocalDate.of(2027, 5, 17), null, n("600000"), 12, TODAY, true)).isInstanceOf(BusinessRuleViolationException.class);
        assertThatThrownBy(() -> FundTargetRules.normalize(FundKind.RECURRING, null, LocalDate.of(2027, 5, 17), null, n("600000"), 121, TODAY, true)).isInstanceOf(BusinessRuleViolationException.class);
        assertThatThrownBy(() -> FundTargetRules.normalize(FundKind.CONTINGENCY, n("10"), null, null, n("5"), null, TODAY, true)).isInstanceOf(BusinessRuleViolationException.class);
    }
}
