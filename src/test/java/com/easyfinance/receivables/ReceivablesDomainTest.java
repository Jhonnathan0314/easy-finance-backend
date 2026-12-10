package com.easyfinance.receivables;

import com.easyfinance.receivables.application.service.CanonicalRequest;
import com.easyfinance.receivables.domain.*;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReceivablesDomainTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private static PartialDate exact(String iso) {
        return PartialDate.of(LocalDate.parse(iso), DatePrecision.EXACT);
    }

    private static LedgerMath.Entry opening(String capital, PartialDate when) {
        return new LedgerMath.Entry(1L, MovementType.OPENING_BALANCE, d(capital), d("0"), when);
    }

    private static LedgerMath.Entry disb(long id, String capital, PartialDate when) {
        return new LedgerMath.Entry(id, MovementType.DISBURSEMENT, d(capital), d("0"), when);
    }

    private static LedgerMath.Entry coll(long id, String capital, PartialDate when) {
        return new LedgerMath.Entry(id, MovementType.COLLECTION, d(capital), d("0"), when);
    }

    // ---- PartialDate

    @Test
    void partialDatesAreNormalizedAndValidated() {
        assertThat(PartialDate.of(LocalDate.of(2025, 3, 17), DatePrecision.MONTH).date()).isEqualTo(LocalDate.of(2025, 3, 1));
        assertThat(PartialDate.of(LocalDate.of(2025, 3, 17), DatePrecision.YEAR).date()).isEqualTo(LocalDate.of(2025, 1, 1));
        assertThat(PartialDate.of(null, null)).isEqualTo(PartialDate.UNKNOWN);
        assertThatThrownBy(() -> PartialDate.of(LocalDate.of(2025, 3, 17), null)).isInstanceOf(BusinessRuleViolationException.class);
        assertThatThrownBy(() -> PartialDate.of(null, DatePrecision.EXACT)).isInstanceOf(BusinessRuleViolationException.class);
        assertThatThrownBy(() -> PartialDate.of(LocalDate.of(2025, 3, 17), DatePrecision.UNKNOWN)).isInstanceOf(BusinessRuleViolationException.class);
    }

    @Test
    void futureDetectionOnlyWhenWholePeriodIsAhead() {
        assertThat(exact("2026-12-11").isFuture(TODAY)).isTrue();
        assertThat(exact("2026-12-10").isFuture(TODAY)).isFalse();
        assertThat(PartialDate.of(LocalDate.of(2026, 12, 25), DatePrecision.MONTH).isFuture(TODAY)).isFalse();
        assertThat(PartialDate.of(LocalDate.of(2027, 1, 1), DatePrecision.MONTH).isFuture(TODAY)).isTrue();
        assertThat(PartialDate.of(LocalDate.of(2026, 6, 1), DatePrecision.YEAR).isFuture(TODAY)).isFalse();
        assertThat(PartialDate.of(LocalDate.of(2027, 6, 1), DatePrecision.YEAR).isFuture(TODAY)).isTrue();
        assertThat(PartialDate.UNKNOWN.isFuture(TODAY)).isFalse();
    }

    @Test
    void provablyBeforeNeedsDisjointKnownPeriods() {
        assertThat(exact("2025-01-31").provablyBefore(exact("2025-02-01"))).isTrue();
        assertThat(PartialDate.of(LocalDate.of(2025, 1, 1), DatePrecision.MONTH).provablyBefore(exact("2025-01-20"))).isFalse();
        assertThat(PartialDate.UNKNOWN.provablyBefore(exact("2025-01-20"))).isFalse();
    }

    // ---- LedgerMath

    @Test
    void aggregatesSplitCapitalAndInterest() {
        var a = LedgerMath.aggregates(List.of(opening("1000.00", PartialDate.UNKNOWN), disb(2, "500.00", exact("2025-01-01")),
                new LedgerMath.Entry(3L, MovementType.COLLECTION, d("300.00"), d("40.00"), exact("2025-02-01"))));
        assertThat(a.opening()).isEqualByComparingTo("1000");
        assertThat(a.disbursed()).isEqualByComparingTo("500");
        assertThat(a.recovered()).isEqualByComparingTo("300");
        assertThat(a.interest()).isEqualByComparingTo("40");
        assertThat(a.outstanding()).isEqualByComparingTo("1200");
        assertThat(a.derivedState()).isEqualTo(ReceivableState.ACTIVE);
    }

    @Test
    void chronologyWithAllExactDatesBlocksCollectionBeforeCapital() {
        var c = LedgerMath.chronology(List.of(disb(1, "1000.00", exact("2025-03-01")), coll(2, "500.00", exact("2025-02-01"))));
        assertThat(c.provablyNegative()).isTrue();
        var ok = LedgerMath.chronology(List.of(disb(1, "1000.00", exact("2025-01-01")), coll(2, "500.00", exact("2025-02-01"))));
        assertThat(ok.provablyNegative()).isFalse();
        assertThat(ok.inconclusive()).isFalse();
    }

    @Test
    void chronologySameDayCountsCapitalBeforeCollection() {
        var c = LedgerMath.chronology(List.of(disb(1, "100.00", exact("2025-02-01")), coll(2, "100.00", exact("2025-02-01"))));
        assertThat(c.provablyNegative()).isFalse();
    }

    @Test
    void chronologyWithUnknownDisbursementDateIsNeverBlocking() {
        var c = LedgerMath.chronology(List.of(disb(1, "1000.00", PartialDate.UNKNOWN), coll(2, "500.00", exact("2025-02-01"))));
        assertThat(c.provablyNegative()).isFalse();
    }

    @Test
    void chronologyPartialDatesGiveInconclusiveWarningOnly() {
        var month = PartialDate.of(LocalDate.of(2025, 2, 1), DatePrecision.MONTH);
        var c = LedgerMath.chronology(List.of(disb(1, "1000.00", month), coll(2, "500.00", exact("2025-02-10"))));
        assertThat(c.provablyNegative()).isFalse();
        assertThat(c.inconclusive()).isTrue();
    }

    @Test
    void chronologyIgnoresOpeningBalanceWithoutDate() {
        var c = LedgerMath.chronology(List.of(opening("1000.00", PartialDate.UNKNOWN), coll(2, "500.00", exact("2025-02-10"))));
        assertThat(c.provablyNegative()).isFalse();
        assertThat(c.inconclusive()).isFalse();
    }

    @Test
    void chronologyProvesNegativeWhenCollectionsExceedEverythingThatCouldExist() {
        var c = LedgerMath.chronology(List.of(disb(1, "100.00", exact("2025-01-01")), coll(2, "150.00", exact("2025-02-01"))));
        assertThat(c.provablyNegative()).isTrue();
    }

    // ---- CanonicalRequest

    @Test
    void canonicalRequestIsStableAcrossFormatting() {
        String a = CanonicalRequest.of("X").put("name", "  Ana  ").money("amount", d("10")).put("date", LocalDate.of(2025, 1, 1)).sha256();
        String b = CanonicalRequest.of("X").money("amount", d("10.00")).put("date", LocalDate.of(2025, 1, 1)).put("name", "Ana").sha256();
        assertThat(a).isEqualTo(b).hasSize(64);
        assertThat(CanonicalRequest.of("X").put("name", "Ana").money("amount", d("10.01")).sha256()).isNotEqualTo(a);
        assertThat(CanonicalRequest.of("X").put("note", "   ").sha256()).isEqualTo(CanonicalRequest.of("X").put("note", null).sha256());
    }
}
