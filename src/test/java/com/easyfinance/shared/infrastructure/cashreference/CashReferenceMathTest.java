package com.easyfinance.shared.infrastructure.cashreference;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class CashReferenceMathTest {

    private static BigDecimal n(String v) {
        return new BigDecimal(v);
    }

    @Test
    void fitsOnlyWhenTheAccumulatedReferencesDoNotExceedTheRecord() {
        assertThat(CashReferenceMath.fits(n("1000"), n("0"), n("1000"))).isTrue();
        assertThat(CashReferenceMath.fits(n("1000"), n("600"), n("400"))).isTrue();      // exactly full
        assertThat(CashReferenceMath.fits(n("1000"), n("600"), n("400.01"))).isFalse();
        assertThat(CashReferenceMath.fits(n("1000.00"), n("999.99"), n("0.01"))).isTrue();
        assertThat(CashReferenceMath.fits(n("0"), n("0"), n("0.01"))).isFalse();          // an expense whose effective amount is 0 (reconciled) takes nothing
    }

    @Test
    void recordChangeKeepsTheReferencedAmountsValid() {
        assertThat(CashReferenceMath.fits(n("0"), n("0"), BigDecimal.ZERO)).isTrue();    // cancelling an unreferenced record
        assertThat(CashReferenceMath.fits(n("0"), n("1"), BigDecimal.ZERO)).isFalse();   // cancelling a referenced one
        assertThat(CashReferenceMath.fits(n("600"), n("600"), BigDecimal.ZERO)).isTrue();
        assertThat(CashReferenceMath.fits(n("599.99"), n("600"), BigDecimal.ZERO)).isFalse();
    }

    @Test
    void excessIsNeverNegative() {
        assertThat(CashReferenceMath.excess(n("1000"), n("1400"))).isEqualByComparingTo("400");
        assertThat(CashReferenceMath.excess(n("1000"), n("1000"))).isEqualByComparingTo("0");
        assertThat(CashReferenceMath.excess(n("1000"), n("10"))).isEqualByComparingTo("0");
    }
}
