package com.easyfinance.periods.application.port.out;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public interface PeriodConfigRepositoryPort {

    record StoredConfig(Long id, Long accountId, int cycleStartDay, int effectiveYear, int effectiveMonth, Instant createdAt) {
    }

    /** Validities of the account, ascending by (effective_year, effective_month). */
    List<StoredConfig> findByAccount(Long accountId);

    /** Serialises concurrent configuration writes of one account (row lock on the account). */
    void lockAccount(Long accountId);

    StoredConfig insert(Long accountId, int cycleStartDay, int effectiveYear, int effectiveMonth, Long createdBy);

    void delete(Long accountId, Long configId);

    /** A budget that an applied COR-04B adaptation moved, with the range it has now. */
    record AdaptedBudget(int year, int month, String periodType, LocalDate periodStart, LocalDate periodEnd) {
    }

    /** Budgets still existing that appear in any applied adaptation of the account (empty when the account never applied one). */
    default List<AdaptedBudget> findAdaptedBudgets(Long accountId) {
        return List.of();
    }
}
