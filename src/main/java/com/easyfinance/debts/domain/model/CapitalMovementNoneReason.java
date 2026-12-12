package com.easyfinance.debts.domain.model;

/** Why a capital movement has no cash effect (EF-09). ALREADY_RECORDED_ELSEWHERE points to the income where the loan was already recorded. */
public enum CapitalMovementNoneReason {
    ALREADY_RECORDED_ELSEWHERE,
    NON_CASH,
    HISTORICAL_PRE_REGISTRATION
}
