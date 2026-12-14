package com.easyfinance.catalogs.entrypoint.rest.dto;

import java.time.Instant;

public record CategoryResponseDto(
        Long id,
        Long accountId,
        Long parentCategoryId,
        String parentCategoryName,
        int depth,
        String path,
        String name,
        String description,
        String type,
        String status,
        Instant createdAt,
        Instant updatedAt
) {
}
