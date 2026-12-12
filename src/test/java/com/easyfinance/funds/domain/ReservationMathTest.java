package com.easyfinance.funds.domain;

import com.easyfinance.funds.domain.ReservationMath.Fund;
import com.easyfinance.funds.domain.ReservationMath.Reservation;
import com.easyfinance.funds.domain.ReservationMath.Viewer;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReservationMathTest {

    private static final long ADMIN = 1, ME = 2, OTHER = 3;

    private static BigDecimal n(String v) {
        return new BigDecimal(v);
    }

    private static final List<Fund> FUNDS = List.of(
            new Fund(10, FundScope.FAMILY, null, null, n("1000")),          // family virtual
            new Fund(11, FundScope.FAMILY, null, 500L, n("200")),           // family held in account 500
            new Fund(12, FundScope.INDIVIDUAL, ME, 501L, n("300")),         // mine, held in 501
            new Fund(13, FundScope.INDIVIDUAL, OTHER, 502L, n("400")),      // someone else's, held in 502
            new Fund(14, FundScope.INDIVIDUAL, OTHER, null, n("50")));      // someone else's, virtual

    @Test
    void everyFundIsCountedOnceAndAdminSeesEverything() {
        Reservation r = ReservationMath.reserve(FUNDS, new Viewer(ADMIN, true), null);
        assertThat(r.reserved()).isEqualByComparingTo("1950");
        assertThat(r.family()).isEqualByComparingTo("1200");
        assertThat(r.individualVisible()).isEqualByComparingTo("750");
        assertThat(r.individualOthersAggregate()).isNull();
        assertThat(r.heldByAccount()).containsOnlyKeys(500L, 501L, 502L);
    }

    @Test
    void aMemberSeesOnlyAnAggregateOfTheOthersIndividualFundsAndNeverTheirAccounts() {
        Reservation r = ReservationMath.reserve(FUNDS, new Viewer(ME, false), null);
        // total reserved is the SAME real number (so free = total - reserved is right for everyone) ...
        assertThat(r.reserved()).isEqualByComparingTo("1950");
        assertThat(r.family()).isEqualByComparingTo("1200");
        assertThat(r.individualVisible()).isEqualByComparingTo("300");
        assertThat(r.individualOthersAggregate()).isEqualByComparingTo("450");
        // ... but the account lines carry no trace of the others' individual funds
        assertThat(r.heldByAccount()).containsOnlyKeys(500L, 501L);
        assertThat(r.heldByAccount()).doesNotContainKey(502L);
        assertThat(r.reserved()).isEqualByComparingTo(r.family().add(r.individualVisible()).add(r.individualOthersAggregate()));
    }

    @Test
    void noDoubleDiscountBetweenFamilyAndIndividualReserves() {
        // household view counts each fund once; the individual view of T counts ONLY T's individual funds (family reserves are the household's, not T's)
        Reservation household = ReservationMath.reserve(FUNDS, new Viewer(ADMIN, true), null);
        Reservation me = ReservationMath.reserve(FUNDS, new Viewer(ADMIN, true), ME);
        Reservation other = ReservationMath.reserve(FUNDS, new Viewer(ADMIN, true), OTHER);
        assertThat(me.reserved()).isEqualByComparingTo("300");
        assertThat(other.reserved()).isEqualByComparingTo("450");
        assertThat(me.family()).isEqualByComparingTo("0");
        assertThat(household.reserved()).isEqualByComparingTo(household.family().add(me.reserved()).add(other.reserved()));
    }

    @Test
    void aSingleForeignFundIsNotIdentifiedByTheAggregateButItsAmountIsTheLimit() {
        List<Fund> one = List.of(new Fund(1, FundScope.INDIVIDUAL, OTHER, 9L, n("123")));
        Reservation r = ReservationMath.reserve(one, new Viewer(ME, false), null);
        assertThat(r.heldByAccount()).isEmpty();
        assertThat(r.individualVisible()).isEqualByComparingTo("0");
        assertThat(r.individualOthersAggregate()).isEqualByComparingTo("123");
    }

    @Test
    void freeKeepsItsSignAndAvailableToSpendNeverGoesNegative() {
        assertThat(ReservationMath.free(n("1000"), n("1500"))).isEqualByComparingTo("-500");
        assertThat(ReservationMath.availableToSpend(n("-500"))).isEqualByComparingTo("0");
        assertThat(ReservationMath.availableToSpend(n("700"))).isEqualByComparingTo("700");
        // reserved + free = total always
        assertThat(n("1500").add(ReservationMath.free(n("1000"), n("1500")))).isEqualByComparingTo("1000");
    }

    @Test
    void rulesMatrix() {
        assertThat(FundRules.canSee(false, ME, FundScope.INDIVIDUAL, OTHER)).isFalse();
        assertThat(FundRules.canSee(false, ME, FundScope.INDIVIDUAL, ME)).isTrue();
        assertThat(FundRules.canSee(false, ME, FundScope.FAMILY, null)).isTrue();
        assertThat(FundRules.canSee(true, ADMIN, FundScope.INDIVIDUAL, OTHER)).isTrue();
        assertThat(FundRules.canManage(false, ME, FundScope.FAMILY, null)).isFalse();
        assertThat(FundRules.canManage(false, ME, FundScope.INDIVIDUAL, ME)).isTrue();
        assertThat(FundRules.canManage(false, ME, FundScope.INDIVIDUAL, OTHER)).isFalse();
        assertThat(FundRules.canMove(false, ME, FundScope.FAMILY, null, MovementType.CONTRIBUTION)).isTrue();
        assertThat(FundRules.canMove(false, ME, FundScope.FAMILY, null, MovementType.WITHDRAWAL)).isFalse();
        assertThat(FundRules.canMove(false, ME, FundScope.FAMILY, null, MovementType.UTILIZATION)).isFalse();
        assertThat(FundRules.canMove(false, ME, FundScope.INDIVIDUAL, ME, MovementType.UTILIZATION)).isTrue();
        assertThat(FundRules.canMove(false, ME, FundScope.INDIVIDUAL, OTHER, MovementType.CONTRIBUTION)).isFalse();
        assertThat(FundRules.canMove(true, ADMIN, FundScope.INDIVIDUAL, OTHER, MovementType.WITHDRAWAL)).isTrue();
    }
}
