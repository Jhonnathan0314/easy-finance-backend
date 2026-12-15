package com.easyfinance.budgets.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.budgets.application.port.in.BudgetCycleAdaptationPort;
import com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort;
import com.easyfinance.budgets.application.port.out.BudgetImpactRepositoryPort;
import com.easyfinance.budgets.application.port.out.BudgetRepositoryPort;
import com.easyfinance.budgets.application.port.out.SubBudgetRepositoryPort;
import com.easyfinance.budgets.application.response.CycleAdaptationProposalResponse;
import com.easyfinance.budgets.application.response.CycleAdaptationProposalResponse.Conflict;
import com.easyfinance.budgets.application.response.CycleAdaptationProposalResponse.Item;
import com.easyfinance.budgets.domain.model.Budget;
import com.easyfinance.budgets.domain.model.BudgetImpactStatus;
import com.easyfinance.budgets.domain.model.SubBudget;
import com.easyfinance.budgets.domain.model.SubBudgetSourceType;
import com.easyfinance.budgets.domain.model.SubBudgetStatus;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.CycleConfig;
import com.easyfinance.periods.domain.PeriodConfigRules;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Read-only proposal of what an explicit adaptation of the existing budgets to a validity would do (A.3). It writes NOTHING: no budget, no
 * validity, no audit event. Resolver used: the stored validities earlier than the proposed one plus the proposed one.
 */
@Service
public class BudgetCycleAdaptationUseCase implements BudgetCycleAdaptationPort {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService authorization;
    private final BudgetRepositoryPort budgetRepository;
    private final SubBudgetRepositoryPort subBudgetRepository;
    private final BudgetImpactRepositoryPort impactRepository;
    private final BudgetExpenseExecutionQueryPort executionQuery;
    private final PeriodResolutionService periodResolution;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.easyfinance.periods.application.service.PeriodModelGuard modelGuard;

    public BudgetCycleAdaptationUseCase(CurrentUserProvider currentUserProvider, AccountAuthorizationService authorization,
                                        BudgetRepositoryPort budgetRepository, SubBudgetRepositoryPort subBudgetRepository,
                                        BudgetImpactRepositoryPort impactRepository, BudgetExpenseExecutionQueryPort executionQuery,
                                        PeriodResolutionService periodResolution) {
        this.currentUserProvider = currentUserProvider;
        this.authorization = authorization;
        this.budgetRepository = budgetRepository;
        this.subBudgetRepository = subBudgetRepository;
        this.impactRepository = impactRepository;
        this.executionQuery = executionQuery;
        this.periodResolution = periodResolution;
    }

    @Override
    @Transactional(readOnly = true)
    public CycleAdaptationProposalResponse propose(Long accountId, Integer cycleStartDay, Integer effectiveYear, Integer effectiveMonth) {
        if (modelGuard != null) modelGuard.requireLegacyEntrypoint();
        CurrentUser user = currentUserProvider.currentUser().filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
        authorization.requireActiveMember(accountId, user.participantId());
        if (cycleStartDay == null) {
            CycleConfig.requireDay(0);
        }
        int day = CycleConfig.requireDay(cycleStartDay);
        YearMonth effective = PeriodConfigRules.requireLabel(effectiveYear, effectiveMonth, "PERIOD_CONFIG_INVALID_PERIOD");

        List<CycleConfig> configs = new ArrayList<>(PeriodResolutionService.toConfigs(periodResolution.storedConfigs(accountId)).stream()
                .filter(c -> c.effective().isBefore(effective)).toList());
        configs.add(new CycleConfig(effective, day));
        PeriodResolver resolver = PeriodResolver.operative(configs);

        YearMonth firstLabel = effective.minusMonths(1); // the transition cycle L*-1 is affected too
        List<Budget> budgets = budgetRepository.findFromLabel(accountId, firstLabel.getYear(), firstLabel.getMonthValue());
        List<Item> items = new ArrayList<>();
        for (Budget budget : budgets) {
            ResolvedPeriod proposed = resolver.resolve(budget.label());
            List<SubBudget> active = subBudgetRepository.findByAccountIdAndBudgetId(accountId, budget.id()).stream()
                    .filter(sb -> sb.status() == SubBudgetStatus.ACTIVE).toList();
            boolean hasManual = active.stream().anyMatch(sb -> sb.sourceType() == SubBudgetSourceType.MANUAL);
            BigDecimal planned = active.stream().map(sb -> sb.plannedAmount().amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
            boolean executed = hasExecution(accountId, budget, active);
            boolean same = proposed.sameRange(budget.periodStart(), budget.periodEnd());
            String action;
            if (same) {
                action = "NO_CHANGE";
            } else if (budget.label().equals(firstLabel) && !firstLabel.equals(effective)) {
                action = "TRANSITION_SHORT_MANUAL";
            } else if (!executed && !hasManual) {
                action = "REPLACE_EMPTY";
            } else {
                action = "REVIEW_WITH_PLAN";
            }
            items.add(new Item(budget.id(), budget.year(), budget.month(), budget.status().name(), budget.periodType().name(), budget.periodStart(), budget.periodEnd(),
                    proposed.type().name(), proposed.start(), proposed.end(), proposed.transition(), executed, hasManual, planned, action, conflicts(accountId, proposed, firstLabel)));
        }
        return new CycleAdaptationProposalResponse(accountId, day, effective.getYear(), effective.getMonthValue(), items);
    }

    /** Overlaps with budgets that the adaptation would NOT touch (label before the first affected one); the affected ones are replaced together. */
    private List<Conflict> conflicts(Long accountId, ResolvedPeriod proposed, YearMonth firstLabel) {
        return budgetRepository.findOverlapping(accountId, proposed.start(), proposed.end(), null).stream()
                .filter(other -> other.label().isBefore(firstLabel))
                .map(other -> new Conflict("BUDGET_PERIOD_OVERLAP", other.year(), other.month(), other.id()))
                .toList();
    }

    private boolean hasExecution(Long accountId, Budget budget, List<SubBudget> active) {
        List<Long> categoryIds = active.stream().filter(sb -> sb.sourceType() == SubBudgetSourceType.MANUAL).map(SubBudget::categoryId)
                .filter(Objects::nonNull).distinct().toList();
        boolean spent = !categoryIds.isEmpty() && executionQuery.sumManualExecutionByCategory(accountId, budget.periodStart(), budget.periodEnd(), categoryIds)
                .values().stream().anyMatch(v -> v.signum() > 0);
        boolean paidImpacts = impactRepository.findByAccountIdAndBudgetId(accountId, budget.id()).stream()
                .anyMatch(i -> i.status() != BudgetImpactStatus.CANCELLED && i.paidAmount().amount().signum() > 0);
        return spent || paidImpacts;
    }
}
