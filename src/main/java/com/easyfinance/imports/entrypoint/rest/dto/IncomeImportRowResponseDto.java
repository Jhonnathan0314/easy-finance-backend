package com.easyfinance.imports.entrypoint.rest.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record IncomeImportRowResponseDto(
        Integer rowNumber,
        LocalDate incomeDate,
        String description,
        String categoryName,
        Long categoryId,
        String participantLabel,
        Long participantId,
        BigDecimal amount,
        boolean valid,
        Long createdIncomeId,
        List<String> errors,
        Integer periodYear,
        Integer periodMonth
) {
    public IncomeImportRowResponseDto(Integer rowNumber, LocalDate incomeDate, String description, String categoryName, Long categoryId, String participantLabel, Long participantId, BigDecimal amount, boolean valid, Long createdIncomeId, List<String> errors) {
        this(rowNumber, incomeDate, description, categoryName, categoryId, participantLabel, participantId, amount, valid, createdIncomeId, errors, null, null);
    }
}
