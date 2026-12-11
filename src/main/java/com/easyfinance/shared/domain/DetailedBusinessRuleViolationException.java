package com.easyfinance.shared.domain;

import java.util.List;

/** Business rule violation (HTTP 422) that also lists the individual findings; rendered in the {@code details} of the standard error body. */
public class DetailedBusinessRuleViolationException extends BusinessRuleViolationException {

    public record Detail(String field, String message) {
    }

    private final List<Detail> details;

    public DetailedBusinessRuleViolationException(String code, String message, List<Detail> details) {
        super(code, message);
        this.details = List.copyOf(details);
    }

    public List<Detail> details() {
        return details;
    }
}
