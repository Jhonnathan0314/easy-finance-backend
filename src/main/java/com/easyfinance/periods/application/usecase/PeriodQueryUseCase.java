package com.easyfinance.periods.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.periods.application.command.PeriodCommands.ListPeriods;
import com.easyfinance.periods.application.command.PeriodCommands.ResolvePeriod;
import com.easyfinance.periods.application.port.in.PeriodPorts.PeriodQueryPort;
import com.easyfinance.periods.application.response.PeriodResponses.PeriodView;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.application.service.PeriodViews;
import com.easyfinance.periods.domain.PeriodConfigRules;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.util.List;

/** Read-only period resolution (label to range and date to label) and listing. The default mode of these endpoints is the account's operative FINANCIAL_CYCLE. */
@Service
public class PeriodQueryUseCase implements PeriodQueryPort {

    static final int DEFAULT_COUNT = 12;
    static final int MAX_COUNT = 60;

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService authorization;
    private final PeriodResolutionService periods;

    public PeriodQueryUseCase(CurrentUserProvider currentUserProvider, AccountAuthorizationService authorization, PeriodResolutionService periods) {
        this.currentUserProvider = currentUserProvider;
        this.authorization = authorization;
        this.periods = periods;
    }

    @Override
    @Transactional(readOnly = true)
    public PeriodView resolve(ResolvePeriod q) {
        authorization.requireActiveMember(q.accountId(), user().participantId());
        boolean byLabel = q.year() != null || q.month() != null;
        if (byLabel == (q.date() != null)) {
            throw new BusinessRuleViolationException("PERIOD_QUERY_INVALID", "Provide either year and month, or date.");
        }
        PeriodResolver resolver = periods.resolver(q.accountId(), mode(q.periodType()), q.cycleStartDay());
        if (q.date() != null) {
            return PeriodViews.view(resolver.resolveDate(q.date()));
        }
        return PeriodViews.view(resolver.resolve(PeriodConfigRules.requireLabel(q.year(), q.month(), "PERIOD_QUERY_INVALID")));
    }

    @Override
    @Transactional(readOnly = true)
    public List<PeriodView> list(ListPeriods q) {
        authorization.requireActiveMember(q.accountId(), user().participantId());
        int count = q.count() == null ? DEFAULT_COUNT : q.count();
        if (count < 1 || count > MAX_COUNT) {
            throw new BusinessRuleViolationException("PERIOD_QUERY_INVALID", "count must be between 1 and " + MAX_COUNT + ".");
        }
        if ((q.endYear() == null) != (q.endMonth() == null)) {
            throw new BusinessRuleViolationException("PERIOD_QUERY_INVALID", "endYear and endMonth go together.");
        }
        PeriodResolver resolver = periods.resolver(q.accountId(), mode(q.periodType()), q.cycleStartDay());
        YearMonth last = q.endYear() == null
                ? resolver.labelOf(periods.businessDate()).minusMonths(1)   // the most recent CLOSED period
                : PeriodConfigRules.requireLabel(q.endYear(), q.endMonth(), "PERIOD_QUERY_INVALID");
        YearMonth first = last.minusMonths(count - 1L);
        PeriodConfigRules.requireLabel(first.getYear(), first.getMonthValue(), "PERIOD_QUERY_INVALID");
        PeriodConfigRules.requireLabel(last.getYear(), last.getMonthValue(), "PERIOD_QUERY_INVALID");
        return resolver.range(first, last).stream().map(PeriodViews::view).toList();
    }

    private static PeriodType mode(PeriodType requested) {
        return requested == null ? PeriodType.FINANCIAL_CYCLE : requested;
    }

    private CurrentUser user() {
        return currentUserProvider.currentUser().filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }
}
