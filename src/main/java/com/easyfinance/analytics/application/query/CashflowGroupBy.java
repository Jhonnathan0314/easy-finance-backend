package com.easyfinance.analytics.application.query;

public enum CashflowGroupBy {
    DAY,
    WEEK,
    MONTH,
    /** EF-07: financial cycles (label = month of closing); see CashflowQuery.periodType. Not supported by debt analytics. */
    CYCLE
}
