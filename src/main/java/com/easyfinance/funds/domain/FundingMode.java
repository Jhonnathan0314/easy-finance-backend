package com.easyfinance.funds.domain;

/** VIRTUAL: only a reserve (no money moves). TRANSFERRED: the contribution references an existing ASSET_TRANSFER that moved the money to the held financial account. */
public enum FundingMode {
    VIRTUAL, TRANSFERRED
}
