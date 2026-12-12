package com.easyfinance.funds.domain;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reserved money of the ACTIVE funds, counting every fund ONCE (a fund is imputed either to the total liquidity or to ONE owner, never both: no double discount of family and
 * individual reserves) and respecting privacy: for a viewer that is neither ADMIN nor the owner, the individual funds of OTHERS are only added to
 * {@code individualOthersAggregate} (no name, no fund, no per-account detail). Pure.
 */
public final class ReservationMath {

    private ReservationMath() {
    }

    public record Fund(long id, FundScope scope, Long owner, Long heldFinancialAccountId, BigDecimal balance) {
    }

    public record Viewer(long participantId, boolean admin) {
    }

    /**
     * reserved = family + individualVisible + (individualOthersAggregate when not null). heldByAccount only counts funds the viewer may see, so the account lines can never be
     * used to deduce an individual fund of someone else. Funds with a held financial account are NOT also a virtual reserve: they appear once in the total and once in heldByAccount.
     */
    public record Reservation(BigDecimal reserved, BigDecimal family, BigDecimal individualVisible, BigDecimal individualOthersAggregate, Map<Long, BigDecimal> heldByAccount) {
    }

    /** focusOwner null: household view (every fund). focusOwner = T: individual view of T (only T's individual funds; the viewer must already be allowed to see T's). */
    public static Reservation reserve(List<Fund> activeFunds, Viewer viewer, Long focusOwner) {
        BigDecimal family = BigDecimal.ZERO;
        BigDecimal visible = BigDecimal.ZERO;
        BigDecimal others = BigDecimal.ZERO;
        Map<Long, BigDecimal> held = new LinkedHashMap<>();
        for (Fund f : activeFunds) {
            if (focusOwner != null && (f.scope() != FundScope.INDIVIDUAL || !focusOwner.equals(f.owner()))) {
                continue;
            }
            boolean mayDetail = FundRules.canSee(viewer.admin(), viewer.participantId(), f.scope(), f.owner());
            if (f.scope() == FundScope.FAMILY) {
                family = family.add(f.balance());
            } else if (mayDetail) {
                visible = visible.add(f.balance());
            } else {
                others = others.add(f.balance());
            }
            if (mayDetail && f.heldFinancialAccountId() != null) {
                held.merge(f.heldFinancialAccountId(), f.balance(), BigDecimal::add);
            }
        }
        boolean hasAggregate = !viewer.admin() && focusOwner == null;
        BigDecimal reserved = family.add(visible).add(others);
        return new Reservation(reserved, family, visible, hasAggregate ? others : null, held);
    }

    public static BigDecimal free(BigDecimal total, BigDecimal reserved) {
        return total.subtract(reserved);
    }

    /** Never negative: money that can be spent without touching a reserve. */
    public static BigDecimal availableToSpend(BigDecimal free) {
        return free.signum() > 0 ? free : BigDecimal.ZERO;
    }
}
