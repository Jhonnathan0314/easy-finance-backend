package com.easyfinance.debts.domain.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReconciliationAmountsTest {

    private static BigDecimal n(String v) {
        return new BigDecimal(v);
    }

    @Test
    void equalAmountsHaveSingleCashOutflowAndNoDifference() {
        var a = ReconciliationAmounts.of(n("1699442"), n("1699442"), ReconciliationDifferenceTreatment.PAYMENT_ONLY);
        assertThat(a.cashOutflowAmount()).isEqualByComparingTo("1699442");
        assertThat(a.amountDifference()).isEqualByComparingTo("0");
        assertThat(a.excessCashAmount()).isEqualByComparingTo("0");
        assertThat(a.recordDifferenceAmount()).isEqualByComparingTo("0");
        assertThat(a.paymentAboveExpenseAmount()).isEqualByComparingTo("0");
        assertThat(a.cashDuplicateRemovedAmount()).isEqualByComparingTo("1699442");
        assertThat(ReconciliationAmounts.treatmentRequired(n("5"), n("5"))).isFalse();
    }

    @Test
    void expenseGreaterPaymentOnlyKeepsDifferenceAsRecordDifference() {
        var a = ReconciliationAmounts.of(n("1699633"), n("1699442"), ReconciliationDifferenceTreatment.PAYMENT_ONLY);
        assertThat(a.cashOutflowAmount()).isEqualByComparingTo("1699442");
        assertThat(a.recordDifferenceAmount()).isEqualByComparingTo("191");
        assertThat(a.excessCashAmount()).isEqualByComparingTo("0");
        assertThat(a.cashDuplicateRemovedAmount()).isEqualByComparingTo("1699633");
    }

    @Test
    void expenseGreaterPlusExcessAddsTheDifferenceToCash() {
        var a = ReconciliationAmounts.of(n("1699633"), n("1699442"), ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS);
        assertThat(a.cashOutflowAmount()).isEqualByComparingTo("1699633");
        assertThat(a.excessCashAmount()).isEqualByComparingTo("191");
        assertThat(a.recordDifferenceAmount()).isEqualByComparingTo("0");
        assertThat(a.cashDuplicateRemovedAmount()).isEqualByComparingTo("1699442");
        assertThat(a.coveredAmount()).isEqualByComparingTo("1699442");
    }

    @Test
    void paymentGreaterKeepsFullPaymentAndRejectsExcessTreatment() {
        var a = ReconciliationAmounts.of(n("1699442"), n("1699633"), ReconciliationDifferenceTreatment.PAYMENT_ONLY);
        assertThat(a.cashOutflowAmount()).isEqualByComparingTo("1699633");
        assertThat(a.paymentAboveExpenseAmount()).isEqualByComparingTo("191");
        assertThat(a.coveredAmount()).isEqualByComparingTo("1699442");
        assertThat(ReconciliationAmounts.isAllowed(n("1699442"), n("1699633"), ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS)).isFalse();
        assertThatThrownBy(() -> ReconciliationAmounts.of(n("1699442"), n("1699633"), ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ReconciliationAmounts.isAllowed(n("1"), n("1"), ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS)).isFalse();
        assertThat(ReconciliationAmounts.isAllowed(n("1"), n("1"), null)).isFalse();
    }

    @Test
    void allFiguresAreNonNegativeAndKeepScaleTwo() {
        for (String[] pair : new String[][]{{"10.50", "10.50"}, {"10.51", "10.50"}, {"10.49", "10.50"}}) {
            var a = ReconciliationAmounts.of(n(pair[0]), n(pair[1]), ReconciliationDifferenceTreatment.PAYMENT_ONLY);
            for (BigDecimal v : new BigDecimal[]{a.coveredAmount(), a.cashOutflowAmount(), a.excessCashAmount(), a.recordDifferenceAmount(), a.paymentAboveExpenseAmount(), a.cashDuplicateRemovedAmount()}) {
                assertThat(v.signum()).isGreaterThanOrEqualTo(0);
                assertThat(v.scale()).isEqualTo(2);
            }
        }
    }
}
