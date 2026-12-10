package com.easyfinance.debts.domain.model;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/** Informative interest figures for INTEREST_ONLY debts. They never generate movements. All BigDecimal, HALF_UP. */
public final class DebtInterestCalculator {

    public static final int MONEY_SCALE = 2;
    public static final int RATE_SCALE = 6;
    private static final int PERIODS_PER_YEAR = 12;

    private DebtInterestCalculator() {
    }

    /** balance x periodic rate, scale 2 HALF_UP (50.000.000 at 0.010000 -> 500.000,00). */
    public static BigDecimal expectedInterest(BigDecimal balance, BigDecimal periodicRate) {
        return balance.multiply(periodicRate).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    /** periodic rate x 12 as a fraction with 6 decimals (0.010000 -> 0.120000). */
    public static BigDecimal nominalAnnualRate(BigDecimal periodicRate) {
        return periodicRate.multiply(BigDecimal.valueOf(PERIODS_PER_YEAR)).setScale(RATE_SCALE, RoundingMode.HALF_UP);
    }

    /** (1 + periodic rate)^12 - 1 as a fraction with 6 decimals (0.010000 -> 0.126825). */
    public static BigDecimal effectiveAnnualRate(BigDecimal periodicRate) {
        return BigDecimal.ONE.add(periodicRate)
                .pow(PERIODS_PER_YEAR, MathContext.DECIMAL128)
                .subtract(BigDecimal.ONE)
                .setScale(RATE_SCALE, RoundingMode.HALF_UP);
    }
}
