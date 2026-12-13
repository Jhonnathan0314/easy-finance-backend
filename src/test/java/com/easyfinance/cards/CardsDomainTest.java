package com.easyfinance.cards;

import com.easyfinance.cards.domain.BillingCalendar;
import com.easyfinance.cards.domain.BillingCalendar.CutRule;
import com.easyfinance.cards.domain.BillingCalendar.DueRule;
import com.easyfinance.cards.domain.BillingCalendar.Period;
import com.easyfinance.cards.domain.BillingCalendar.Terms;
import com.easyfinance.cards.domain.BillingModel;
import com.easyfinance.cards.domain.BillingModel.Flow;
import com.easyfinance.cards.domain.BillingModel.FlowKind;
import com.easyfinance.cards.domain.BillingModel.PeriodFigures;
import com.easyfinance.cards.domain.BillingModel.Status;
import com.easyfinance.cards.domain.CardRules;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CardsDomainTest {

    private static LocalDate d(String s) {
        return LocalDate.parse(s);
    }

    private static BigDecimal n(String s) {
        return new BigDecimal(s);
    }

    private static Terms terms(long id, String from, String to, int cut, int dueDays) {
        return new Terms(id, d(from), to == null ? null : d(to), null, CutRule.FIXED_DAY, cut, DueRule.DAYS_AFTER_CUT, dueDays, null);
    }

    @Test
    void cutsUseTheLastDayOfShortMonthsAndLeapYears() {
        assertThat(BillingCalendar.effectiveCut(30, YearMonth.of(2026, 2))).isEqualTo(d("2026-02-28"));
        assertThat(BillingCalendar.effectiveCut(31, YearMonth.of(2028, 2))).isEqualTo(d("2028-02-29"));
        assertThat(BillingCalendar.effectiveCut(31, YearMonth.of(2026, 4))).isEqualTo(d("2026-04-30"));
        assertThat(BillingCalendar.effectiveCut(30, YearMonth.of(2026, 1))).isEqualTo(d("2026-01-30"));
        assertThat(BillingCalendar.firstCutOnOrAfter(31, d("2026-02-10"))).isEqualTo(d("2026-02-28"));
    }

    @Test
    void periodsAreContiguousAndDatesAreEstimatedFromDeclaredTerms() {
        List<Period> periods = BillingCalendar.build(List.of(terms(1, "2026-01-01", null, 15, 20)), List.of(), d("2026-01-01"), d("2026-04-20"));
        assertThat(periods).isNotEmpty();
        for (int i = 1; i < periods.size(); i++) {
            assertThat(periods.get(i).start()).isEqualTo(periods.get(i - 1).cut().plusDays(1));
        }
        Period first = periods.get(0);
        assertThat(first.cut()).isEqualTo(d("2026-01-15"));
        assertThat(first.due()).isEqualTo(d("2026-02-04"));
        assertThat(first.cutBasis()).isEqualTo(BillingCalendar.ESTIMATED);
    }

    @Test
    void withoutTermsNothingIsInvented() {
        List<Period> p = BillingCalendar.build(List.of(), List.of(), d("2026-01-01"), d("2026-04-20"));
        assertThat(p).hasSize(1);
        assertThat(p.get(0).cut()).isNull();
        assertThat(p.get(0).cutBasis()).isEqualTo(BillingCalendar.NOT_ESTIMABLE);
        assertThat(p.get(0).due()).isNull();
    }

    @Test
    void termsChangeProducesATransitionPeriod() {
        List<Period> periods = BillingCalendar.build(List.of(terms(1, "2026-01-01", "2026-02-09", 15, 20), terms(2, "2026-02-10", null, 25, 20)), List.of(), d("2026-01-01"), d("2026-04-30"));
        assertThat(periods.stream().flatMap(p -> p.flags().stream())).anyMatch(f -> f.contains("TRANSITION") || f.contains("SHORT") || f.contains("LONG"));
    }

    private static List<Period> twoPeriods() {
        return BillingCalendar.build(List.of(terms(1, "2026-01-01", null, 15, 10)), List.of(), d("2026-01-01"), d("2026-03-20"));
    }

    @Test
    void fifoAppliesPaymentsToTheOldestBilledPeriodAndMagnitudesAreIndependent() {
        List<Period> periods = twoPeriods();
        List<Flow> flows = List.of(new Flow(d("2026-01-05"), FlowKind.CHARGE, n("100")), new Flow(d("2026-02-05"), FlowKind.CHARGE, n("50")), new Flow(d("2026-02-01"), FlowKind.PAYMENT, n("40")));
        BillingModel.Result r = BillingModel.compute(periods, Map.of(), BigDecimal.ZERO, flows, d("2026-03-20"));
        PeriodFigures first = r.periods().get(0);
        assertThat(first.totalDue()).isEqualByComparingTo("100");
        assertThat(first.paymentsApplied()).isEqualByComparingTo("40");
        assertThat(first.pending()).isEqualByComparingTo("60");
        assertThat(first.minimumKnown()).isFalse();
        assertThat(first.minimumPayment()).isNull();
        assertThat(first.status()).isEqualTo(Status.OVERDUE);
        assertThat(first.overdueKind()).isEqualTo(BillingModel.OverdueKind.MINIMUM_UNKNOWN);
    }

    @Test
    void overdueKindDependsOnTheDeclaredMinimum() {
        List<Period> periods = twoPeriods();
        List<Flow> flows = List.of(new Flow(d("2026-01-05"), FlowKind.CHARGE, n("100")), new Flow(d("2026-01-31"), FlowKind.PAYMENT, n("30")));
        long id = 7;
        Period p0 = periods.get(0);
        Period declared = new Period(p0.index(), p0.start(), p0.cut(), p0.due(), "DECLARED", "DECLARED", id, p0.termsId(), p0.flags());
        List<Period> withDeclared = new java.util.ArrayList<>(periods);
        withDeclared.set(0, declared);
        BillingModel.Result below = BillingModel.compute(withDeclared, Map.of(id, new BillingModel.DeclaredFigures(null, n("50"))), BigDecimal.ZERO, flows, d("2026-03-20"));
        assertThat(below.periods().get(0).overdueKind()).isEqualTo(BillingModel.OverdueKind.BELOW_MINIMUM);
        BillingModel.Result above = BillingModel.compute(withDeclared, Map.of(id, new BillingModel.DeclaredFigures(null, n("20"))), BigDecimal.ZERO, flows, d("2026-03-20"));
        assertThat(above.periods().get(0).overdueKind()).isEqualTo(BillingModel.OverdueKind.ABOVE_MINIMUM_BELOW_TOTAL);
    }

    @Test
    void ruleHelpersClassifyAndAccumulate() {
        assertThat(CardRules.classify("INTEREST", null)).isEqualTo(CardRules.EconomicClass.FINANCIAL_COST);
        assertThat(CardRules.classify("INSURANCE", null)).isEqualTo(CardRules.EconomicClass.CONSUMPTION);
        assertThat(CardRules.classify("REFUND", null)).isEqualTo(CardRules.EconomicClass.NEGATIVE_CONSUMPTION);
        assertThat(CardRules.classify("CHARGE_REVERSAL", "FEE")).isEqualTo(CardRules.EconomicClass.NEGATIVE_FINANCIAL_COST);
        assertThat(CardRules.classify("OTHER_CREDIT", null)).isEqualTo(CardRules.EconomicClass.LIABILITY_ONLY);
        assertThat(CardRules.fits(n("100"), n("60"), n("40"))).isTrue();
        assertThat(CardRules.fits(n("100"), n("60"), n("41"))).isFalse();
        assertThat(CardRules.openingStatus(n("500"), n("500"), true, true)).isEmpty();
        assertThat(CardRules.openingStatus(n("500"), n("400"), true, true)).contains("CARD_OPENING_MISMATCH");
        assertThat(CardRules.openingStatus(n("0"), n("400"), false, true)).contains("CARD_OPENING_COMPOSITION_MISSING");
    }
}
