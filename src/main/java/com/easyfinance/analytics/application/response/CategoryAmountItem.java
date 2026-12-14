package com.easyfinance.analytics.application.response;

import java.math.BigDecimal;

public record CategoryAmountItem(
        Long categoryId,
        String categoryName,
        BigDecimal amount,
        Long count,
        String aggregationLevel
) {
    public CategoryAmountItem(Long categoryId, String categoryName, BigDecimal amount, Long count) {
        this(categoryId, categoryName, amount, count, "LEAF");
    }
}
