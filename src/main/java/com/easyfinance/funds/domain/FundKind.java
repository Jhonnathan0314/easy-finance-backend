package com.easyfinance.funds.domain;

/** FUTURE_EXPENSE (one-off expected expense), RECURRING (periodic due date with an expected amount: SOAT, taxes...), CONTINGENCY (unexpected). */
public enum FundKind {
    FUTURE_EXPENSE, RECURRING, CONTINGENCY
}
