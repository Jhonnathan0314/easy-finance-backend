package com.easyfinance.periods.application.service;

import com.easyfinance.periods.application.port.out.PeriodConfigRepositoryPort;
import com.easyfinance.periods.application.port.out.PeriodConfigRepositoryPort.StoredConfig;
import com.easyfinance.periods.domain.CycleConfig;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.shared.application.BusinessClock;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

/**
 * Entry point of the other modules (budgets, analytics, incomes, exports) to resolve periods. It performs NO authorization: the caller has
 * already verified that the user is an active member of the account.
 */
@Service
public class PeriodResolutionService {

    private final PeriodConfigRepositoryPort repository;
    private final BusinessClock clock;

    public PeriodResolutionService(PeriodConfigRepositoryPort repository, BusinessClock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    public LocalDate businessDate() {
        return clock.today();
    }

    public List<StoredConfig> storedConfigs(Long accountId) {
        return repository.findByAccount(accountId);
    }

    public static List<CycleConfig> toConfigs(List<StoredConfig> stored) {
        return stored.stream().map(s -> new CycleConfig(YearMonth.of(s.effectiveYear(), s.effectiveMonth()), s.cycleStartDay())).toList();
    }

    /** The account's operative resolver (every stored validity, including a pending one). */
    public PeriodResolver operative(Long accountId) {
        return PeriodResolver.operative(toConfigs(repository.findByAccount(accountId)));
    }

    /** Resolver of a query mode. {@code type == null} means CALENDAR_MONTH (the historical default). cycleStartDay is only valid (and required) for RETROSPECTIVE_CYCLE. */
    public PeriodResolver resolver(Long accountId, PeriodType type, Integer cycleStartDay) {
        PeriodType effective = type == null ? PeriodType.CALENDAR_MONTH : type;
        if (effective == PeriodType.RETROSPECTIVE_CYCLE) {
            if (cycleStartDay == null) {
                throw new BusinessRuleViolationException("PERIOD_CYCLE_START_DAY_REQUIRED", "cycleStartDay is required for RETROSPECTIVE_CYCLE.");
            }
            return PeriodResolver.retrospective(cycleStartDay);
        }
        if (cycleStartDay != null) {
            throw new BusinessRuleViolationException("PERIOD_CYCLE_START_DAY_NOT_ALLOWED", "cycleStartDay is only allowed with RETROSPECTIVE_CYCLE.");
        }
        return effective == PeriodType.FINANCIAL_CYCLE ? operative(accountId) : PeriodResolver.calendar();
    }

    public ResolvedPeriod resolve(Long accountId, PeriodType type, Integer cycleStartDay, YearMonth label) {
        return resolver(accountId, type, cycleStartDay).resolve(label);
    }
}
