package com.easyfinance.income.application.query;

/** Which date an income is grouped by: ASSIGNED = financial period (explicit assignment, otherwise by date); RECEIVED = received date only. */
public enum IncomeBasis {
    ASSIGNED, RECEIVED
}
