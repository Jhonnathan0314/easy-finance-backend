package com.easyfinance.funds.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;

/** Pure rules of the fund balance, shortfall, coverage and the deterministic suggested contribution per cycle (no persistence, no clock). */
public final class FundMath {

    public static final BigDecimal ROUNDING_UNIT = BigDecimal.valueOf(1000);

    private FundMath() {
    }

    /** A movement as seen by the balance: signed amount (+ inflow, - outflow) on its date. */
    public record Flow(long id, LocalDate date, BigDecimal signed) {
    }

    public record Negative(LocalDate date, BigDecimal balance) {
    }

    public static BigDecimal signed(MovementType type, BigDecimal amount) {
        return type.inflow() ? amount : amount.negate();
    }

    public static BigDecimal balance(List<Flow> flows) {
        return flows.stream().map(Flow::signed).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public static BigDecimal balanceUpTo(List<Flow> flows, LocalDate asOf) {
        return flows.stream().filter(f -> !f.date().isAfter(asOf)).map(Flow::signed).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * First date whose END-OF-DAY cumulative balance is negative (inflows of a date are counted before its outflows: a day has no intraday order), or empty when the balance
     * is never negative at any recorded instant. This is the invariant of the fund: it is checked over the WHOLE chronological sequence, not only at the end.
     */
    public static Optional<Negative> firstNegative(List<Flow> flows) {
        TreeMap<LocalDate, BigDecimal> byDate = new TreeMap<>();
        for (Flow f : flows) {
            byDate.merge(f.date(), f.signed(), BigDecimal::add);
        }
        BigDecimal running = BigDecimal.ZERO;
        for (var e : byDate.entrySet()) {
            running = running.add(e.getValue());
            if (running.signum() < 0) {
                return Optional.of(new Negative(e.getKey(), running));
            }
        }
        return Optional.empty();
    }

    /** The flows with a candidate change applied: {@code remove} ids dropped and {@code add} appended. */
    public static List<Flow> with(List<Flow> flows, java.util.Set<Long> remove, List<Flow> add) {
        List<Flow> out = new ArrayList<>();
        for (Flow f : flows) {
            if (!remove.contains(f.id())) {
                out.add(f);
            }
        }
        out.addAll(add);
        return out;
    }

    public static BigDecimal shortfall(BigDecimal target, BigDecimal balance) {
        if (target == null) {
            return null;
        }
        BigDecimal s = target.subtract(balance);
        return s.signum() > 0 ? s : BigDecimal.ZERO;
    }

    /** balance / target (4 decimals, not capped: > 1 means over-funded); null without target. Negative balances cannot exist, 0 -> 0. */
    public static BigDecimal coverage(BigDecimal target, BigDecimal balance) {
        if (target == null || target.signum() <= 0) {
            return null;
        }
        return balance.divide(target, 4, RoundingMode.HALF_UP);
    }

    public static BigDecimal roundUpToUnit(BigDecimal value) {
        return value.divide(ROUNDING_UNIT, 0, RoundingMode.CEILING).multiply(ROUNDING_UNIT);
    }

    /**
     * Suggested contribution. status: NO_TARGET, NO_TARGET_DATE, FUNDED (nothing missing), OVERDUE (due date's cycle already passed: the whole shortfall), OK.
     * perCycle = ceil(shortfall / remainingCycles) rounded UP to the $1.000 unit; remainingCycles counts the current cycle through the cycle of the target date (labels EF-07).
     * MONTH precision (due date somewhere in the month): range between the first and the last day of the month; perCycle is the conservative (higher) value.
     */
    public record Suggestion(String status, BigDecimal shortfall, BigDecimal perCycle, Integer remainingCycles, boolean approximate, BigDecimal rangeMin, BigDecimal rangeMax,
                             Integer remainingCyclesMax) {
    }

    public static Suggestion suggest(BigDecimal target, BigDecimal balance, LocalDate targetDate, DatePrecision precision, LocalDate today, Function<LocalDate, YearMonth> labelOf) {
        if (target == null) {
            return new Suggestion("NO_TARGET", null, null, null, false, null, null, null);
        }
        BigDecimal shortfall = shortfall(target, balance);
        if (targetDate == null || precision == DatePrecision.NONE) {
            return new Suggestion("NO_TARGET_DATE", shortfall, null, null, false, null, null, null);
        }
        if (shortfall.signum() == 0) {
            return new Suggestion("FUNDED", shortfall, BigDecimal.ZERO, 0, precision == DatePrecision.MONTH, null, null, null);
        }
        YearMonth current = labelOf.apply(today);
        LocalDate first = precision == DatePrecision.MONTH ? targetDate.withDayOfMonth(1) : targetDate;
        LocalDate last = precision == DatePrecision.MONTH ? targetDate.withDayOfMonth(targetDate.lengthOfMonth()) : targetDate;
        int minCycles = cycles(current, labelOf.apply(first));
        int maxCycles = cycles(current, labelOf.apply(last));
        if (maxCycles <= 0) {
            return new Suggestion("OVERDUE", shortfall, roundUpToUnit(shortfall), 0, precision == DatePrecision.MONTH, null, null, null);
        }
        int minC = Math.max(minCycles, 1);
        BigDecimal perCycle = roundUpToUnit(shortfall.divide(BigDecimal.valueOf(minC), 2, RoundingMode.CEILING));
        if (precision == DatePrecision.MONTH) {
            BigDecimal low = roundUpToUnit(shortfall.divide(BigDecimal.valueOf(maxCycles), 2, RoundingMode.CEILING));
            return new Suggestion("OK", shortfall, perCycle, minC, true, low, perCycle, maxCycles);
        }
        return new Suggestion("OK", shortfall, perCycle, minC, false, null, null, null);
    }

    /** Cycles from the current label to the target label, both included (0 or less: the target cycle already passed). */
    static int cycles(YearMonth current, YearMonth target) {
        return (int) ChronoUnit.MONTHS.between(current, target) + 1;
    }
}
