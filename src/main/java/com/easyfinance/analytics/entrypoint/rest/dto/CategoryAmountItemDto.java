package com.easyfinance.analytics.entrypoint.rest.dto;

import java.math.BigDecimal;

public record CategoryAmountItemDto(
        Long categoryId,
        String categoryName,
        BigDecimal amount,
        Long count,
        String aggregationLevel
) {
    public CategoryAmountItemDto(Long categoryId, String categoryName, BigDecimal amount, Long count) {
        this(categoryId, categoryName, amount, count, "LEAF");
    }
}
