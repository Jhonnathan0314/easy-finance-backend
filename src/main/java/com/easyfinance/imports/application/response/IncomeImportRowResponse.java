package com.easyfinance.imports.application.response;

import java.util.List;
import java.math.BigDecimal;
import java.time.LocalDate;

public record IncomeImportRowResponse(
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
    public IncomeImportRowResponse(Integer rowNumber, LocalDate incomeDate, String description, String categoryName, Long categoryId, String participantLabel, Long participantId, BigDecimal amount, boolean valid, Long createdIncomeId, List<String> errors) {
        this(rowNumber, incomeDate, description, categoryName, categoryId, participantLabel, participantId, amount, valid, createdIncomeId, errors, null, null);
    }
}
