package com.easyfinance.catalogs.application.response;

import java.time.Instant;

public record CategoryResponse(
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
    public CategoryResponse(Long id, Long accountId, String name, String description, String type, String status, Instant createdAt, Instant updatedAt) {
        this(id, accountId, null, null, 0, name, name, description, type, status, createdAt, updatedAt);
    }
}
