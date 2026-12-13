package com.easyfinance.assets.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

/**
 * Pure value arithmetic of EF-12 (no database). The value of an asset at a date is EXACTLY the last ACTIVE declared valuation dated on or before it (a step: no interpolation, no extrapolation
 * back in time) multiplied by the household ownership percent in force on that date. Capitalized acquisitions / improvements NEVER enter the value (they only feed the informative cost basis).
 * Before the first valuation (or without an ownership version in force) the asset is NOT recognized: it is excluded, never valued at zero.
 */
public final class AssetValueMath {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final int STALE_MONTHS = 12;

    private AssetValueMath() {
    }

    public record Valuation(long id, LocalDate date, BigDecimal amount, String method) {
    }

    public record Ownership(long id, LocalDate from, BigDecimal percent, String origin) {
    }

    /** recognized: a valuation AND an ownership version exist on the date. commercial = whole asset (100 %), attributable = household share. */
    public record Value(boolean recognized, Valuation valuation, Ownership ownership, BigDecimal commercial, BigDecimal attributable) {
    }

    public static Valuation valuationAt(List<Valuation> valuations, LocalDate asOf) {
        return valuations.stream().filter(v -> !v.date().isAfter(asOf)).max(Comparator.comparing(Valuation::date)).orElse(null);
    }

    public static Ownership ownershipAt(List<Ownership> versions, LocalDate asOf) {
        return versions.stream().filter(o -> !o.from().isAfter(asOf)).max(Comparator.comparing(Ownership::from)).orElse(null);
    }

    public static BigDecimal share(BigDecimal amount, BigDecimal percent) {
        return amount.multiply(percent).divide(HUNDRED, 2, RoundingMode.HALF_UP);
    }

    public static Value valueAt(List<Valuation> valuations, List<Ownership> versions, LocalDate asOf) {
        Valuation v = valuationAt(valuations, asOf);
        Ownership o = ownershipAt(versions, asOf);
        if (v == null || o == null) {
            return new Value(false, v, o, v == null ? null : v.amount(), null);
        }
        return new Value(true, v, o, v.amount(), share(v.amount(), o.percent()));
    }

    /** Whole months between the valuation and the date. */
    public static long ageMonths(LocalDate valuationDate, LocalDate asOf) {
        return Math.max(0, ChronoUnit.MONTHS.between(valuationDate, asOf));
    }

    public static boolean stale(LocalDate valuationDate, LocalDate asOf) {
        return valuationDate.plusMonths(STALE_MONTHS).isBefore(asOf);
    }

    /**
     * Change of the attributable value of an asset between the end of {@code after} (exclusive) and {@code to} (inclusive), split by cause. The four parts add up EXACTLY to value(to) - value(after)
     * (not recognized = 0): at every change date the ownership in force the day before is kept for the revaluation step, and the ownership change is valued at the new valuation.
     */
    public record Decomposition(BigDecimal recognition, BigDecimal revaluation, BigDecimal ownershipAdjustment, BigDecimal disposal) {
        public static Decomposition zero() {
            return new Decomposition(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        }

        public Decomposition plus(Decomposition o) {
            return new Decomposition(recognition.add(o.recognition), revaluation.add(o.revaluation), ownershipAdjustment.add(o.ownershipAdjustment), disposal.add(o.disposal));
        }

        public BigDecimal total() {
            return recognition.add(revaluation).add(ownershipAdjustment).add(disposal);
        }
    }

    public static Decomposition decompose(List<Valuation> valuations, List<Ownership> versions, LocalDate after, LocalDate to) {
        TreeSet<LocalDate> dates = new TreeSet<>();
        valuations.stream().map(Valuation::date).filter(d -> d.isAfter(after) && !d.isAfter(to)).forEach(dates::add);
        versions.stream().map(Ownership::from).filter(d -> d.isAfter(after) && !d.isAfter(to)).forEach(dates::add);
        BigDecimal recognition = BigDecimal.ZERO;
        BigDecimal revaluation = BigDecimal.ZERO;
        BigDecimal ownershipAdjustment = BigDecimal.ZERO;
        BigDecimal disposal = BigDecimal.ZERO;
        for (LocalDate t : dates) {
            Valuation vOld = valuationAt(valuations, t.minusDays(1));
            Valuation vNew = valuationAt(valuations, t);
            Ownership pOld = ownershipAt(versions, t.minusDays(1));
            Ownership pNew = ownershipAt(versions, t);
            boolean before = vOld != null && pOld != null;
            boolean afterRecognized = vNew != null && pNew != null;
            if (!before && afterRecognized) {
                recognition = recognition.add(share(vNew.amount(), pNew.percent()));
            } else if (before && afterRecognized) {
                revaluation = revaluation.add(share(vNew.amount(), pOld.percent()).subtract(share(vOld.amount(), pOld.percent())));
                BigDecimal step = share(vNew.amount(), pNew.percent()).subtract(share(vNew.amount(), pOld.percent()));
                if ("DISPOSAL".equals(pNew.origin()) && pNew.id() != pOld.id()) {
                    disposal = disposal.add(step);
                } else {
                    ownershipAdjustment = ownershipAdjustment.add(step);
                }
            }
        }
        return new Decomposition(recognition, revaluation, ownershipAdjustment, disposal);
    }

    // ---------------------------------------------------------------------------------------------- sale
    /** Carrying value of the disposed share: the declared valuation of the whole asset x the disposed percent. Frozen when the sale is registered. */
    public static BigDecimal carryingValue(BigDecimal valuationAmount, BigDecimal disposedPercent) {
        return share(valuationAmount, disposedPercent);
    }

    /** Part of the proceeds that is only the recovery of the carrying value. */
    public static BigDecimal recoveryOfValue(BigDecimal proceeds, BigDecimal carrying) {
        return proceeds.min(carrying);
    }

    /** Result of the sale: proceeds - carrying value (non operating, never consumption). */
    public static BigDecimal gainLoss(BigDecimal proceeds, BigDecimal carrying) {
        return proceeds.subtract(carrying);
    }

    // ---------------------------------------------------------------------------------------------- cost (informative)
    /** costBasis = acquisition cost + capitalized improvements. Informative only: it is never part of the value. */
    public static BigDecimal costBasis(BigDecimal acquisitionCost, BigDecimal improvements) {
        return (acquisitionCost == null ? BigDecimal.ZERO : acquisitionCost).add(improvements);
    }
}
