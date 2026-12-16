package com.easyfinance.cards.entrypoint.rest.dto;

import java.math.BigDecimal;

public final class SimpleCardRequests {
    private SimpleCardRequests() {}
    public record ConfigurationRequest(BigDecimal creditLimit, int cutDay, int paymentDay) {}
}
