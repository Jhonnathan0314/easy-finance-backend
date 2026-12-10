package com.easyfinance.debts.application.response;

/** {@code replayed} is true when an idempotent retry returned the already existing movement (HTTP 200 instead of 201). */
public record RegisterCapitalMovementResponse(DebtCapitalMovementResponse movement, DebtResponse debt, boolean replayed) {
    public RegisterCapitalMovementResponse(DebtCapitalMovementResponse movement, DebtResponse debt) {
        this(movement, debt, false);
    }
}
