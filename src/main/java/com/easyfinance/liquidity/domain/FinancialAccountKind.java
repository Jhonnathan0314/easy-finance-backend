package com.easyfinance.liquidity.domain;

/** Kind of a financial account. CASH / BANK_ACCOUNT / DIGITAL_WALLET are LIQUID (money you have); CREDIT_CARD is a LIABILITY (money you owe). */
public enum FinancialAccountKind {
    CASH, BANK_ACCOUNT, DIGITAL_WALLET, CREDIT_CARD;

    public boolean isLiquid() {
        return this != CREDIT_CARD;
    }

    public String accountClass() {
        return isLiquid() ? "LIQUID" : "LIABILITY";
    }
}
