package com.easyfinance.imports.domain.model;

/** Advertencia de una fila válida (p. ej. POSSIBLE_DUPLICATE). Nunca bloquea por sí sola. */
public record ImportWarning(String code, String message) {
    public static final String POSSIBLE_DUPLICATE = "POSSIBLE_DUPLICATE";
}
