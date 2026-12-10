package com.easyfinance.expenses.domain.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.stream.Stream;

import static com.easyfinance.expenses.domain.model.ExpenseStatus.ACTIVE;
import static com.easyfinance.expenses.domain.model.ExpenseStatus.CANCELLED;
import static com.easyfinance.expenses.domain.model.InstallmentDebtState.PAID;
import static com.easyfinance.expenses.domain.model.InstallmentFinancialState.NO_ACTIVE_OBLIGATION;
import static com.easyfinance.expenses.domain.model.InstallmentFinancialState.PARTIALLY_PAID;
import static com.easyfinance.expenses.domain.model.InstallmentFinancialState.PENDING;
import static com.easyfinance.expenses.domain.model.InstallmentFinancialState.REQUIRES_REVIEW;
import static com.easyfinance.expenses.domain.model.InstallmentFinancialState.SETTLED;
import static org.assertj.core.api.Assertions.assertThat;

class InstallmentFinancialStateClassifierTest {

    private static BigDecimal n(String v) {
        return new BigDecimal(v);
    }

    private static InstallmentDebtFacts debt(InstallmentDebtState state, String total, String remaining, String capital, String interest) {
        return new InstallmentDebtFacts(7L, state, n(total), n(remaining), n(capital), n(interest));
    }

    static Stream<Arguments> table() {
        InstallmentDebtState a = InstallmentDebtState.ACTIVE;
        InstallmentDebtState c = InstallmentDebtState.CANCELLED;
        return Stream.of(
                Arguments.of("sin pagos", ACTIVE, "1000", debt(a, "1000", "1000", "0", "0"), PENDING, true),
                Arguments.of("solo intereses", ACTIVE, "1000", debt(a, "1000", "1000", "0", "50"), PENDING, true),
                Arguments.of("parcial minimo", ACTIVE, "1000", debt(a, "1000", "999.99", "0.01", "0"), PARTIALLY_PAID, true),
                Arguments.of("parcial maximo", ACTIVE, "1000", debt(a, "1000", "0.01", "999.99", "10"), PARTIALLY_PAID, true),
                Arguments.of("liquidada", ACTIVE, "1000", debt(PAID, "1000", "0", "1000", "100"), SETTLED, true),
                Arguments.of("deuda cancelada sin pagos y gasto cancelado", CANCELLED, "1000", debt(c, "1000", "1000", "0", "0"), NO_ACTIVE_OBLIGATION, true),
                Arguments.of("deuda cancelada con gasto activo", ACTIVE, "1000", debt(c, "1000", "1000", "0", "0"), NO_ACTIVE_OBLIGATION, true),
                Arguments.of("deuda cancelada con capital amortizado coherente", ACTIVE, "1000", debt(c, "1000", "600", "400", "0"), NO_ACTIVE_OBLIGATION, true),
                Arguments.of("deuda cancelada con capital total (nunca liquidada)", ACTIVE, "1000", debt(c, "1000", "0", "1000", "0"), NO_ACTIVE_OBLIGATION, true),
                Arguments.of("gasto cancelado con deuda activa", CANCELLED, "1000", debt(a, "1000", "1000", "0", "0"), REQUIRES_REVIEW, false),
                Arguments.of("gasto cancelado con deuda pagada", CANCELLED, "1000", debt(PAID, "1000", "0", "1000", "0"), REQUIRES_REVIEW, false),
                Arguments.of("capital original distinto al importe", ACTIVE, "1000", debt(a, "1200", "1200", "0", "0"), REQUIRES_REVIEW, false),
                Arguments.of("capital amortizado negativo", ACTIVE, "1000", debt(a, "1000", "1100", "-100", "0"), REQUIRES_REVIEW, false),
                Arguments.of("capital amortizado mayor al original", ACTIVE, "1000", debt(a, "1000", "-100", "1100", "0"), REQUIRES_REVIEW, false),
                Arguments.of("saldo negativo", ACTIVE, "1000", debt(a, "1000", "-1", "1001", "0"), REQUIRES_REVIEW, false),
                Arguments.of("saldo distinto de original menos amortizado", ACTIVE, "1000", debt(a, "1000", "500", "400", "0"), REQUIRES_REVIEW, false),
                Arguments.of("deuda pagada con saldo", ACTIVE, "1000", debt(PAID, "1000", "100", "900", "0"), REQUIRES_REVIEW, false),
                Arguments.of("deuda activa con capital totalmente amortizado", ACTIVE, "1000", debt(a, "1000", "0", "1000", "0"), REQUIRES_REVIEW, false),
                Arguments.of("interes negativo", ACTIVE, "1000", debt(a, "1000", "1000", "0", "-1"), REQUIRES_REVIEW, false),
                Arguments.of("scale distinta no es inconsistencia", ACTIVE, "1000.00", debt(a, "1000", "1000.0", "0.00", "0"), PENDING, true)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("table")
    void decisionTable(String name, ExpenseStatus status, String amount, InstallmentDebtFacts facts, InstallmentFinancialState expected, boolean consistent) {
        var result = InstallmentFinancialStateClassifier.classify(status, n(amount), facts);
        assertThat(result.state()).isEqualTo(expected);
        assertThat(result.consistent()).isEqualTo(consistent);
        assertThat(result.debt()).isSameAs(facts);
    }

    @Test
    void withoutDebtRequiresReviewAndHasNoArtificialDebt() {
        var result = InstallmentFinancialStateClassifier.classify(ACTIVE, n("1000"), null);
        assertThat(result.state()).isEqualTo(REQUIRES_REVIEW);
        assertThat(result.debt()).isNull();
        assertThat(result.consistent()).isFalse();
    }

    @Test
    void cancelledDebtIsNeverSettled() {
        for (String capital : new String[]{"0", "400", "1000"}) {
            BigDecimal remaining = n("1000").subtract(n(capital));
            var result = InstallmentFinancialStateClassifier.classify(ACTIVE, n("1000"),
                    new InstallmentDebtFacts(1L, InstallmentDebtState.CANCELLED, n("1000"), remaining, n(capital), BigDecimal.ZERO));
            assertThat(result.state()).isNotEqualTo(SETTLED);
        }
    }
}
