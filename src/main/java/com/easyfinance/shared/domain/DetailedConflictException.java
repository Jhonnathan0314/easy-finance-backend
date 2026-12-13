package com.easyfinance.shared.domain;

import com.easyfinance.shared.domain.DetailedBusinessRuleViolationException.Detail;

import java.util.List;

/** Conflict (HTTP 409) that also lists counts / ids of what it conflicts with; rendered in the {@code details} of the standard error body. */
public class DetailedConflictException extends ConflictException {

    private final List<Detail> details;

    public DetailedConflictException(String code, String message, List<Detail> details) {
        super(code, message);
        this.details = List.copyOf(details);
    }

    public List<Detail> details() {
        return details;
    }
}
