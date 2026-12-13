package com.easyfinance.cards.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Billing calendar of one card (rules C of the EF-11 design). Pure and unit-tested. Everything is a civil date (America/Bogota, no time zone arithmetic).
 * <ul>
 *   <li>FIXED_DAY cut: the effective cut of a month is {@code min(cutDay, last day of the month)} (31 -> 28 / 29 / 30). The purchase of the day of the cut belongs to THAT period.</li>
 *   <li>Due date: DAYS_AFTER_CUT = cut + n calendar days; FIXED_DAY = day {@code dueDay} of the month of the cut when {@code dueDay > cutDay}, else of the next month, clamped to the length of
 *       the month. No holidays: the date is an ESTIMATE and is labelled so.</li>
 *   <li>Terms are versioned: every ESTIMATED period uses the version in force ON ITS CUT DATE; periods with a declared statement are never rewritten. A change of the cut day leaves a transition period
 *       (flag TRANSITION_BILLING_PERIOD); periods outside 20-35 days are flagged SHORT / LONG_BILLING_PERIOD.</li>
 *   <li>The declared cut / due dates of a statement PREVAIL over the estimated ones and anchor the next period (start = declared cut + 1). With PER_STATEMENT nothing is estimated after the last declared
 *       statement: the open period has no cut (NOT_ESTIMABLE). Nothing is ever invented when no terms are declared.</li>
 * </ul>
 */
public final class BillingCalendar {

    public static final String DECLARED = "DECLARED";
    public static final String ESTIMATED = "ESTIMATED";
    public static final String NOT_ESTIMABLE = "NOT_ESTIMABLE";

    public enum CutRule { FIXED_DAY, PER_STATEMENT }

    public enum DueRule { DAYS_AFTER_CUT, FIXED_DAY, PER_STATEMENT }

    public record Terms(long id, LocalDate from, LocalDate to, BigDecimal creditLimit, CutRule cutRule, Integer cutDay, DueRule dueRule, Integer dueDays, Integer dueDay) {
        public boolean covers(LocalDate date) {
            return !date.isBefore(from) && (to == null || !date.isAfter(to));
        }
    }

    /** A declared statement as the calendar needs it. */
    public record Declared(long id, LocalDate periodStart, LocalDate cutDate, LocalDate dueDate) {
    }

    /**
     * One billing period. cut = null: open period without an estimable cut. cutBasis / dueBasis: DECLARED | ESTIMATED | NOT_ESTIMABLE. termsId = version that produced an estimated period
     * (null for declared periods and for NOT_ESTIMABLE ones).
     */
    public record Period(int index, LocalDate start, LocalDate cut, LocalDate due, String cutBasis, String dueBasis, Long statementId, Long termsId, List<String> flags) {
        public boolean declared() {
            return statementId != null;
        }

        public boolean closedAt(LocalDate asOf) {
            return cut != null && !cut.isAfter(asOf);
        }

        public boolean contains(LocalDate date) {
            return !date.isBefore(start) && (cut == null || !date.isAfter(cut));
        }
    }

    private BillingCalendar() {
    }

    public static LocalDate effectiveCut(int cutDay, YearMonth month) {
        return month.atDay(Math.min(cutDay, month.lengthOfMonth()));
    }

    /** First effective cut on or after {@code date}. */
    public static LocalDate firstCutOnOrAfter(int cutDay, LocalDate date) {
        LocalDate cut = effectiveCut(cutDay, YearMonth.from(date));
        return cut.isBefore(date) ? effectiveCut(cutDay, YearMonth.from(date).plusMonths(1)) : cut;
    }

    /** Estimated due date of a statement cut on {@code cut} under {@code terms}; empty when the rule is PER_STATEMENT (nothing is invented). */
    public static Optional<LocalDate> dueDate(Terms terms, LocalDate cut) {
        if (terms == null || terms.dueRule() == DueRule.PER_STATEMENT) {
            return Optional.empty();
        }
        if (terms.dueRule() == DueRule.DAYS_AFTER_CUT) {
            return Optional.of(cut.plusDays(terms.dueDays()));
        }
        YearMonth month = YearMonth.from(cut);
        // the comparison uses the NOMINAL cut day of the terms: a cut on the 31st (28 in February) with due day 30 is due the next month
        int nominalCutDay = terms.cutRule() == CutRule.FIXED_DAY ? terms.cutDay() : cut.getDayOfMonth();
        if (terms.dueDay() <= nominalCutDay) {
            month = month.plusMonths(1);
        }
        return Optional.of(month.atDay(Math.min(terms.dueDay(), month.lengthOfMonth())));
    }

    public static Optional<Terms> versionAt(List<Terms> versions, LocalDate date) {
        return versions.stream().filter(t -> t.covers(date)).findFirst();
    }

    /** Estimated cut of the period that starts on {@code start} and the version that produced it (empty = not estimable). */
    static Optional<Object[]> estimateCut(List<Terms> versions, LocalDate start) {
        Terms v0 = versionAt(versions, start).orElse(null);
        if (v0 == null || v0.cutRule() != CutRule.FIXED_DAY) {
            return Optional.empty();
        }
        LocalDate cut = firstCutOnOrAfter(v0.cutDay(), start);
        Terms v1 = versionAt(versions, cut).orElse(v0);
        if (v1.id() != v0.id()) {
            if (v1.cutRule() != CutRule.FIXED_DAY) {
                return Optional.empty();
            }
            cut = firstCutOnOrAfter(v1.cutDay(), start);
            return Optional.of(new Object[]{cut, v1});
        }
        return Optional.of(new Object[]{cut, v0});
    }

    /**
     * Builds the periods from {@code genStart} up to and including the period that contains (or follows) {@code asOf}. {@code statements} are the ACTIVE declared ones. The last period is the OPEN one
     * (its cut is after asOf or unknown).
     */
    public static List<Period> build(List<Terms> versions, List<Declared> statements, LocalDate genStart, LocalDate asOf) {
        List<Declared> sorted = statements.stream().sorted(Comparator.comparing(Declared::cutDate)).toList();
        List<Period> out = new ArrayList<>();
        LocalDate start = genStart;
        Terms previousVersion = null;
        for (int guard = 0; guard < 1200; guard++) {
            final LocalDate from = start;
            Declared s = sorted.stream().filter(d -> !d.cutDate().isBefore(from)).findFirst().orElse(null);
            if (s != null && !s.periodStart().isAfter(start)) {
                Terms version = versionAt(versions, s.cutDate()).orElse(null);
                LocalDate due = s.dueDate() != null ? s.dueDate() : dueDate(version, s.cutDate()).orElse(null);
                String dueBasis = s.dueDate() != null ? DECLARED : due != null ? ESTIMATED : NOT_ESTIMABLE;
                List<String> flags = new ArrayList<>();
                if (version != null && version.cutRule() == CutRule.FIXED_DAY && !effectiveCut(version.cutDay(), YearMonth.from(s.cutDate())).equals(s.cutDate())) {
                    flags.add("CUT_DATE_DIFFERS_FROM_RULE");
                }
                if (s.dueDate() == null && due == null) {
                    flags.add("DUE_DATE_UNKNOWN");
                }
                out.add(new Period(out.size(), start, s.cutDate(), due, DECLARED, dueBasis, s.id(), null, flags));
                previousVersion = version;
                start = s.cutDate().plusDays(1);
                if (s.cutDate().isAfter(asOf)) {
                    break;
                }
                continue;
            }
            Object[] estimate = estimateCut(versions, start).orElse(null);
            if (estimate == null) {
                List<String> flags = new ArrayList<>(List.of("CUT_NOT_ESTIMABLE", "DUE_DATE_UNKNOWN"));
                out.add(new Period(out.size(), start, null, null, NOT_ESTIMABLE, NOT_ESTIMABLE, null, null, flags));
                break;
            }
            LocalDate cut = (LocalDate) estimate[0];
            Terms version = (Terms) estimate[1];
            if (s != null && !cut.isBefore(s.periodStart())) {
                cut = s.periodStart().minusDays(1);
            }
            LocalDate due = dueDate(version, cut).orElse(null);
            List<String> flags = new ArrayList<>();
            long days = java.time.temporal.ChronoUnit.DAYS.between(start, cut) + 1;
            if (previousVersion != null && (previousVersion.cutRule() != version.cutRule() || !java.util.Objects.equals(previousVersion.cutDay(), version.cutDay()))) {
                flags.add("TRANSITION_BILLING_PERIOD");
            }
            if (days < 20) {
                flags.add("SHORT_BILLING_PERIOD");
            } else if (days > 35) {
                flags.add("LONG_BILLING_PERIOD");
            }
            if (due == null) {
                flags.add("DUE_DATE_UNKNOWN");
            }
            out.add(new Period(out.size(), start, cut, due, ESTIMATED, due == null ? NOT_ESTIMABLE : ESTIMATED, null, version.id(), flags));
            previousVersion = version;
            start = cut.plusDays(1);
            if (cut.isAfter(asOf)) {
                break;
            }
        }
        return out;
    }
}
