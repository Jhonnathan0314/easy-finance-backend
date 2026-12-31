package com.easyfinance.automation.application;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Salida hacia el MCP (cola de pendientes ya existente). Nunca reintenta: un resultado incierto se informa tal cual. */
public interface McpReviewPort {

    Snapshot fetch(long accountId);

    Resolution resolve(long accountId, String messageId, String action, String description, String category, boolean remember, String actor);

    record Item(String messageId, String kind, LocalDate date, BigDecimal amount, String description, String suggestedCategory,
                List<String> allowedCategories, Long participantId, Long paymentMethodId, Long financialAccountId, String reason, boolean canRegister) {
    }

    /** DISABLED: automatización apagada, sin configurar o de otra cuenta. UNAVAILABLE: no se pudo consultar. */
    record Snapshot(Status status, boolean writeAuthorized, boolean halted, List<Item> items) {
        public enum Status { ACTIVE, DISABLED, UNAVAILABLE }

        public static Snapshot of(Status status) {
            return new Snapshot(status, false, false, List.of());
        }
    }

    /** UNAVAILABLE: la solicitud no llegó a enviarse. UNCERTAIN: se envió y no se pudo verificar el resultado. */
    record Resolution(Kind kind, String state, String reason) {
        public enum Kind { DONE, NOT_FOUND, IN_PROGRESS, REJECTED, UNAVAILABLE, UNCERTAIN }
    }
}
