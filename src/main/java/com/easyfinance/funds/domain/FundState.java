package com.easyfinance.funds.domain;

/** ACTIVE funds accept movements and count as reserved; CLOSED funds keep their movements and balance but reserve nothing and can be reopened / renewed; ARCHIVED is final. */
public enum FundState {
    ACTIVE, CLOSED, ARCHIVED
}
