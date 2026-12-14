package com.easyfinance.catalogs.entrypoint.rest.dto;

import com.fasterxml.jackson.annotation.JsonSetter;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class UpdateCategoryRequest {
    private Long parentCategoryId;
    private boolean parentCategoryIdSpecified;
    @NotBlank @Size(max = 120) private String name;
    @Size(max = 500) private String description;
    private CategoryTypeDto type;

    public UpdateCategoryRequest() {
    }

    @JsonSetter("parentCategoryId")
    public void setParentCategoryId(Long parentCategoryId) {
        this.parentCategoryIdSpecified = true;
        this.parentCategoryId = parentCategoryId;
    }

    public Long parentCategoryId() { return parentCategoryId; }
    public boolean parentCategoryIdSpecified() { return parentCategoryIdSpecified; }
    public String name() { return name; }
    public String description() { return description; }
    public CategoryTypeDto type() { return type; }
}
