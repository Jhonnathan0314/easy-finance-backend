package com.easyfinance.imports.application.port.out;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Lecturas de solo lectura sobre datos de otros módulos para detectar posibles duplicados y listar catálogos. No escribe nada. */
public interface ImportLookupPort {

    record IncomeKey(LocalDate date, BigDecimal amount, String description, Long categoryId) {
    }

    record ExpenseKey(LocalDate date, BigDecimal amount, String description, Long categoryId, Long paymentMethodId) {
    }

    record DebtKey(String name, BigDecimal amount, LocalDate startDate) {
    }

    record FinancialAccountView(Long id, String name, String kind, String status) {
    }

    /** Ingresos ACTIVE de la cuenta con fecha en el rango. */
    List<IncomeKey> activeIncomes(Long accountId, LocalDate from, LocalDate to);

    List<ExpenseKey> activeExpenses(Long accountId, LocalDate from, LocalDate to);

    /** Deudas no canceladas de la cuenta. */
    List<DebtKey> nonCancelledDebts(Long accountId);

    /** Cuentas financieras ACTIVE de tipo líquido (efectivo, banco, billetera). */
    List<FinancialAccountView> activeLiquidFinancialAccounts(Long accountId);
}
