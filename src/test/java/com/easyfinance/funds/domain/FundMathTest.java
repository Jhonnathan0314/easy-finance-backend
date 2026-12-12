package com.easyfinance.funds.domain;

import com.easyfinance.funds.domain.FundMath.Flow;
import com.easyfinance.funds.domain.FundMath.Suggestion;
import com.easyfinance.periods.domain.CycleConfig;
import com.easyfinance.periods.domain.PeriodResolver;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class FundMathTest {

    private static BigDecimal n(String v) {
        return new BigDecimal(v);
    }

    private static LocalDate d(String v) {
        return LocalDate.parse(v);
    }

    private static Flow in(long id, String date, String amount) {
        return new Flow(id, d(date), n(amount));
    }

    private static Flow out(long id, String date, String amount) {
        return new Flow(id, d(date), n(amount).negate());
    }

    // ------------------------------------------------------------------------------------------------ chronological balance
    @Test
    void balanceIsTheSumAndFirstNegativeLooksAtEveryDateNotOnlyTheEnd() {
        // final balance is 50 (positive) but on 2026-03-01 the withdrawal precedes the contribution: negative in time
        List<Flow> flows = List.of(out(1, "2026-03-01", "100"), in(2, "2026-03-05", "200"), out(3, "2026-03-10", "50"));
        assertThat(FundMath.balance(flows)).isEqualByComparingTo("50");
        var negative = FundMath.firstNegative(flows);
        assertThat(negative).isPresent();
        assertThat(negative.get().date()).isEqualTo(d("2026-03-01"));
        assertThat(negative.get().balance()).isEqualByComparingTo("-100");
    }

    @Test
    void inflowsOfTheSameDateAreCountedBeforeItsOutflows() {
        assertThat(FundMath.firstNegative(List.of(out(1, "2026-03-01", "100"), in(2, "2026-03-01", "100")))).isEmpty();
        assertThat(FundMath.firstNegative(List.of(out(1, "2026-03-01", "100"), in(2, "2026-03-01", "99")))).isPresent();
    }

    @Test
    void cancellingAnInflowIsRejectedWhenLaterOutflowsWouldGoNegative() {
        List<Flow> flows = List.of(in(1, "2026-01-01", "300"), in(2, "2026-02-01", "100"), out(3, "2026-02-15", "350"));
        assertThat(FundMath.firstNegative(flows)).isEmpty();
        var without = FundMath.with(flows, Set.of(1L), List.of());
        assertThat(FundMath.firstNegative(without).get().date()).isEqualTo(d("2026-02-15"));
        // replacing the 300 contribution by one of 200 is rejected, by one of 250 is accepted
        assertThat(FundMath.firstNegative(FundMath.with(flows, Set.of(1L), List.of(in(-1, "2026-01-01", "200")))).get().date()).isEqualTo(d("2026-02-15"));
        assertThat(FundMath.firstNegative(FundMath.with(flows, Set.of(1L), List.of(in(-1, "2026-01-01", "250"))))).isEmpty();
    }

    @Test
    void anOutflowDatedBeforeTheContributionsCannotFit() {
        List<Flow> flows = List.of(in(1, "2026-02-01", "500"));
        assertThat(FundMath.firstNegative(FundMath.with(flows, Set.of(), List.of(out(-1, "2026-01-15", "1"))))).isPresent();
    }

    @Test
    void balanceUpToIgnoresLaterMovements() {
        List<Flow> flows = List.of(in(1, "2026-01-01", "100"), in(2, "2026-02-01", "50"), out(3, "2026-03-01", "20"));
        assertThat(FundMath.balanceUpTo(flows, d("2026-02-15"))).isEqualByComparingTo("150");
        assertThat(FundMath.balanceUpTo(flows, d("2025-12-31"))).isEqualByComparingTo("0");
    }

    // ------------------------------------------------------------------------------------------------ shortfall / coverage
    @Test
    void shortfallAndCoverageWithoutCapAndWithoutTarget() {
        assertThat(FundMath.shortfall(n("1000"), n("400"))).isEqualByComparingTo("600");
        assertThat(FundMath.shortfall(n("1000"), n("1500"))).isEqualByComparingTo("0");
        assertThat(FundMath.shortfall(null, n("5"))).isNull();
        assertThat(FundMath.coverage(n("1000"), n("400"))).isEqualByComparingTo("0.4");
        assertThat(FundMath.coverage(n("1000"), n("1500"))).isEqualByComparingTo("1.5");
        assertThat(FundMath.coverage(null, n("5"))).isNull();
    }

    // ------------------------------------------------------------------------------------------------ suggestion
    private static Suggestion calendar(String target, String balance, String date, DatePrecision p, String today) {
        return FundMath.suggest(target == null ? null : n(target), n(balance), date == null ? null : d(date), p, d(today), YearMonth::from);
    }

    @Test
    void suggestionCeilsToThousandsOverTheRemainingCyclesIncludingTheCurrentOne() {
        // today 2026-12-20 (cycle 2026-12) .. due 2027-03-10 (cycle 2027-03): 4 cycles. shortfall 1.000.001 / 4 = 250.000,25 -> 251.000
        Suggestion s = calendar("1500001", "500000", "2027-03-10", DatePrecision.EXACT, "2026-12-20");
        assertThat(s.status()).isEqualTo("OK");
        assertThat(s.remainingCycles()).isEqualTo(4);
        assertThat(s.perCycle()).isEqualByComparingTo("251000");
        assertThat(s.approximate()).isFalse();
        // the suggestion times the cycles always covers the shortfall
        assertThat(s.perCycle().multiply(BigDecimal.valueOf(4))).isGreaterThanOrEqualTo(s.shortfall());
    }

    @Test
    void suggestionStatuses() {
        assertThat(calendar(null, "0", "2027-03-10", DatePrecision.EXACT, "2026-12-20").status()).isEqualTo("NO_TARGET");
        assertThat(calendar("1000", "0", null, DatePrecision.NONE, "2026-12-20").status()).isEqualTo("NO_TARGET_DATE");
        Suggestion funded = calendar("1000", "1000", "2027-03-10", DatePrecision.EXACT, "2026-12-20");
        assertThat(funded.status()).isEqualTo("FUNDED");
        assertThat(funded.perCycle()).isEqualByComparingTo("0");
        Suggestion overdue = calendar("1500", "0", "2026-11-10", DatePrecision.EXACT, "2026-12-20");
        assertThat(overdue.status()).isEqualTo("OVERDUE");
        assertThat(overdue.perCycle()).isEqualByComparingTo("2000");
        // same cycle: one cycle left
        assertThat(calendar("500000", "0", "2026-12-31", DatePrecision.EXACT, "2026-12-20").remainingCycles()).isEqualTo(1);
    }

    @Test
    void approximateMonthDateGivesARangeWithTheConservativeValueAsPerCycle() {
        // due somewhere in 2027-03: cycles 2026-12..2027-03 = 4 (calendar: first and last day are in the same label) -> no spread in calendar months
        Suggestion s = calendar("1200000", "0", "2027-03-01", DatePrecision.MONTH, "2026-12-20");
        assertThat(s.approximate()).isTrue();
        assertThat(s.remainingCycles()).isEqualTo(4);
        assertThat(s.perCycle()).isEqualByComparingTo("300000");
        // with a cycle starting on day 15 (label = month of closing) the first day of March closes in March and the last day closes in April: a real range
        PeriodResolver cycle = PeriodResolver.retrospective(15);
        Suggestion r = FundMath.suggest(n("1200000"), n("0"), d("2027-03-01"), DatePrecision.MONTH, d("2026-12-20"), cycle::labelOf);
        assertThat(r.approximate()).isTrue();
        assertThat(r.remainingCycles()).isLessThan(r.remainingCyclesMax());
        assertThat(r.rangeMin()).isLessThanOrEqualTo(r.rangeMax());
        assertThat(r.perCycle()).isEqualByComparingTo(r.rangeMax());
    }

    @Test
    void decemberTransitionCycleUsesTheEf07LabelsOfTheOperativeConfiguration() {
        // calendar months until 2026-11, cycle starting on day 15 from the cycle labelled 2026-12 on: label 2026-11 = 11-01..11-14 (transition), label 2026-12 = 11-15..12-14
        PeriodResolver resolver = PeriodResolver.operative(List.of(new CycleConfig(YearMonth.of(2026, 12), 15)));
        assertThat(resolver.labelOf(d("2026-11-20"))).isEqualTo(YearMonth.of(2026, 12));
        // today 2026-11-20 and due 2026-12-10 are BOTH in the cycle 2026-12: one cycle left (calendar months would say two)
        Suggestion s = FundMath.suggest(n("900000"), n("0"), d("2026-12-10"), DatePrecision.EXACT, d("2026-11-20"), resolver::labelOf);
        assertThat(s.remainingCycles()).isEqualTo(1);
        assertThat(s.perCycle()).isEqualByComparingTo("900000");
        Suggestion calendar = FundMath.suggest(n("900000"), n("0"), d("2026-12-10"), DatePrecision.EXACT, d("2026-11-20"), YearMonth::from);
        assertThat(calendar.remainingCycles()).isEqualTo(2);
    }

    @Test
    void roundUpToUnit() {
        assertThat(FundMath.roundUpToUnit(n("1000"))).isEqualByComparingTo("1000");
        assertThat(FundMath.roundUpToUnit(n("1000.01"))).isEqualByComparingTo("2000");
        assertThat(FundMath.roundUpToUnit(n("0.01"))).isEqualByComparingTo("1000");
    }

    // ------------------------------------------------------------------------------------------------ renewal keeps the remaining balance: the shortfall uses the vigent target
    @Test
    void afterARenewalTheShortfallUsesTheNewTargetAndTheRemainingBalance() {
        BigDecimal remaining = n("350000");
        // previous target (1.000.000) was used; renewed to 1.200.000 due in 12 months: the remaining balance counts
        Suggestion s = FundMath.suggest(n("1200000"), remaining, d("2027-12-15"), DatePrecision.EXACT, d("2026-12-20"), YearMonth::from);
        assertThat(s.shortfall()).isEqualByComparingTo("850000");
        assertThat(s.remainingCycles()).isEqualTo(13);
        assertThat(s.perCycle()).isEqualByComparingTo("66000");
    }
}
