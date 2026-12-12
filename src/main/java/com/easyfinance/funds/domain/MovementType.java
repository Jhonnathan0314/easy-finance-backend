package com.easyfinance.funds.domain;

public enum MovementType {
    OPENING_BALANCE, CONTRIBUTION, WITHDRAWAL, UTILIZATION;

    /** True when the movement increases the balance of the fund. */
    public boolean inflow() {
        return this == OPENING_BALANCE || this == CONTRIBUTION;
    }
}
