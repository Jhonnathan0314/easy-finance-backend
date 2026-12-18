package com.easyfinance.imports.entrypoint.rest.dto;

public record ConfirmImportRequest(Boolean acceptPossibleDuplicates, Boolean omitInvalidRows) {
}
