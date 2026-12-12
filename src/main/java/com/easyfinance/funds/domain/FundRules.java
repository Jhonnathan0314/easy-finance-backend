package com.easyfinance.funds.domain;

/**
 * Permission matrix (R10), pure. ADMIN = ACCOUNT_ADMIN. MEMBER = ACCOUNT_MEMBER (the participant id is compared with the fund owner).
 * Visibility: family funds are visible to every active member; individual funds only to ADMIN and their owner.
 */
public final class FundRules {

    private FundRules() {
    }

    public static boolean canSee(boolean admin, long me, FundScope scope, Long owner) {
        return admin || scope == FundScope.FAMILY || (owner != null && owner == me);
    }

    /** Create / edit / close / reopen / archive / renew a fund: ADMIN any; MEMBER only its own INDIVIDUAL funds. */
    public static boolean canManage(boolean admin, long me, FundScope scope, Long owner) {
        return admin || (scope == FundScope.INDIVIDUAL && owner != null && owner == me);
    }

    /** Register or cancel movements: ADMIN any; MEMBER everything in its own INDIVIDUAL funds, and only CONTRIBUTIONS in FAMILY funds. */
    public static boolean canMove(boolean admin, long me, FundScope scope, Long owner, MovementType type) {
        if (admin) {
            return true;
        }
        if (scope == FundScope.INDIVIDUAL) {
            return owner != null && owner == me;
        }
        return type == MovementType.CONTRIBUTION;
    }
}
