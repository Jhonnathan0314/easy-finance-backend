package com.easyfinance.analytics.application.response;

import java.math.BigDecimal;

/**
 * CICLOS-01 F4: the same incomes read two ways. {@code received}: by received date (real cash). {@code assigned}: by financial period
 * (explicit assignment, otherwise by date). {@code difference = assigned - received}. Both are computed from the same set of incomes
 * (same status/category/participant filters), so over a complete set of periods the two totals are equal.
 */
public record IncomeBridge(BigDecimal received, BigDecimal assigned, BigDecimal difference) {
    public static IncomeBridge of(BigDecimal received, BigDecimal assigned) {
        BigDecimal r = received == null ? BigDecimal.ZERO : received;
        BigDecimal a = assigned == null ? BigDecimal.ZERO : assigned;
        return new IncomeBridge(r, a, a.subtract(r));
    }
}
