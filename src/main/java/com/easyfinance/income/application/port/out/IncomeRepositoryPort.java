package com.easyfinance.income.application.port.out;

import com.easyfinance.income.application.query.ListIncomesQuery;
import com.easyfinance.income.application.response.PageResponse;
import com.easyfinance.income.domain.model.Income;

import java.util.Optional;

public interface IncomeRepositoryPort {
    Income save(Income income);

    Optional<Income> findByAccountIdAndId(Long accountId, Long incomeId);

    PageResponse<Income> findAll(ListIncomesQuery query);

    /** One query for many incomes of the account (ids of other accounts are simply absent). */
    java.util.List<Income> findAllByAccountIdAndIdIn(Long accountId, java.util.Collection<Long> ids);

    /** Persists the given incomes (all must belong to the account) in one batch. */
    java.util.List<Income> saveAll(Long accountId, java.util.List<Income> incomes);
}
