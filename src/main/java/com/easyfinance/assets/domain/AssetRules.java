package com.easyfinance.assets.domain;

import java.math.BigDecimal;
import java.util.Set;

/** Static rules of EF-12 assets: allowed values and who may manage an asset. */
public final class AssetRules {

    public static final Set<String> PRECISIONS = Set.of("EXACT", "MONTH", "UNKNOWN");
    public static final Set<String> METHODS = Set.of("PURCHASE_COST", "APPRAISAL", "COMMERCIAL_ESTIMATE", "CADASTRAL", "MARKET_REFERENCE", "USER_DECLARED");
    public static final Set<String> TREATMENTS = Set.of("ACQUISITION", "IMPROVEMENT", "MAINTENANCE");
    public static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999999");

    private AssetRules() {
    }

    /** ADMIN manages every asset; a MEMBER only the INDIVIDUAL assets it owns. */
    public static boolean canManage(boolean admin, long participantId, AssetScope scope, Long owner) {
        return admin || (scope == AssetScope.INDIVIDUAL && owner != null && owner == participantId);
    }

    public static boolean reclassifies(String treatment) {
        return "ACQUISITION".equals(treatment) || "IMPROVEMENT".equals(treatment);
    }
}
