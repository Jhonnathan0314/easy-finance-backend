package com.easyfinance.expenses.entrypoint.rest.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record CreditCardClosingResultResponseDto(
        Long paymentMethodId,
        LocalDate from,
        LocalDate to,
        BigDecimal totalAmount,
        long updatedCount,
        String targetState,
        List<String> warnings
) {
    public CreditCardClosingResultResponseDto(Long paymentMethodId, LocalDate from, LocalDate to, BigDecimal totalAmount, long updatedCount, String targetState) {
        this(paymentMethodId, from, to, totalAmount, updatedCount, targetState, List.of());
    }

    public CreditCardClosingResultResponseDto(Long paymentMethodId, LocalDate from, LocalDate to, BigDecimal totalAmount, long updatedCount) {
        this(paymentMethodId, from, to, totalAmount, updatedCount, "PAID", List.of());
    }
}
