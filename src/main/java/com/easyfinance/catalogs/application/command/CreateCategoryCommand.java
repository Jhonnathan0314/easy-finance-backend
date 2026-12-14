package com.easyfinance.catalogs.application.command;

import com.easyfinance.catalogs.domain.model.CategoryType;

public record CreateCategoryCommand(
        Long accountId,
        Long parentCategoryId,
        String name,
        String description,
        CategoryType type
) {
    public CreateCategoryCommand(Long accountId, String name, String description, CategoryType type) {
        this(accountId, null, name, description, type);
    }
}
