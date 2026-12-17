package com.easyfinance.imports.domain.model;

import java.util.Arrays;
import java.util.Optional;

/**
 * Tipos de importación soportados. {@code path} es el segmento de ruta del contrato REST
 * ({@code /api/v1/accounts/{accountId}/imports/{path}/...}) y {@code configKey} el nombre de la sección de configuración
 * bajo {@code easy-finance.imports.*} (se conservan los nombres históricos).
 */
public enum ImportType {
    EXPENSES("expenses", "expenses", false, 1500),
    INCOMES("incomes", "incomes", false, 1000),
    DEBTS("debts", "debts", false, 1000),
    BUDGETS("budgets/annual", "budgets-annual", true, 1000),
    CATEGORIES("categories", "categories", true, 1000),
    PAYMENT_METHODS("payment-methods", "payment-methods", true, 1000);

    private final String path;
    private final String configKey;
    private final boolean adminOnly;
    private final int defaultMaxRows;

    ImportType(String path, String configKey, boolean adminOnly, int defaultMaxRows) {
        this.path = path;
        this.configKey = configKey;
        this.adminOnly = adminOnly;
        this.defaultMaxRows = defaultMaxRows;
    }

    public String path() {
        return path;
    }

    public String configKey() {
        return configKey;
    }

    /** Categorías, medios de pago y presupuestos los gestiona un administrador; el resto, cualquier miembro activo. */
    public boolean adminOnly() {
        return adminOnly;
    }

    public int defaultMaxRows() {
        return defaultMaxRows;
    }

    public static Optional<ImportType> fromPath(String path) {
        return Arrays.stream(values()).filter(type -> type.path.equals(path)).findFirst();
    }
}
