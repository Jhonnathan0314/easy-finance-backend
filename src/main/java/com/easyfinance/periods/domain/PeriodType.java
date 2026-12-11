package com.easyfinance.periods.domain;

/**
 * Never mixed: CALENDAR_MONTH is the historical default; FINANCIAL_CYCLE is the account's operative configuration (validities, transitions);
 * RETROSPECTIVE_CYCLE is a read-only query with a uniform start day over any historical range (it never consults validities).
 */
public enum PeriodType {
    CALENDAR_MONTH,
    FINANCIAL_CYCLE,
    RETROSPECTIVE_CYCLE
}
