package com.easyfinance.imports.application.validation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record IncomeImportParsedRow(
        Integer rowNumber,
        LocalDate incomeDate,
        String description,
        String categoryName,
        String participantLabel,
        BigDecimal amount,
        String status,
        List<String> errors,
        Integer periodYear,
        Integer periodMonth
) {
    public IncomeImportParsedRow(Integer rowNumber, LocalDate incomeDate, String description, String categoryName, String participantLabel, BigDecimal amount, List<String> errors) { this(rowNumber,incomeDate,description,categoryName,participantLabel,amount,null,errors,null,null); }
    public IncomeImportParsedRow(Integer rowNumber, LocalDate incomeDate, String description, String categoryName, String participantLabel, BigDecimal amount, String status, List<String> errors) { this(rowNumber,incomeDate,description,categoryName,participantLabel,amount,status,errors,null,null); }
    public IncomeImportParsedRow {
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

    public boolean valid() {
        return errors.isEmpty();
    }
}
