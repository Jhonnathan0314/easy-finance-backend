package com.easyfinance.imports.application.support;

import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.DomainException;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.function.Supplier;

/** Ejecuta la creación de una fila y, si el dominio la rechaza, aborta TODO el confirm indicando la fila (la transacción se revierte). */
public final class RowExecution {

    private RowExecution() {
    }

    public static <T> T run(int rowNumber, Supplier<T> action) {
        try {
            return action.get();
        } catch (DomainException ex) {
            throw new BusinessRuleViolationException("IMPORT_CONFIRMATION_FAILED",
                    "Fila " + rowNumber + ": el registro fue rechazado (" + ex.code() + ": " + ex.getMessage() + "). No se guardó nada de este lote.", ex);
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessRuleViolationException("IMPORT_CONFIRMATION_FAILED",
                    "Fila " + rowNumber + ": el registro viola una restricción de datos (posible duplicado). No se guardó nada de este lote.", ex);
        }
    }

    public static void run(int rowNumber, Runnable action) {
        run(rowNumber, () -> {
            action.run();
            return null;
        });
    }
}
