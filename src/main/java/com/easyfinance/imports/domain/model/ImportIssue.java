package com.easyfinance.imports.domain.model;

/** Error de una fila: columna (puede ser nula para errores de fila completa), código estable y mensaje en español. */
public record ImportIssue(String column, String code, String message) {
}
