package com.easyfinance.budgets.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.application.service.AssignedParticipantValidator;
import com.easyfinance.budgets.application.command.ApplyDebtPaymentImpactCommand;
import com.easyfinance.budgets.application.command.ApplySubBudgetForwardCommand;
import com.easyfinance.budgets.application.command.CreateAnnualBudgetCommand;
import com.easyfinance.budgets.application.command.CreateAnnualSubBudgetBaseCommand;
import com.easyfinance.budgets.application.command.CreateDebtBudgetImpactsCommand;
import com.easyfinance.budgets.application.command.CreateManualDebtBudgetPlanCommand;
import com.easyfinance.budgets.application.command.CreateInterestOnlyBudgetPlanCommand;
import com.easyfinance.budgets.application.command.CreateSubBudgetCommand;
import com.easyfinance.budgets.application.command.DuplicateBudgetCommand;
import com.easyfinance.budgets.application.command.PreviewSubBudgetForwardCommand;
import com.easyfinance.budgets.application.command.SubBudgetForwardAction;
import com.easyfinance.budgets.application.command.UpdateSubBudgetCommand;
import com.easyfinance.budgets.application.command.UpsertBudgetCommand;
import com.easyfinance.budgets.application.port.in.BudgetDebtImpactPort;
import com.easyfinance.budgets.application.port.in.CreateAnnualBudgetPort;
import com.easyfinance.budgets.application.port.in.CreateSubBudgetPort;
import com.easyfinance.budgets.application.port.in.DeactivateSubBudgetPort;
import com.easyfinance.budgets.application.port.in.DuplicateBudgetPort;
import com.easyfinance.budgets.application.port.in.GetBudgetPort;
import com.easyfinance.budgets.application.port.in.ListBudgetsPort;
import com.easyfinance.budgets.application.port.in.SubBudgetForwardPort;
import com.easyfinance.budgets.application.port.in.UpdateSubBudgetPort;
import com.easyfinance.budgets.application.port.in.UpsertBudgetPort;
import com.easyfinance.budgets.application.port.out.BudgetImpactRepositoryPort;
import com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort;
import com.easyfinance.budgets.application.port.out.BudgetRepositoryPort;
import com.easyfinance.budgets.application.port.out.SubBudgetRepositoryPort;
import com.easyfinance.debts.application.port.out.DebtRepositoryPort;
import com.easyfinance.budgets.application.query.ListBudgetsQuery;
import com.easyfinance.budgets.application.response.BudgetDetailResponse;
import com.easyfinance.budgets.application.response.BudgetImpactResponse;
import com.easyfinance.budgets.application.response.BudgetResponse;
import com.easyfinance.budgets.application.response.AnnualBudgetResponse;
import com.easyfinance.budgets.application.response.PageResponse;
import com.easyfinance.budgets.application.response.SubBudgetForwardApplyResponse;
import com.easyfinance.budgets.application.response.SubBudgetForwardMonthPlan;
import com.easyfinance.budgets.application.response.SubBudgetForwardMonthResult;
import com.easyfinance.budgets.application.response.SubBudgetForwardMonthStatus;
import com.easyfinance.budgets.application.response.SubBudgetForwardPlanResponse;
import com.easyfinance.budgets.application.response.SubBudgetResponse;
import com.easyfinance.budgets.domain.model.Budget;
import com.easyfinance.budgets.domain.model.BudgetImpact;
import com.easyfinance.budgets.domain.model.BudgetStatus;
import com.easyfinance.budgets.domain.model.SubBudgetSourceType;
import com.easyfinance.budgets.domain.model.SubBudgetStatus;
import com.easyfinance.budgets.domain.model.SubBudget;
import com.easyfinance.catalogs.application.port.in.CatalogValidationPort;
import com.easyfinance.catalogs.application.validation.CategoryValidationView;
import com.easyfinance.catalogs.domain.model.CatalogStatus;
import com.easyfinance.catalogs.domain.model.CategoryType;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.Money;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class BudgetManagementUseCase implements
        UpsertBudgetPort,
        CreateAnnualBudgetPort,
        GetBudgetPort,
        ListBudgetsPort,
        CreateSubBudgetPort,
        UpdateSubBudgetPort,
        DeactivateSubBudgetPort,
        DuplicateBudgetPort,
        BudgetDebtImpactPort,
        SubBudgetForwardPort {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final AssignedParticipantValidator assignedParticipantValidator;
    private final CatalogValidationPort catalogValidationPort;
    private final BudgetRepositoryPort budgetRepository;
    private final SubBudgetRepositoryPort subBudgetRepository;
    private final BudgetImpactRepositoryPort impactRepository;
    private final BudgetExpenseExecutionQueryPort expenseExecutionQueryPort;
    private final PeriodResolutionService periodResolution;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DebtRepositoryPort debtRepository;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AuditEventPort audit;

    public BudgetManagementUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            AssignedParticipantValidator assignedParticipantValidator,
            CatalogValidationPort catalogValidationPort,
            BudgetRepositoryPort budgetRepository,
            SubBudgetRepositoryPort subBudgetRepository,
            BudgetImpactRepositoryPort impactRepository,
            BudgetExpenseExecutionQueryPort expenseExecutionQueryPort,
            PeriodResolutionService periodResolution
    ) {
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.assignedParticipantValidator = assignedParticipantValidator;
        this.catalogValidationPort = catalogValidationPort;
        this.budgetRepository = budgetRepository;
        this.subBudgetRepository = subBudgetRepository;
        this.impactRepository = impactRepository;
        this.expenseExecutionQueryPort = expenseExecutionQueryPort;
        this.periodResolution = periodResolution;
    }

    @Override
    @Transactional
    public BudgetResponse upsertBudget(UpsertBudgetCommand command) {
        accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), currentParticipantId());
        if (command.periodType() == PeriodType.RETROSPECTIVE_CYCLE) {
            throw new BusinessRuleViolationException("BUDGET_PERIOD_TYPE_INVALID", "Budget period type must be CALENDAR_MONTH or FINANCIAL_CYCLE.");
        }
        Optional<Budget> existing = budgetRepository.findByAccountIdAndYearAndMonth(command.accountId(), command.year(), command.month());
        if (existing.isPresent()) {
            if (command.periodType() != null && command.periodType() != existing.get().periodType()) {
                throw typeConflict(existing.get(), command.periodType());
            }
            Budget before = existing.get();
            Budget saved = budgetRepository.save(before.update(command.name(), command.status()));
            materializeInterestOnlyForBudget(command.accountId(), saved);
            recordAudit("BUDGET_UPDATED", saved, before, saved);
            return toBudgetResponse(saved);
        }
        YearMonth label = YearMonth.of(requireYear(command.year()), requireMonth(command.month()));
        ResolvedPeriod period = creationPeriod(command.accountId(), label, command.periodType());
        ensureNoOverlap(command.accountId(), period, null);
        Budget probe = Budget.create(command.accountId(), command.year(), command.month(), command.name(), period.type(), period.start(), period.end());
        Budget saved = budgetRepository.save(probe.update(command.name(), command.status()));
        materializeInterestOnlyForBudget(command.accountId(), saved);
        recordAudit("BUDGET_CREATED", saved, null, saved);
        return toBudgetResponse(saved);
    }

    @Override
    @Transactional
    public AnnualBudgetResponse createAnnualBudget(CreateAnnualBudgetCommand command) {
        AccountAccess access = accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), currentParticipantId());
        lockAccountWrite(command.accountId());
        int year = requireYear(command.year());
        PeriodResolver operative = periodResolution.operative(command.accountId());
        List<Budget> monthlyBudgets = new ArrayList<>(12);
        int reusedMonthCount = 0;
        for (int month = 1; month <= 12; month++) {
            Optional<Budget> existing = budgetRepository.findByAccountIdAndYearAndMonth(command.accountId(), command.year(), month);
            if (existing.isPresent()) {
                ResolvedPeriod target = operative.resolve(YearMonth.of(year, month));
                if (existing.get().periodType() != target.type()) {
                    throw typeConflict(existing.get(), target.type());
                }
                monthlyBudgets.add(existing.get());
                reusedMonthCount++;
            }
        }

        BudgetStatus status = command.status() == null ? com.easyfinance.budgets.domain.model.BudgetStatus.ACTIVE : command.status();
        List<CreateAnnualSubBudgetBaseCommand> requestedSubBudgets = command.subBudgets() == null ? List.of() : command.subBudgets();
        List<CreateAnnualSubBudgetBaseCommand> baseSubBudgets = requestedSubBudgets.stream().map(baseSubBudget -> {
            if (baseSubBudget.plannedAmount() == null || baseSubBudget.plannedAmount().amount().compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessRuleViolationException("PLANNED_AMOUNT_INVALID", "Planned amount must be greater than zero.");
            }
            validateActiveCategory(command.accountId(), baseSubBudget.categoryId());
            Long participantId = assignedParticipantValidator.resolveNullableAssignedParticipantId(access, baseSubBudget.participantId());
            String normalizedName = normalizeSubBudgetName(baseSubBudget.name());
            validateProposedPayload(SubBudgetForwardAction.CREATE, normalizedName, baseSubBudget.plannedAmount());
            return new CreateAnnualSubBudgetBaseCommand(normalizedName, baseSubBudget.categoryId(), baseSubBudget.plannedAmount(), participantId);
        }).toList();
        Set<String> requestedKeys = new HashSet<>();
        for (CreateAnnualSubBudgetBaseCommand baseSubBudget : baseSubBudgets) {
            if (!requestedKeys.add(manualSubBudgetKey(baseSubBudget.categoryId(), baseSubBudget.participantId(), baseSubBudget.name()))) {
                throw duplicateManualSubBudget();
            }
        }
        try {
            List<BudgetResponse> createdBudgets = new ArrayList<>();
            int preservedSubBudgetCount = 0;
            int preservedSubBudgetDifferentAmountCount = 0;
            for (int month = 1; month <= 12; month++) {
                int targetMonth = month;
                Budget monthlyBudget = monthlyBudgets.stream().filter(budget -> budget.month() == targetMonth).findFirst().orElse(null);
                if (monthlyBudget == null) {
                    ResolvedPeriod target = operative.resolve(YearMonth.of(year, month));
                    ensureNoOverlap(command.accountId(), target, null);
                    monthlyBudget = budgetRepository.save(Budget.create(command.accountId(), year, month, command.name(), target.type(), target.start(), target.end()).update(command.name(), status));
                    materializeInterestOnlyForBudget(command.accountId(), monthlyBudget);
                    createdBudgets.add(toBudgetResponse(monthlyBudget));
                }
                for (CreateAnnualSubBudgetBaseCommand baseSubBudget : baseSubBudgets) {
                    final Budget targetBudget = monthlyBudget;
                    Optional<SubBudget> existingSubBudget = subBudgetRepository.findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(
                            command.accountId(), targetBudget.id(), baseSubBudget.categoryId(), baseSubBudget.participantId(), baseSubBudget.name());
                    if (existingSubBudget.isPresent()) {
                        preservedSubBudgetCount++;
                        if (existingSubBudget.get().plannedAmount().amount().compareTo(baseSubBudget.plannedAmount().amount()) != 0) {
                            preservedSubBudgetDifferentAmountCount++;
                        }
                    } else {
                        validateManualSubBudgetCandidate(command.accountId(), targetBudget.id(), baseSubBudget.categoryId(), baseSubBudget.participantId(), baseSubBudget.name(), com.easyfinance.budgets.domain.model.CategoryBudgetScope.EXACT, null);
                        subBudgetRepository.save(SubBudget.createManual(
                                command.accountId(), targetBudget.id(), baseSubBudget.categoryId(), baseSubBudget.participantId(), baseSubBudget.name(), baseSubBudget.plannedAmount()));
                    }
                }
            }
            String message = "Planificación anual " + year + " lista: " + createdBudgets.size() + " meses creados y " + reusedMonthCount + " reutilizados."
                    + " Se conservaron " + preservedSubBudgetCount + " subpresupuestos existentes"
                    + (preservedSubBudgetDifferentAmountCount == 0
                    ? "."
                    : "; " + preservedSubBudgetDifferentAmountCount + " con importe diferente al solicitado; no se modificaron.");
            return new AnnualBudgetResponse(command.accountId(), year, createdBudgets, createdBudgets.size(), reusedMonthCount,
                    preservedSubBudgetCount, preservedSubBudgetDifferentAmountCount, message);
        } catch (BusinessRuleViolationException ex) {
            if ("BUDGET_TARGET_ALREADY_EXISTS".equals(ex.code())) {
                throw new BusinessRuleViolationException("ANNUAL_BUDGET_MONTH_ALREADY_EXISTS", "At least one budget month already exists for the requested year.", ex);
            }
            throw ex;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public BudgetDetailResponse getBudget(Long accountId, Integer year, Integer month) {
        return getBudget(accountId, year, month, null);
    }

    @Override
    @Transactional(readOnly = true)
    public BudgetDetailResponse getBudget(Long accountId, Integer year, Integer month, PeriodType periodType) {
        accountAuthorizationService.requireActiveMember(accountId, currentParticipantId());
        Budget budget = budgetRepository.findByAccountIdAndYearAndMonth(accountId, year, month)
                .filter(found -> periodType == null || found.periodType() == periodType)
                .orElseThrow(() -> new NotFoundException("BUDGET_NOT_FOUND", "Budget was not found."));
        return detailResponse(budget);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<BudgetResponse> listBudgets(ListBudgetsQuery query) {
        accountAuthorizationService.requireActiveMember(query.accountId(), currentParticipantId());
        PageResponse<Budget> page = budgetRepository.findAll(query);
        TransitionContext transitions = new TransitionContext(query.accountId());
        return new PageResponse<>(
                page.content().stream().map(budget -> toBudgetResponse(budget, transitions)).toList(),
                page.page(),
                page.size(),
                page.totalElements(),
                page.totalPages()
        );
    }

    @Override
    @Transactional
    public BudgetDetailResponse duplicateBudget(DuplicateBudgetCommand command) {
        accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), currentParticipantId());
        Budget source = budgetRepository.findByAccountIdAndYearAndMonth(command.accountId(), command.sourceYear(), command.sourceMonth())
                .orElseThrow(() -> new NotFoundException("BUDGET_NOT_FOUND", "Budget was not found."));
        YearMonth targetLabel = YearMonth.of(requireYear(command.targetYear()), requireMonth(command.targetMonth()));
        ResolvedPeriod targetPeriod = periodResolution.operative(command.accountId()).resolve(targetLabel);
        Optional<Budget> existingTarget = budgetRepository.findByAccountIdAndYearAndMonth(command.accountId(), command.targetYear(), command.targetMonth());
        if (existingTarget.isPresent()) {
            if (existingTarget.get().periodType() != targetPeriod.type()) {
                throw typeConflict(existingTarget.get(), targetPeriod.type());
            }
            throw new BusinessRuleViolationException("BUDGET_TARGET_ALREADY_EXISTS", "Target budget already exists.");
        }
        ensureNoOverlap(command.accountId(), targetPeriod, null);

        String targetName = command.name() == null || command.name().isBlank() ? source.name() : command.name();
        Budget target = budgetRepository.save(Budget.create(command.accountId(), command.targetYear(), command.targetMonth(), targetName,
                targetPeriod.type(), targetPeriod.start(), targetPeriod.end()));
        List<SubBudgetResponse> copiedSubBudgets = subBudgetRepository.findByAccountIdAndBudgetId(command.accountId(), source.id())
                .stream()
                .filter(subBudget -> subBudget.sourceType() == SubBudgetSourceType.MANUAL)
                .filter(subBudget -> subBudget.status() == SubBudgetStatus.ACTIVE)
                .map(subBudget -> SubBudget.createManual(
                        command.accountId(),
                        target.id(),
                        subBudget.categoryId(),
                        subBudget.participantId(),
                        subBudget.name(),
                        subBudget.plannedAmount()
                ))
                .map(subBudgetRepository::save)
                .map(this::toSubBudgetResponse)
                .toList();
        return new BudgetDetailResponse(toBudgetResponse(target), copiedSubBudgets, List.of());
    }

    @Override
    @Transactional
    public SubBudgetResponse createSubBudget(CreateSubBudgetCommand command) {
        AccountAccess access = accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), currentParticipantId());
        lockAccountWrite(command.accountId());
        Budget budget = findBudget(command.accountId(), command.budgetId());
        budget.ensureActive();
        validateActiveCategory(command.accountId(), command.categoryId());
        Long assignedParticipantId = assignedParticipantValidator.resolveNullableAssignedParticipantId(access, command.participantId());
        String name = normalizeSubBudgetName(command.name());
        validateManualSubBudgetCandidate(command.accountId(), command.budgetId(), command.categoryId(), assignedParticipantId, name, command.categoryScope(), null);
        SubBudget subBudget = SubBudget.createManual(command.accountId(), command.budgetId(), command.categoryId(), assignedParticipantId, name, command.plannedAmount(), command.categoryScope());
        return toSubBudgetResponse(subBudgetRepository.save(subBudget));
    }

    @Override
    @Transactional
    public SubBudgetResponse updateSubBudget(UpdateSubBudgetCommand command) {
        AccountAccess access = accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), currentParticipantId());
        lockAccountWrite(command.accountId());
        Budget budget = findBudget(command.accountId(), command.budgetId());
        budget.ensureActive();
        validateActiveCategory(command.accountId(), command.categoryId());
        SubBudget subBudget = findSubBudget(command.accountId(), command.budgetId(), command.subBudgetId());
        Long assignedParticipantId = assignedParticipantValidator.resolveNullableAssignedParticipantId(access, command.participantId());
        String name = normalizeSubBudgetName(command.name());
        validateManualSubBudgetCandidate(command.accountId(), command.budgetId(), command.categoryId(), assignedParticipantId, name, command.categoryScope(), command.subBudgetId());
        return toSubBudgetResponse(subBudgetRepository.save(subBudget.updateManual(command.categoryId(), assignedParticipantId, name, command.plannedAmount(), command.categoryScope())));
    }

    @Override
    @Transactional
    public void deactivateSubBudget(Long accountId, Long budgetId, Long subBudgetId) {
        accountAuthorizationService.requireActiveAdminForActiveAccount(accountId, currentParticipantId());
        Budget budget = findBudget(accountId, budgetId);
        budget.ensureActive();
        SubBudget subBudget = findSubBudget(accountId, budgetId, subBudgetId);
        subBudgetRepository.save(subBudget.deactivateManual());
    }

    @Override
    @Transactional(readOnly = true)
    public SubBudgetForwardPlanResponse previewSubBudgetForward(PreviewSubBudgetForwardCommand command) {
        AccountAccess access = accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), currentParticipantId());
        Long resolvedParticipantId = assignedParticipantValidator.resolveNullableAssignedParticipantId(access, command.participantId());
        ForwardContext context = buildForwardContext(command.accountId(), command.budgetId(), command.action(), command.subBudgetId(), command.categoryId(), resolvedParticipantId, command.name(), command.plannedAmount());
        List<SubBudgetForwardMonthPlan> months = context.entries().stream().map(entry -> toMonthPlanDto(entry, context)).toList();
        return new SubBudgetForwardPlanResponse(months);
    }

    @Override
    @Transactional
    public SubBudgetForwardApplyResponse applySubBudgetForward(ApplySubBudgetForwardCommand command) {
        AccountAccess access = accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), currentParticipantId());
        Long resolvedParticipantId = assignedParticipantValidator.resolveNullableAssignedParticipantId(access, command.participantId());
        ForwardContext context = buildForwardContext(command.accountId(), command.budgetId(), command.action(), command.subBudgetId(), command.categoryId(), resolvedParticipantId, command.name(), command.plannedAmount());
        Set<Integer> selectedMonths = command.months() == null ? Set.of() : new HashSet<>(command.months());
        UUID groupId = resolveGroupIdForApply(context);

        List<SubBudgetForwardMonthResult> results = new ArrayList<>();
        for (ForwardMonthEntry entry : context.entries()) {
            boolean isSource = entry.month().equals(context.sourceBudget().month());
            boolean included = isSource || selectedMonths.contains(entry.month());
            results.add(included ? applyToMonth(context, entry, groupId) : new SubBudgetForwardMonthResult(entry.year(), entry.month(), "SKIPPED", "NOT_SELECTED"));
        }
        return new SubBudgetForwardApplyResponse(results);
    }

    private ForwardContext buildForwardContext(Long accountId, Long budgetId, SubBudgetForwardAction action, Long subBudgetId, Long categoryId, Long participantId, String name, Money plannedAmount) {
        Budget sourceBudget = findBudget(accountId, budgetId);
        sourceBudget.ensureActive();

        SubBudget sourceSubBudget = null;
        if (action != SubBudgetForwardAction.CREATE) {
            if (subBudgetId == null) {
                throw new BusinessRuleViolationException("SUB_BUDGET_NOT_FOUND", "Sub-budget was not found.");
            }
            sourceSubBudget = findSubBudget(accountId, budgetId, subBudgetId);
            sourceSubBudget.ensureManualEditable();
        }

        String normalizedName = name == null ? null : name.trim();
        validateProposedPayload(action, normalizedName, plannedAmount);
        if (action != SubBudgetForwardAction.DELETE) {
            validateActiveCategory(accountId, categoryId);
        }

        UUID groupId = sourceSubBudget == null ? null : sourceSubBudget.recurringGroupId();
        Long matchCategoryId = sourceSubBudget != null ? sourceSubBudget.categoryId() : categoryId;
        Long matchParticipantId = sourceSubBudget != null ? sourceSubBudget.participantId() : participantId;
        String matchName = sourceSubBudget != null ? normalizeSubBudgetName(sourceSubBudget.name()) : normalizedName;
        com.easyfinance.budgets.domain.model.CategoryBudgetScope proposedScope = sourceSubBudget != null
                ? sourceSubBudget.categoryScope()
                : com.easyfinance.budgets.domain.model.CategoryBudgetScope.EXACT;

        List<ForwardMonthEntry> entries = new ArrayList<>();
        entries.add(new ForwardMonthEntry(sourceBudget.year(), sourceBudget.month(), sourceBudget, sourceSubBudget, sourceStatus(action)));

        for (int month = sourceBudget.month() + 1; month <= 12; month++) {
            Optional<Budget> monthBudgetOpt = budgetRepository.findByAccountIdAndYearAndMonth(accountId, sourceBudget.year(), month);
            if (monthBudgetOpt.isEmpty()) {
                entries.add(new ForwardMonthEntry(sourceBudget.year(), month, null, null, SubBudgetForwardMonthStatus.SKIPPED_NO_BUDGET));
                continue;
            }
            Budget monthBudget = monthBudgetOpt.get();
            if (monthBudget.status() != BudgetStatus.ACTIVE) {
                entries.add(new ForwardMonthEntry(sourceBudget.year(), month, monthBudget, null, SubBudgetForwardMonthStatus.SKIPPED_CLOSED));
                continue;
            }
            SubBudget matched = groupId == null
                    ? null
                    : subBudgetRepository.findActiveByAccountIdAndBudgetIdAndRecurringGroupId(accountId, monthBudget.id(), groupId).orElse(null);
            if (matched == null) {
                matched = subBudgetRepository.findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(
                        accountId, monthBudget.id(), matchCategoryId, matchParticipantId, matchName
                ).orElse(null);
            }
            SubBudgetForwardMonthStatus status = resolveStatus(action, matched, categoryId, participantId, normalizedName, plannedAmount);
            entries.add(new ForwardMonthEntry(sourceBudget.year(), month, monthBudget, matched, status));
        }

        return new ForwardContext(accountId, action, sourceBudget, sourceSubBudget, categoryId, participantId, normalizedName, plannedAmount, proposedScope, entries);
    }

    private SubBudgetForwardMonthStatus resolveStatus(SubBudgetForwardAction action, SubBudget matched, Long proposedCategoryId, Long proposedParticipantId, String proposedName, Money proposedPlannedAmount) {
        if (action == SubBudgetForwardAction.DELETE) {
            return matched == null ? SubBudgetForwardMonthStatus.NO_CHANGE : SubBudgetForwardMonthStatus.WILL_DEACTIVATE;
        }
        if (matched == null) {
            return SubBudgetForwardMonthStatus.WILL_CREATE;
        }
        boolean sameValues = Objects.equals(matched.categoryId(), proposedCategoryId)
                && Objects.equals(matched.participantId(), proposedParticipantId)
                && Objects.equals(normalizeSubBudgetName(matched.name()), normalizeSubBudgetName(proposedName))
                && matched.plannedAmount().amount().compareTo(proposedPlannedAmount.amount()) == 0;
        return sameValues ? SubBudgetForwardMonthStatus.WILL_UPDATE : SubBudgetForwardMonthStatus.DIVERGES;
    }

    private SubBudgetForwardMonthStatus sourceStatus(SubBudgetForwardAction action) {
        return switch (action) {
            case CREATE -> SubBudgetForwardMonthStatus.WILL_CREATE;
            case UPDATE -> SubBudgetForwardMonthStatus.WILL_UPDATE;
            case DELETE -> SubBudgetForwardMonthStatus.WILL_DEACTIVATE;
        };
    }

    private void validateProposedPayload(SubBudgetForwardAction action, String name, Money plannedAmount) {
        if (action == SubBudgetForwardAction.DELETE) {
            return;
        }
        if (name == null || name.isBlank()) {
            throw new BusinessRuleViolationException("SUB_BUDGET_NAME_REQUIRED", "Sub-budget name is required.");
        }
        if (plannedAmount == null) {
            throw new BusinessRuleViolationException("SUB_BUDGET_AMOUNT_INVALID", "Sub-budget amount cannot be negative.");
        }
    }

    private UUID resolveGroupIdForApply(ForwardContext context) {
        if (context.action() == SubBudgetForwardAction.DELETE) {
            return null;
        }
        if (context.sourceSubBudget() != null && context.sourceSubBudget().recurringGroupId() != null) {
            return context.sourceSubBudget().recurringGroupId();
        }
        return UUID.randomUUID();
    }

    private SubBudgetForwardMonthResult applyToMonth(ForwardContext context, ForwardMonthEntry entry, UUID groupId) {
        return switch (entry.status()) {
            case SKIPPED_CLOSED -> new SubBudgetForwardMonthResult(entry.year(), entry.month(), "SKIPPED", "BUDGET_CLOSED");
            case SKIPPED_NO_BUDGET -> new SubBudgetForwardMonthResult(entry.year(), entry.month(), "SKIPPED", "BUDGET_NOT_FOUND");
            case NO_CHANGE -> new SubBudgetForwardMonthResult(entry.year(), entry.month(), "SKIPPED", "NO_CHANGE");
            case WILL_CREATE -> {
                validateManualSubBudgetCandidate(context.accountId(), entry.budget().id(), context.proposedCategoryId(), context.proposedParticipantId(), context.proposedName(), context.proposedCategoryScope(), null);
                SubBudget created = SubBudget.createManual(
                        context.accountId(), entry.budget().id(), context.proposedCategoryId(), context.proposedParticipantId(), context.proposedName(), context.proposedPlannedAmount(), context.proposedCategoryScope()
                ).withRecurringGroupId(groupId);
                subBudgetRepository.save(created);
                yield new SubBudgetForwardMonthResult(entry.year(), entry.month(), "APPLIED", null);
            }
            case WILL_UPDATE, DIVERGES -> {
                validateManualSubBudgetCandidate(context.accountId(), entry.budget().id(), context.proposedCategoryId(), context.proposedParticipantId(), context.proposedName(), context.proposedCategoryScope(), entry.current().id());
                SubBudget updated = entry.current().updateManual(context.proposedCategoryId(), context.proposedParticipantId(), context.proposedName(), context.proposedPlannedAmount(), context.proposedCategoryScope());
                if (!Objects.equals(updated.recurringGroupId(), groupId)) {
                    updated = updated.withRecurringGroupId(groupId);
                }
                subBudgetRepository.save(updated);
                yield new SubBudgetForwardMonthResult(entry.year(), entry.month(), "APPLIED", null);
            }
            case WILL_DEACTIVATE -> {
                subBudgetRepository.save(entry.current().deactivateManual());
                yield new SubBudgetForwardMonthResult(entry.year(), entry.month(), "APPLIED", null);
            }
        };
    }

    private SubBudgetForwardMonthPlan toMonthPlanDto(ForwardMonthEntry entry, ForwardContext context) {
        SubBudget current = entry.current();
        boolean showProposed = context.action() != SubBudgetForwardAction.DELETE
                && entry.status() != SubBudgetForwardMonthStatus.SKIPPED_CLOSED
                && entry.status() != SubBudgetForwardMonthStatus.SKIPPED_NO_BUDGET;
        return new SubBudgetForwardMonthPlan(
                entry.year(),
                entry.month(),
                entry.budget() == null ? null : entry.budget().id(),
                entry.status(),
                current == null ? null : current.id(),
                current == null ? null : current.name(),
                current == null ? null : current.categoryId(),
                current == null ? null : current.participantId(),
                current == null ? null : current.plannedAmount().amount(),
                showProposed ? context.proposedName() : null,
                showProposed ? context.proposedCategoryId() : null,
                showProposed ? context.proposedParticipantId() : null,
                showProposed && context.proposedPlannedAmount() != null ? context.proposedPlannedAmount().amount() : null
        );
    }

    private record ForwardContext(
            Long accountId,
            SubBudgetForwardAction action,
            Budget sourceBudget,
            SubBudget sourceSubBudget,
            Long proposedCategoryId,
            Long proposedParticipantId,
            String proposedName,
            Money proposedPlannedAmount,
            com.easyfinance.budgets.domain.model.CategoryBudgetScope proposedCategoryScope,
            List<ForwardMonthEntry> entries
    ) {
    }

    private record ForwardMonthEntry(Integer year, Integer month, Budget budget, SubBudget current, SubBudgetForwardMonthStatus status) {
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.easyfinance.shared.infrastructure.lock.AccountWriteLock accountWriteLock;

    /** COR-04B: impact writers share the account lock the period adaptation holds exclusively (see AccountWriteLock). Absent in plain unit tests. */
    private void lockAccountShared(Long accountId) {
        if (accountWriteLock != null) {
            accountWriteLock.lockShared(accountId);
        }
    }

    private void lockAccountWrite(Long accountId) {
        if (accountWriteLock != null) accountWriteLock.lockWrite(accountId);
    }

    private void validateManualSubBudgetCandidate(Long accountId, Long budgetId, Long categoryId, Long participantId, String name, com.easyfinance.budgets.domain.model.CategoryBudgetScope scope, Long excludedId) {
        if (subBudgetRepository.findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(accountId, budgetId, categoryId, participantId, name)
                .filter(existing -> !Objects.equals(existing.id(), excludedId)).isPresent()) {
            throw duplicateManualSubBudget();
        }
        if (categoryId != null && subBudgetRepository.existsActiveOverlappingCategory(accountId, budgetId, participantId, categoryId, scope, excludedId)) {
            throw new ConflictException("BUDGET_CATEGORY_SCOPE_OVERLAP", "La categoría seleccionada se solapa con otra categoría padre o descendiente para este participante.");
        }
    }

    private ConflictException duplicateManualSubBudget() {
        return new ConflictException("BUDGET_SUB_BUDGET_DUPLICATE", "Ya existe un subpresupuesto activo con la misma categoría, participante y concepto en este período.");
    }

    private String normalizeSubBudgetName(String name) {
        return name == null ? null : name.trim();
    }

    private String manualSubBudgetKey(Long categoryId, Long participantId, String name) {
        return String.valueOf(categoryId) + "|" + String.valueOf(participantId) + "|" + normalizeSubBudgetName(name).toLowerCase(Locale.ROOT);
    }

    @Override
    @Transactional
    public void createImpactsForInstallmentDebt(CreateDebtBudgetImpactsCommand command) {
        lockAccountShared(command.accountId());
        validateInstallmentTotals(command);
        Set<YearMonth> assignedLabels = new HashSet<>();
        for (int installmentIndex = 0; installmentIndex < command.installmentCount(); installmentIndex++) {
            LocalDate installmentDate = command.firstInstallmentDate().plusMonths(installmentIndex);
            // EF-07: the installment goes to the budget whose snapshot CONTAINS its date (calendar mode: the budget of that calendar month, as before).
            Budget budget = getOrCreateBudgetFor(command.accountId(), installmentDate);
            if (!assignedLabels.add(budget.label())) {
                throw new BusinessRuleViolationException("BUDGET_IMPACT_CREATION_FAILED", "Two installments fall in the same budget period (" + budget.label() + ").");
            }
            String subBudgetName = "Debt: " + command.debtName();
            SubBudget subBudget = subBudgetRepository.findDebtDerivedByAccountIdAndBudgetIdAndDebtId(command.accountId(), budget.id(), command.debtId())
                    .orElseGet(() -> subBudgetRepository.save(SubBudget.createDebtDerived(command.accountId(), budget.id(), command.categoryId(), command.participantId(), command.debtId(), subBudgetName, command.installmentAmount())));
            if (impactRepository.findByAccountIdAndDebtIdAndPeriod(command.accountId(), command.debtId(), budget.year(), budget.month()).filter(i -> i.status() != com.easyfinance.budgets.domain.model.BudgetImpactStatus.CANCELLED).isEmpty()) {
                impactRepository.save(BudgetImpact.createDebtInstallment(
                        command.accountId(),
                        budget.id(),
                        subBudget.id(),
                        command.debtId(),
                        command.expenseId(),
                        budget.year(),
                        budget.month(),
                        command.installmentAmount()
                ));
            }
        }
    }

    @Override
    @Transactional
    public void createImpactsForManualDebt(CreateManualDebtBudgetPlanCommand command) {
        lockAccountShared(command.accountId());
        if (command.installmentCount() == null || command.installmentCount() <= 0
                || command.installmentAmount() == null || command.firstInstallmentDate() == null) {
            return;
        }
        Set<YearMonth> assignedLabels = new HashSet<>();
        for (int installmentIndex = 0; installmentIndex < command.installmentCount(); installmentIndex++) {
            LocalDate installmentDate = command.firstInstallmentDate().plusMonths(installmentIndex);
            if (command.effectiveDate() != null && installmentDate.isBefore(command.effectiveDate())) {
                continue;
            }
            Budget budget = getOrCreateBudgetFor(command.accountId(), installmentDate);
            if (!assignedLabels.add(budget.label())) {
                throw new BusinessRuleViolationException("BUDGET_IMPACT_CREATION_FAILED", "Two installments fall in the same budget period (" + budget.label() + ").");
            }
            SubBudget subBudget = subBudgetRepository.findDebtDerivedByAccountIdAndBudgetIdAndDebtId(command.accountId(), budget.id(), command.debtId())
                    .orElseGet(() -> subBudgetRepository.save(SubBudget.createDebtDerived(command.accountId(), budget.id(), command.categoryId(), command.participantId(), command.debtId(), "Debt: " + command.debtName(), command.installmentAmount())));
            if (subBudget.status() != com.easyfinance.budgets.domain.model.SubBudgetStatus.ACTIVE) {
                subBudget = subBudgetRepository.save(subBudget.activateDebtDerived());
            }
            if (subBudget.categoryId() == null ? command.categoryId() != null : !subBudget.categoryId().equals(command.categoryId())) {
                subBudget = subBudgetRepository.save(subBudget.updateDebtDerived(command.categoryId(), subBudget.name(), subBudget.plannedAmount()));
            }
            var existingImpact = impactRepository.findByAccountIdAndDebtIdAndPeriod(command.accountId(), command.debtId(), budget.year(), budget.month());
            if (existingImpact.isPresent()) {
                if (existingImpact.get().status() == com.easyfinance.budgets.domain.model.BudgetImpactStatus.CANCELLED) {
                    impactRepository.save(existingImpact.get().activate().updateExpectedAmount(command.installmentAmount()));
                }
            } else {
                impactRepository.save(BudgetImpact.createDebtInstallment(command.accountId(), budget.id(), subBudget.id(), command.debtId(), null, budget.year(), budget.month(), command.installmentAmount()));
            }
        }
    }

    @Override
    @Transactional
    public void createInterestOnlyBudgetPlan(CreateInterestOnlyBudgetPlanCommand command) {
        lockAccountShared(command.accountId());
        Budget budget = getOrCreateBudgetFor(command.accountId(), command.effectiveDate());
        SubBudget subBudget = subBudgetRepository.findDebtDerivedByAccountIdAndBudgetIdAndDebtId(command.accountId(), budget.id(), command.debtId())
                .orElseGet(() -> subBudgetRepository.save(SubBudget.createDebtDerived(command.accountId(), budget.id(), command.categoryId(), command.participantId(), command.debtId(), "Interest: " + command.debtName(), command.expectedInterest())));
        if (subBudget.status() != com.easyfinance.budgets.domain.model.SubBudgetStatus.ACTIVE) {
            subBudget = subBudgetRepository.save(subBudget.activateDebtDerived());
        }
        if (subBudget.categoryId() == null ? command.categoryId() != null : !subBudget.categoryId().equals(command.categoryId())) {
            subBudget = subBudgetRepository.save(subBudget.updateDebtDerived(command.categoryId(), subBudget.name(), command.expectedInterest()));
        }
        var existingImpact = impactRepository.findByAccountIdAndDebtIdAndPeriod(command.accountId(), command.debtId(), budget.year(), budget.month());
        if (existingImpact.isPresent()) {
            if (existingImpact.get().status() == com.easyfinance.budgets.domain.model.BudgetImpactStatus.CANCELLED) {
                impactRepository.save(existingImpact.get().activate().updateExpectedAmount(command.expectedInterest()));
            } else {
                impactRepository.save(existingImpact.get().updateExpectedAmount(command.expectedInterest()));
            }
        } else {
            impactRepository.save(BudgetImpact.createDebtInstallment(command.accountId(), budget.id(), subBudget.id(), command.debtId(), null, budget.year(), budget.month(), command.expectedInterest()));
        }
    }

    @Override
    @Transactional
    public void applyDebtPaymentToImpacts(ApplyDebtPaymentImpactCommand command) {
        lockAccountShared(command.accountId());
        Money remainingPayment = command.amount();
        List<BudgetImpact> impacts = impactRepository.findActiveByAccountIdAndDebtIdOrderByPeriod(command.accountId(), command.debtId());
        for (BudgetImpact impact : impacts) {
            if (remainingPayment.isZero()) {
                break;
            }
            Money unpaid = impact.unpaidAmount();
            if (unpaid.isZero()) {
                continue;
            }
            BigDecimal appliedAmount = remainingPayment.amount().min(unpaid.amount());
            BudgetImpact updated = impact.applyPayment(Money.cop(appliedAmount));
            impactRepository.save(updated);
            remainingPayment = Money.cop(remainingPayment.amount().subtract(appliedAmount));
        }
        if (!remainingPayment.isZero() && !command.tolerateMissingImpact()) {
            throw new BusinessRuleViolationException("BUDGET_IMPACT_UPDATE_FAILED", "Debt payment could not be fully applied to budget impacts.");
        }
        if (command.debtFullySettled()) {
            cancelUnreachedFutureImpacts(command.accountId(), command.debtId(), command.settlementDate());
        }
    }

    @Override
    @Transactional
    public void revertDebtPaymentFromImpacts(Long accountId, Long debtId, Money amount) {
        lockAccountShared(accountId);
        Money remaining = amount;
        List<BudgetImpact> impacts = new ArrayList<>(impactRepository.findNonCancelledByAccountIdAndDebtIdOrderByPeriod(accountId, debtId));
        Collections.reverse(impacts);
        for (BudgetImpact impact : impacts) {
            if (remaining.isZero()) {
                break;
            }
            BigDecimal reverted = remaining.amount().min(impact.paidAmount().amount());
            if (reverted.signum() == 0) {
                continue;
            }
            impactRepository.save(impact.revertPayment(Money.cop(reverted)));
            remaining = Money.cop(remaining.amount().subtract(reverted));
        }
    }

    @Override
    @Transactional
    public void cancelFutureImpactsForDebt(Long accountId, Long debtId, LocalDate effectiveDate) {
        lockAccountShared(accountId);
        List<BudgetImpact> impacts = impactRepository.findNonCancelledByAccountIdAndDebtIdOrderByPeriod(accountId, debtId);
        Set<Long> subBudgetIds = new HashSet<>();
        for (BudgetImpact impact : impacts) {
            Budget budget = budgetRepository.findByAccountIdAndId(accountId, impact.budgetId()).orElse(null);
            if (budget != null && !budget.periodStart().isBefore(effectiveDate)) {
                impactRepository.save(impact.cancel());
                subBudgetIds.add(impact.subBudgetId());
            }
        }
        for (SubBudget subBudget : subBudgetRepository.findDebtDerivedActiveByAccountIdAndDebtId(accountId, debtId)) {
            if (subBudgetIds.contains(subBudget.id())) subBudgetRepository.save(subBudget.deactivateDebtDerived());
        }
    }

    @Override
    @Transactional
    public void materializeInterestOnlyForBudget(Long accountId, Integer year, Integer month) {
        if (debtRepository == null) return;
        Budget budget = budgetRepository.findByAccountIdAndYearAndMonth(accountId, year, month).orElse(null);
        if (budget == null || budget.periodEnd().isBefore(LocalDate.now(com.easyfinance.shared.application.BusinessClock.ZONE))) return;
        for (var debt : debtRepository.findActiveByAccountId(accountId)) {
            if (debt.isInterestOnly() && debt.includeInBudget() && !debt.startDate().isAfter(budget.periodEnd())) {
                createInterestOnlyBudgetPlan(new CreateInterestOnlyBudgetPlanCommand(
                        debt.accountId(), debt.id(), debt.participantId(), debt.name(), debt.budgetCategoryId(),
                        Money.cop(debt.expectedInterest()), budget.periodStart()));
            }
        }
    }

    @Override
    @Transactional
    public void refreshInterestOnlyBudgetPlan(Long accountId, Long debtId, Money expectedInterest) {
        if (expectedInterest == null || expectedInterest.amount().signum() <= 0) return;
        lockAccountShared(accountId);
        LocalDate cycleStart = periodResolution.operative(accountId)
                .resolveDate(LocalDate.now(com.easyfinance.shared.application.BusinessClock.ZONE)).start();
        for (BudgetImpact impact : impactRepository.findNonCancelledByAccountIdAndDebtIdOrderByPeriod(accountId, debtId)) {
            Budget budget = budgetRepository.findByAccountIdAndId(accountId, impact.budgetId()).orElse(null);
            if (budget == null || budget.periodStart().isBefore(cycleStart)) continue;
            impactRepository.save(impact.updateExpectedAmount(expectedInterest));
            subBudgetRepository.findByAccountIdAndBudgetIdAndId(accountId, impact.budgetId(), impact.subBudgetId())
                    .filter(subBudget -> subBudget.sourceType() == SubBudgetSourceType.DEBT_DERIVED
                            && subBudget.status() == SubBudgetStatus.ACTIVE)
                    .ifPresent(subBudget -> subBudgetRepository.save(
                            subBudget.updateDebtDerived(subBudget.categoryId(), subBudget.name(), expectedInterest)));
        }
    }

    @Override
    @Transactional
    public void materializeInterestOnlyForDebt(Long accountId, Long debtId) {
        if (debtRepository == null) return;
        var debt = debtRepository.findByAccountIdAndId(accountId, debtId).orElse(null);
        if (debt == null || !debt.isInterestOnly() || !debt.includeInBudget()) return;
        LocalDate cycleStart = periodResolution.operative(accountId)
                .resolveDate(LocalDate.now(com.easyfinance.shared.application.BusinessClock.ZONE)).start();
        YearMonth label = YearMonth.from(cycleStart);
        for (Budget budget : budgetRepository.findFromLabel(accountId, label.getYear(), label.getMonthValue())) {
            if (budget.periodStart().isBefore(cycleStart) || budget.periodEnd().isBefore(cycleStart)) continue;
            createInterestOnlyBudgetPlan(new CreateInterestOnlyBudgetPlanCommand(
                    debt.accountId(), debt.id(), debt.participantId(), debt.name(), debt.budgetCategoryId(),
                    Money.cop(debt.expectedInterest()), budget.periodStart()));
        }
    }


    private void materializeInterestOnlyForBudget(Long accountId, Budget budget) {
        materializeInterestOnlyForBudget(accountId, budget.year(), budget.month());
    }

    private void cancelUnreachedFutureImpacts(Long accountId, Long debtId, LocalDate settlementDate) {
        List<BudgetImpact> impacts = impactRepository.findNonCancelledByAccountIdAndDebtIdOrderByPeriod(accountId, debtId);
        Set<Long> futureSubBudgetIds = new HashSet<>();
        for (BudgetImpact impact : impacts) {
            // an impact is in the future when its budget (snapshot) starts after the settlement day; calendar budgets: label after the settlement month
            boolean future = budgetRepository.findByAccountIdAndId(accountId, impact.budgetId())
                    .map(budget -> budget.periodStart().isAfter(settlementDate))
                    .orElseGet(() -> YearMonth.of(impact.periodYear(), impact.periodMonth()).isAfter(YearMonth.from(settlementDate)));
            if (future) {
                impactRepository.save(impact.cancel());
                futureSubBudgetIds.add(impact.subBudgetId());
            }
        }
        if (futureSubBudgetIds.isEmpty()) {
            return;
        }
        List<SubBudget> derivedSubBudgets = subBudgetRepository.findDebtDerivedActiveByAccountIdAndDebtId(accountId, debtId);
        for (SubBudget subBudget : derivedSubBudgets) {
            if (futureSubBudgetIds.contains(subBudget.id())) {
                subBudgetRepository.save(subBudget.deactivateDebtDerived());
            }
        }
    }

    @Override
    @Transactional
    public void cancelActiveImpactsForDebt(Long accountId, Long debtId) {
        lockAccountShared(accountId);
        List<BudgetImpact> impacts = impactRepository.findNonCancelledByAccountIdAndDebtIdOrderByPeriod(accountId, debtId);
        for (BudgetImpact impact : impacts) {
            impactRepository.save(impact.cancel());
        }
        List<SubBudget> derivedSubBudgets = subBudgetRepository.findDebtDerivedActiveByAccountIdAndDebtId(accountId, debtId);
        for (SubBudget subBudget : derivedSubBudgets) {
            subBudgetRepository.save(subBudget.deactivateDebtDerived());
        }
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasImpactsForDebt(Long accountId, Long debtId) {
        return impactRepository.existsByAccountIdAndDebtId(accountId, debtId);
    }

    /** The budget containing the date; otherwise a new one with the operative period of the date. Never a double assignment: conflicts are explicit 409s. */
    private Budget getOrCreateBudgetFor(Long accountId, LocalDate date) {
        Optional<Budget> containing = budgetRepository.findContaining(accountId, date);
        if (containing.isPresent()) {
            return containing.get();
        }
        ResolvedPeriod period = periodResolution.operative(accountId).resolveDate(date);
        Optional<Budget> sameLabel = budgetRepository.findByAccountIdAndYearAndMonth(accountId, period.label().getYear(), period.label().getMonthValue());
        if (sameLabel.isPresent()) {
            if (sameLabel.get().periodType() != period.type()) {
                throw typeConflict(sameLabel.get(), period.type());
            }
            throw new ConflictException("BUDGET_PERIOD_OVERLAP", "Budget " + period.label() + " exists with a different period range that does not contain " + date + ".");
        }
        ensureNoOverlap(accountId, period, null);
        String name = "Budget " + period.label().getYear() + "-" + String.format("%02d", period.label().getMonthValue());
        Budget created = budgetRepository.getOrCreate(Budget.create(accountId, period.label().getYear(), period.label().getMonthValue(), name,
                period.type(), period.start(), period.end()));
        materializeInterestOnlyForBudget(accountId, created);
        return created;
    }

    private ResolvedPeriod creationPeriod(Long accountId, YearMonth label, PeriodType requested) {
        if (requested == PeriodType.CALENDAR_MONTH) {
            return PeriodResolver.calendar().resolve(label);
        }
        return periodResolution.operative(accountId).resolve(label);
    }

    /** Domain guard against double assignment (the database trigger is the last line of defence). */
    private void ensureNoOverlap(Long accountId, ResolvedPeriod period, Long excludeBudgetId) {
        List<Budget> overlapping = budgetRepository.findOverlapping(accountId, period.start(), period.end(), excludeBudgetId);
        if (!overlapping.isEmpty()) {
            Budget other = overlapping.getFirst();
            throw new ConflictException("BUDGET_PERIOD_OVERLAP", "Period " + period.label() + " (" + period.start() + " to " + period.end()
                    + ") overlaps budget " + other.label() + " (" + other.periodStart() + " to " + other.periodEnd() + ").");
        }
    }

    private static ConflictException typeConflict(Budget existing, PeriodType wanted) {
        return new ConflictException("BUDGET_PERIOD_TYPE_CONFLICT", "Budget " + existing.label() + " already exists as " + existing.periodType() + " and cannot be used as " + wanted + ".");
    }

    private static Integer requireYear(Integer year) {
        if (year == null || year < 2000 || year > 2100) {
            throw new BusinessRuleViolationException("BUDGET_PERIOD_INVALID", "Budget year is invalid.");
        }
        return year;
    }

    private static Integer requireMonth(Integer month) {
        if (month == null || month < 1 || month > 12) {
            throw new BusinessRuleViolationException("BUDGET_PERIOD_INVALID", "Budget month is invalid.");
        }
        return month;
    }

    private void validateInstallmentTotals(CreateDebtBudgetImpactsCommand command) {
        if (command.installmentCount() == null || command.installmentAmount() == null || command.totalAmount() == null || command.firstInstallmentDate() == null) {
            throw new BusinessRuleViolationException("BUDGET_IMPACT_CREATION_FAILED", "Installment debt data is incomplete.");
        }
        BigDecimal expectedTotal = command.installmentAmount().amount().multiply(BigDecimal.valueOf(command.installmentCount()));
        if (expectedTotal.compareTo(command.totalAmount().amount()) != 0) {
            throw new BusinessRuleViolationException("BUDGET_IMPACT_CREATION_FAILED", "Installment amount multiplied by installment count must match financed debt total amount.");
        }
    }

    private BudgetDetailResponse detailResponse(Budget budget) {
        List<SubBudget> subBudgets = subBudgetRepository.findByAccountIdAndBudgetId(budget.accountId(), budget.id());
        List<BudgetImpact> budgetImpacts = impactRepository.findByAccountIdAndBudgetId(budget.accountId(), budget.id());
        Map<Long, BigDecimal> manualSpentBySubBudget = manualSpentBySubBudget(
                subBudgets,
                manualSpentByGlobalCategory(budget, subBudgets),
                manualSpentByAssignedCategoryAndParticipant(budget, subBudgets)
        );
        Map<Long, BigDecimal> debtPaidBySubBudget = budgetImpacts.stream()
                .filter(impact -> impact.status() != com.easyfinance.budgets.domain.model.BudgetImpactStatus.CANCELLED)
                .collect(Collectors.groupingBy(
                        BudgetImpact::subBudgetId,
                        Collectors.reducing(BigDecimal.ZERO, impact -> impact.paidAmount().amount(), BigDecimal::add)
        ));
        List<SubBudgetResponse> subBudgetResponses = subBudgets.stream()
                .map(subBudget -> toSubBudgetResponse(subBudget, spentAmount(subBudget, manualSpentBySubBudget, debtPaidBySubBudget)))
                .toList();
        List<BudgetImpactResponse> impacts = budgetImpacts.stream().map(this::toImpactResponse).toList();
        return new BudgetDetailResponse(toBudgetResponse(budget), subBudgetResponses, impacts);
    }

    private Budget findBudget(Long accountId, Long budgetId) {
        return budgetRepository.findByAccountIdAndId(accountId, budgetId)
                .orElseThrow(() -> new NotFoundException("BUDGET_NOT_FOUND", "Budget was not found."));
    }

    private SubBudget findSubBudget(Long accountId, Long budgetId, Long subBudgetId) {
        return subBudgetRepository.findByAccountIdAndBudgetIdAndId(accountId, budgetId, subBudgetId)
                .orElseThrow(() -> new NotFoundException("SUB_BUDGET_NOT_FOUND", "Sub-budget was not found."));
    }

    private void validateActiveCategory(Long accountId, Long categoryId) {
        if (categoryId == null) {
            return;
        }
        CategoryValidationView category = catalogValidationPort.findCategoryForValidation(accountId, categoryId)
                .orElseThrow(() -> new NotFoundException("CATEGORY_NOT_FOUND", "Category was not found."));
        if (category.status() != CatalogStatus.ACTIVE) {
            throw new BusinessRuleViolationException("CATEGORY_INACTIVE", "Category is inactive.");
        }
        if (category.type() != CategoryType.EXPENSE) {
            throw new BusinessRuleViolationException("EXPENSE_CATEGORY_INVALID_TYPE", "Budget sub-budget category must be an EXPENSE category.");
        }
    }

    private Long currentParticipantId() {
        CurrentUser currentUser = currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
        return currentUser.participantId();
    }

    private void recordAudit(String type, Budget budget, Budget before, Budget after) {
        if (audit == null) return;
        CurrentUser actor = currentUserProvider.currentUser().filter(CurrentUser::authenticated).orElse(null);
        if (actor == null) return;
        audit.record(new AuditEvent(type, "BUDGET", budget.id(), budget.accountId(), actor.userId(), actor.participantId(), Map.of(),
                before == null ? null : budgetSnapshot(before), budgetSnapshot(after)));
    }

    private static Map<String, Object> budgetSnapshot(Budget budget) {
        return Map.of("id", budget.id(), "year", budget.year(), "month", budget.month(), "name", budget.name(),
                "status", budget.status().name(), "periodType", budget.periodType().name(), "periodStart", budget.periodStart(), "periodEnd", budget.periodEnd());
    }

    private BudgetResponse toBudgetResponse(Budget budget) {
        return toBudgetResponse(budget, new TransitionContext(budget.accountId()));
    }

    private BudgetResponse toBudgetResponse(Budget budget, TransitionContext transitions) {
        return new BudgetResponse(budget.id(), budget.accountId(), budget.year(), budget.month(), budget.name(), budget.status().name(),
                budget.periodType().name(), budget.periodStart(), budget.periodEnd(), transitions.isTransition(budget), budget.createdAt(), budget.updatedAt());
    }

    /** Lazily loads the operative resolver once per request, and only when a FINANCIAL_CYCLE budget needs its transition flag. */
    private final class TransitionContext {
        private final Long accountId;
        private PeriodResolver resolver;

        private TransitionContext(Long accountId) {
            this.accountId = accountId;
        }

        boolean isTransition(Budget budget) {
            if (budget.periodType() != PeriodType.FINANCIAL_CYCLE) {
                return false;
            }
            if (resolver == null) {
                resolver = periodResolution.operative(accountId);
            }
            ResolvedPeriod resolved = resolver.resolve(budget.label());
            return resolved.transition() && resolved.sameRange(budget.periodStart(), budget.periodEnd());
        }
    }

    private SubBudgetResponse toSubBudgetResponse(SubBudget subBudget) {
        return toSubBudgetResponse(subBudget, subBudget.spentAmount().amount());
    }

    private SubBudgetResponse toSubBudgetResponse(SubBudget subBudget, BigDecimal spentAmount) {
        return new SubBudgetResponse(
                subBudget.id(),
                subBudget.accountId(),
                subBudget.budgetId(),
                subBudget.categoryId(),
                subBudget.categoryScope(),
                subBudget.participantId(),
                subBudget.debtId(),
                subBudget.name(),
                subBudget.plannedAmount().amount(),
                subBudget.plannedAmount().currency().name(),
                spentAmount.setScale(2, RoundingMode.HALF_UP),
                subBudget.spentAmount().currency().name(),
                subBudget.status().name(),
                subBudget.sourceType().name(),
                subBudget.createdAt(),
                subBudget.updatedAt()
        );
    }

    private BudgetImpactResponse toImpactResponse(BudgetImpact impact) {
        return new BudgetImpactResponse(
                impact.id(),
                impact.accountId(),
                impact.budgetId(),
                impact.subBudgetId(),
                impact.debtId(),
                impact.expenseId(),
                impact.periodYear(),
                impact.periodMonth(),
                impact.expectedAmount().amount(),
                impact.expectedAmount().currency().name(),
                impact.paidAmount().amount(),
                impact.paidAmount().currency().name(),
                impact.status().name(),
                impact.sourceType().name(),
                impact.createdAt(),
                impact.updatedAt()
        );
    }

    private Map<Long, BigDecimal> manualSpentByGlobalCategory(Budget budget, List<SubBudget> subBudgets) {
        List<BudgetExpenseExecutionQueryPort.CategoryScopeKey> categoryIds = subBudgets.stream()
                .filter(subBudget -> subBudget.status() == SubBudgetStatus.ACTIVE)
                .filter(subBudget -> subBudget.sourceType() == SubBudgetSourceType.MANUAL)
                .filter(subBudget -> subBudget.participantId() == null)
                .filter(subBudget -> subBudget.categoryId() != null)
                .map(subBudget -> new BudgetExpenseExecutionQueryPort.CategoryScopeKey(subBudget.categoryId(), subBudget.categoryScope()))
                .distinct()
                .toList();
        if (categoryIds.isEmpty()) {
            return Map.of();
        }
        if (categoryIds.stream().allMatch(key -> key.scope() == com.easyfinance.budgets.domain.model.CategoryBudgetScope.EXACT)) {
            return expenseExecutionQueryPort.sumManualExecutionByCategory(
                    budget.accountId(), budget.periodStart(), budget.periodEnd(),
                    categoryIds.stream().map(BudgetExpenseExecutionQueryPort.CategoryScopeKey::categoryId).toList());
        }
        return expenseExecutionQueryPort.sumManualExecutionByCategoryScope(
                budget.accountId(),
                budget.periodStart(),
                budget.periodEnd(),
                categoryIds
        );
    }

    private Map<BudgetExpenseExecutionQueryPort.CategoryParticipantKey, BigDecimal> manualSpentByAssignedCategoryAndParticipant(Budget budget, List<SubBudget> subBudgets) {
        List<BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey> keys = subBudgets.stream()
                .filter(subBudget -> subBudget.status() == SubBudgetStatus.ACTIVE)
                .filter(subBudget -> subBudget.sourceType() == SubBudgetSourceType.MANUAL)
                .filter(subBudget -> subBudget.categoryId() != null)
                .filter(subBudget -> subBudget.participantId() != null)
                .map(subBudget -> new BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey(subBudget.categoryId(), subBudget.participantId(), subBudget.categoryScope()))
                .distinct()
                .toList();
        if (keys.isEmpty()) {
            return Map.of();
        }
        if (keys.stream().allMatch(key -> key.scope() == com.easyfinance.budgets.domain.model.CategoryBudgetScope.EXACT)) {
            return expenseExecutionQueryPort.sumManualExecutionByCategoryAndParticipant(
                    budget.accountId(), budget.periodStart(), budget.periodEnd(), keys.stream().map(key -> new BudgetExpenseExecutionQueryPort.CategoryParticipantKey(key.categoryId(), key.participantId())).toList());
        }
        return expenseExecutionQueryPort.sumManualExecutionByCategoryParticipantScope(
                budget.accountId(),
                budget.periodStart(),
                budget.periodEnd(),
                keys
        );
    }

    private Map<Long, BigDecimal> manualSpentBySubBudget(
            List<SubBudget> subBudgets,
            Map<Long, BigDecimal> manualSpentByGlobalCategory,
            Map<BudgetExpenseExecutionQueryPort.CategoryParticipantKey, BigDecimal> manualSpentByAssignedCategoryAndParticipant
    ) {
        if (manualSpentByGlobalCategory.isEmpty() && manualSpentByAssignedCategoryAndParticipant.isEmpty()) {
            return Map.of();
        }
        Map<ManualExecutionKey, List<SubBudget>> activeManualByKey = subBudgets.stream()
                .filter(subBudget -> subBudget.status() == SubBudgetStatus.ACTIVE)
                .filter(subBudget -> subBudget.sourceType() == SubBudgetSourceType.MANUAL)
                .filter(subBudget -> subBudget.categoryId() != null)
                .collect(Collectors.groupingBy(subBudget -> new ManualExecutionKey(subBudget.categoryId(), subBudget.participantId())));
        return activeManualByKey.entrySet().stream()
                .flatMap(entry -> allocateCategorySpent(entry.getValue(), spentForManualExecutionKey(entry.getKey(), manualSpentByGlobalCategory, manualSpentByAssignedCategoryAndParticipant)).entrySet().stream())
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private BigDecimal spentForManualExecutionKey(
            ManualExecutionKey key,
            Map<Long, BigDecimal> manualSpentByGlobalCategory,
            Map<BudgetExpenseExecutionQueryPort.CategoryParticipantKey, BigDecimal> manualSpentByAssignedCategoryAndParticipant
    ) {
        if (key.participantId() == null) {
            return manualSpentByGlobalCategory.getOrDefault(key.categoryId(), BigDecimal.ZERO);
        }
        return manualSpentByAssignedCategoryAndParticipant.getOrDefault(
                new BudgetExpenseExecutionQueryPort.CategoryParticipantKey(key.categoryId(), key.participantId()),
                BigDecimal.ZERO
        );
    }

    private Map<Long, BigDecimal> allocateCategorySpent(List<SubBudget> subBudgets, BigDecimal categorySpent) {
        if (subBudgets.isEmpty() || categorySpent.compareTo(BigDecimal.ZERO) == 0) {
            return Map.of();
        }
        List<SubBudget> ordered = new ArrayList<>(subBudgets);
        ordered.sort(Comparator.comparing(SubBudget::id, Comparator.nullsLast(Long::compareTo)));
        if (ordered.size() == 1) {
            return Map.of(ordered.getFirst().id(), categorySpent);
        }
        BigDecimal totalPlanned = ordered.stream()
                .map(subBudget -> subBudget.plannedAmount().amount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (totalPlanned.compareTo(BigDecimal.ZERO) <= 0) {
            return allocateEvenly(ordered, categorySpent);
        }
        Map<Long, BigDecimal> allocated = new java.util.LinkedHashMap<>();
        BigDecimal assigned = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        for (int index = 0; index < ordered.size(); index++) {
            SubBudget subBudget = ordered.get(index);
            BigDecimal amount = index == ordered.size() - 1
                    ? categorySpent.subtract(assigned)
                    : categorySpent.multiply(subBudget.plannedAmount().amount()).divide(totalPlanned, 2, RoundingMode.HALF_UP);
            allocated.put(subBudget.id(), amount);
            assigned = assigned.add(amount);
        }
        return allocated;
    }

    private Map<Long, BigDecimal> allocateEvenly(List<SubBudget> subBudgets, BigDecimal categorySpent) {
        Map<Long, BigDecimal> allocated = new java.util.LinkedHashMap<>();
        BigDecimal assigned = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        for (int index = 0; index < subBudgets.size(); index++) {
            BigDecimal amount = index == subBudgets.size() - 1
                    ? categorySpent.subtract(assigned)
                    : categorySpent.divide(BigDecimal.valueOf(subBudgets.size()), 2, RoundingMode.HALF_UP);
            allocated.put(subBudgets.get(index).id(), amount);
            assigned = assigned.add(amount);
        }
        return allocated;
    }

    private BigDecimal spentAmount(SubBudget subBudget, Map<Long, BigDecimal> manualSpentBySubBudget, Map<Long, BigDecimal> debtPaidBySubBudget) {
        if (subBudget.status() != SubBudgetStatus.ACTIVE) {
            return subBudget.spentAmount().amount();
        }
        if (subBudget.sourceType() == SubBudgetSourceType.DEBT_DERIVED) {
            return debtPaidBySubBudget.getOrDefault(subBudget.id(), BigDecimal.ZERO);
        }
        if (subBudget.sourceType() != SubBudgetSourceType.MANUAL || subBudget.categoryId() == null) {
            return subBudget.spentAmount().amount();
        }
        return manualSpentBySubBudget.getOrDefault(subBudget.id(), BigDecimal.ZERO);
    }

    private record ManualExecutionKey(Long categoryId, Long participantId) {
    }
}
