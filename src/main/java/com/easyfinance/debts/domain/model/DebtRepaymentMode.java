package com.easyfinance.debts.domain.model;

/** How a debt is repaid. STANDARD is the historical behaviour; INTEREST_ONLY has no term nor instalments. */
public enum DebtRepaymentMode {
    STANDARD,
    INTEREST_ONLY
}
