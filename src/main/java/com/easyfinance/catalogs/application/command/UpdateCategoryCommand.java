package com.easyfinance.catalogs.application.command;

import com.easyfinance.catalogs.domain.model.CategoryType;

public record UpdateCategoryCommand(
        Long accountId,
        Long categoryId,
        Long parentCategoryId,
        boolean parentCategorySpecified,
        String name,
        String description,
        CategoryType type
) {
    public UpdateCategoryCommand(Long accountId, Long categoryId, String name, String description, CategoryType type) {
        this(accountId, categoryId, null, false, name, description, type);
    }

    public UpdateCategoryCommand(Long accountId, Long categoryId, Long parentCategoryId, String name, String description, CategoryType type) {
        this(accountId, categoryId, parentCategoryId, true, name, description, type);
    }
}
