package com.easyfinance.assets.domain;

import com.easyfinance.assets.domain.AssetValueMath.Decomposition;
import com.easyfinance.assets.domain.AssetValueMath.Ownership;
import com.easyfinance.assets.domain.AssetValueMath.Valuation;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AssetValueMathTest {

    private static LocalDate d(String s) {
        return LocalDate.parse(s);
    }

    private static BigDecimal n(String s) {
        return new BigDecimal(s);
    }

    private static Valuation v(long id, String date, String amount) {
        return new Valuation(id, d(date), n(amount), "APPRAISAL");
    }

    private static Ownership o(long id, String from, String percent, String origin) {
        return new Ownership(id, d(from), n(percent), origin);
    }

    private final List<Valuation> vals = List.of(v(1, "2026-01-01", "100000000"), v(2, "2026-06-01", "150000000"));

    @Test
    void valueIsAStepOfTheLastDeclaredValuationNeverInterpolatedNorExtrapolatedBackwards() {
        List<Ownership> own = List.of(o(1, "2025-01-01", "100", "INITIAL"));
        assertThat(AssetValueMath.valueAt(vals, own, d("2025-12-31")).recognized()).isFalse();           // before the first valuation: not recognized, never zero
        assertThat(AssetValueMath.valueAt(vals, own, d("2025-12-31")).attributable()).isNull();
        assertThat(AssetValueMath.valueAt(vals, own, d("2026-01-01")).attributable()).isEqualByComparingTo("100000000");
        assertThat(AssetValueMath.valueAt(vals, own, d("2026-05-31")).attributable()).isEqualByComparingTo("100000000");   // no interpolation
        assertThat(AssetValueMath.valueAt(vals, own, d("2026-06-01")).attributable()).isEqualByComparingTo("150000000");
        assertThat(AssetValueMath.valueAt(vals, own, d("2030-01-01")).attributable()).isEqualByComparingTo("150000000");
    }

    @Test
    void historyUsesThePercentOfItsOwnDateAndWithoutOwnershipTheAssetIsNotRecognized() {
        List<Ownership> own = List.of(o(1, "2026-01-01", "100", "INITIAL"), o(2, "2026-09-01", "50", "ADJUSTMENT"));
        assertThat(AssetValueMath.valueAt(vals, own, d("2026-08-31")).attributable()).isEqualByComparingTo("150000000");
        assertThat(AssetValueMath.valueAt(vals, own, d("2026-09-01")).attributable()).isEqualByComparingTo("75000000");
        assertThat(AssetValueMath.valueAt(vals, own, d("2026-09-01")).commercial()).isEqualByComparingTo("150000000");     // the valuation is always the whole asset
        assertThat(AssetValueMath.valueAt(vals, List.of(o(1, "2026-07-01", "100", "INITIAL")), d("2026-06-15")).recognized()).isFalse();
    }

    @Test
    void zeroPercentAfterADisposalIsARealZeroNotAnInventedOne() {
        List<Ownership> own = List.of(o(1, "2026-01-01", "100", "INITIAL"), o(2, "2026-10-01", "0", "DISPOSAL"));
        var value = AssetValueMath.valueAt(vals, own, d("2026-10-01"));
        assertThat(value.recognized()).isTrue();
        assertThat(value.attributable()).isEqualByComparingTo("0");
    }

    @Test
    void decompositionAddsUpExactlyAndSeparatesRecognitionRevaluationOwnershipAndDisposal() {
        List<Ownership> own = List.of(o(1, "2026-01-01", "100", "INITIAL"), o(2, "2026-09-01", "80", "ADJUSTMENT"), o(3, "2026-10-01", "50", "DISPOSAL"));
        Decomposition first = AssetValueMath.decompose(vals, own, d("2025-12-31"), d("2026-05-31"));
        assertThat(first.recognition()).isEqualByComparingTo("100000000");
        assertThat(first.total()).isEqualByComparingTo("100000000");
        Decomposition range = AssetValueMath.decompose(vals, own, d("2026-05-31"), d("2026-12-31"));
        assertThat(range.recognition()).isEqualByComparingTo("0");
        assertThat(range.revaluation()).isEqualByComparingTo("50000000");                                // 100M -> 150M at 100 %
        assertThat(range.ownershipAdjustment()).isEqualByComparingTo("-30000000");                       // 150M x (80 - 100) %
        assertThat(range.disposal()).isEqualByComparingTo("-45000000");                                  // 150M x (50 - 80) %
        BigDecimal before = AssetValueMath.valueAt(vals, own, d("2026-05-31")).attributable();
        BigDecimal after = AssetValueMath.valueAt(vals, own, d("2026-12-31")).attributable();
        assertThat(range.total()).isEqualByComparingTo(after.subtract(before));
    }

    @Test
    void valuationAndOwnershipChangeOnTheSameDayStillTelescope() {
        List<Ownership> own = List.of(o(1, "2026-01-01", "100", "INITIAL"), o(2, "2026-06-01", "60", "DISPOSAL"));
        Decomposition d = AssetValueMath.decompose(vals, own, d("2026-05-31"), d("2026-06-01"));
        assertThat(d.revaluation()).isEqualByComparingTo("50000000");            // at the percent of the day before
        assertThat(d.disposal()).isEqualByComparingTo("-60000000");              // the sold 40 % valued at the NEW valuation (150M)
        assertThat(d.total()).isEqualByComparingTo("-10000000");                 // 100M -> 60 % of 150M = 90M
    }

    @Test
    void capitalizedInvestmentNeverEntersTheValueOnlyTheInformativeCostBasis() {
        List<Ownership> own = List.of(o(1, "2026-01-01", "100", "INITIAL"));
        // the value function has no input for improvements: whatever was spent after the last valuation, the value is the valuation x percent
        assertThat(AssetValueMath.valueAt(vals, own, d("2026-12-01")).attributable()).isEqualByComparingTo("150000000");
        assertThat(AssetValueMath.costBasis(n("90000000"), n("12000000"))).isEqualByComparingTo("102000000");
        assertThat(AssetValueMath.costBasis(null, n("12000000"))).isEqualByComparingTo("12000000");
    }

    @Test
    void partialSaleCarryingRecoveryAndGainLoss() {
        BigDecimal carrying = AssetValueMath.carryingValue(n("200000000"), n("30"));
        assertThat(carrying).isEqualByComparingTo("60000000");
        assertThat(AssetValueMath.recoveryOfValue(n("75000000"), carrying)).isEqualByComparingTo("60000000");
        assertThat(AssetValueMath.gainLoss(n("75000000"), carrying)).isEqualByComparingTo("15000000");
        assertThat(AssetValueMath.recoveryOfValue(n("50000000"), carrying)).isEqualByComparingTo("50000000");
        assertThat(AssetValueMath.gainLoss(n("50000000"), carrying)).isEqualByComparingTo("-10000000");
    }

    @Test
    void staleAfterTwelveMonths() {
        assertThat(AssetValueMath.stale(d("2025-12-20"), d("2026-12-20"))).isFalse();
        assertThat(AssetValueMath.stale(d("2025-12-19"), d("2026-12-20"))).isTrue();
        assertThat(AssetValueMath.ageMonths(d("2026-01-15"), d("2026-12-20"))).isEqualTo(11);
    }
}
