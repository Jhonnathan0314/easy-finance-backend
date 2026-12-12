package com.easyfinance.shared.infrastructure.cashreference;

import java.math.BigDecimal;

/** Pure rule of the accumulated cash references (unit tested without a database). */
public final class CashReferenceMath {

    private CashReferenceMath() {
    }

    /** True when {@code referenced + adding} fits in {@code effective}. */
    public static boolean fits(BigDecimal effective, BigDecimal referenced, BigDecimal adding) {
        return referenced.add(adding).compareTo(effective) <= 0;
    }

    /** Amount by which the references exceed the record (0 when they fit). */
    public static BigDecimal excess(BigDecimal effective, BigDecimal referenced) {
        BigDecimal e = referenced.subtract(effective);
        return e.signum() > 0 ? e : BigDecimal.ZERO;
    }
}
