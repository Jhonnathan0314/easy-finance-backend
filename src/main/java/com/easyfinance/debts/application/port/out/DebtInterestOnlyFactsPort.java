package com.easyfinance.debts.application.port.out;

import com.easyfinance.debts.application.response.DebtInterestOnlyFacts;

import java.util.Collection;
import java.util.Map;

/** Grouped (batch) read of interest and capital totals for INTEREST_ONLY debts: one query per list, no N+1. */
public interface DebtInterestOnlyFactsPort {

    Map<Long, DebtInterestOnlyFacts> findByDebtIds(Long accountId, Collection<Long> debtIds);
}
