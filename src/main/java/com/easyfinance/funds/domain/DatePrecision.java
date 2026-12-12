package com.easyfinance.funds.domain;

/** Precision of the target date: EXACT day, MONTH (stored as the first day of the month, the due date is somewhere in it) or NONE. */
public enum DatePrecision {
    EXACT, MONTH, NONE
}
