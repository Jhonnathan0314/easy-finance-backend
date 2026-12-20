package com.easyfinance.income.application.usecase;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.accounts.application.service.AssignedParticipantValidator;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.catalogs.application.port.in.CatalogValidationPort;
import com.easyfinance.catalogs.application.validation.CategoryValidationView;
import com.easyfinance.catalogs.domain.model.CatalogStatus;
import com.easyfinance.catalogs.domain.model.CategoryType;
import com.easyfinance.income.application.command.AssignIncomePeriodCommand;
import com.easyfinance.income.application.command.AssignIncomePeriodsCommand;
import com.easyfinance.income.application.command.CreateIncomeCommand;
import com.easyfinance.income.application.command.FinancialPeriodChoice;
import com.easyfinance.income.application.port.in.AssignIncomePeriodPort;
import com.easyfinance.income.application.query.IncomeBasis;
import com.easyfinance.income.application.response.IncomePeriodAssignmentResponse;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.income.application.command.DuplicateIncomeCommand;
import com.easyfinance.income.application.command.UpdateIncomeCommand;
import com.easyfinance.income.application.port.in.CancelIncomePort;
import com.easyfinance.income.application.port.in.CreateIncomePort;
import com.easyfinance.income.application.port.in.DuplicateIncomePort;
import com.easyfinance.income.application.port.in.GetIncomePort;
import com.easyfinance.income.application.port.in.ListIncomesPort;
import com.easyfinance.income.application.port.in.UpdateIncomePort;
import com.easyfinance.income.application.port.out.IncomeDestinationPort;
import com.easyfinance.income.application.port.out.IncomeRepositoryPort;
import com.easyfinance.income.application.query.ListIncomesQuery;
import com.easyfinance.income.application.response.IncomeResponse;
import com.easyfinance.income.application.response.PageResponse;
import com.easyfinance.income.domain.model.Income;
import com.easyfinance.income.domain.model.IncomeStatus;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.shared.application.CashReferenceGuardPort;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.receivables.application.service.IdempotencyService;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.ResourceType;
import com.easyfinance.shared.application.RequestHash;
import com.easyfinance.shared.application.RequestIdempotencyContext;

@Service
public class IncomeManagementUseCase implements
        CreateIncomePort,
        ListIncomesPort,
        GetIncomePort,
        UpdateIncomePort,
        CancelIncomePort,
        DuplicateIncomePort,
        AssignIncomePeriodPort {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final CatalogValidationPort catalogValidationPort;
    private final AssignedParticipantValidator assignedParticipantValidator;
    private final IncomeRepositoryPort incomeRepository;
    private final PeriodResolutionService periodResolution;
    private final IncomeDestinationPort destinationPort;
    private CashReferenceGuardPort referenceGuard;
    private com.easyfinance.shared.application.AssetReferenceGuardPort assetGuard;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.easyfinance.shared.infrastructure.lock.AccountWriteLock accountWriteLock;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AuditEventPort audit;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private IdempotencyService idempotency;

    /** EF-12: an income that an active asset disposal references (sale proceeds) cannot be cancelled or edited in amount or date. Absent in plain unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAssetGuard(com.easyfinance.shared.application.AssetReferenceGuardPort assetGuard) {
        this.assetGuard = assetGuard;
    }

    /** EF-09: an income that loan / collection movements reference cannot be cancelled or reduced below what is referenced. Absent in plain unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReferenceGuard(CashReferenceGuardPort referenceGuard) {
        this.referenceGuard = referenceGuard;
    }

    public IncomeManagementUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            CatalogValidationPort catalogValidationPort,
            AssignedParticipantValidator assignedParticipantValidator,
            IncomeRepositoryPort incomeRepository,
            PeriodResolutionService periodResolution
    ) {
        this(currentUserProvider, accountAuthorizationService, catalogValidationPort, assignedParticipantValidator, incomeRepository, periodResolution, (accountId, financialAccountId, incomeDate, owner) -> {
        });
    }

    @org.springframework.beans.factory.annotation.Autowired
    public IncomeManagementUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            CatalogValidationPort catalogValidationPort,
            AssignedParticipantValidator assignedParticipantValidator,
            IncomeRepositoryPort incomeRepository,
            PeriodResolutionService periodResolution,
            IncomeDestinationPort destinationPort
    ) {
        this.destinationPort = destinationPort;
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.catalogValidationPort = catalogValidationPort;
        this.assignedParticipantValidator = assignedParticipantValidator;
        this.incomeRepository = incomeRepository;
        this.periodResolution = periodResolution;
    }

    private static Long memberOwnerOrNull(AccountAccess access) {
        return access.membership().role() == com.easyfinance.accounts.domain.model.AccountParticipantRole.ACCOUNT_ADMIN ? null : access.membership().participantId();
    }

    @Override
    @Transactional
    public IncomeResponse createIncome(CreateIncomeCommand command) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        lockAccountWrite(command.accountId());
        Long assignedParticipantId = assignedParticipantValidator.resolveAssignedParticipantId(access, command.participantId());
        validateCategory(command.accountId(), command.categoryId());
        if (command.financialAccountId() != null) {
            destinationPort.validate(command.accountId(), command.financialAccountId(), command.incomeDate(), memberOwnerOrNull(access));
        }
        var claim = claim(IdempotentOperation.CREATE_INCOME, command, command.accountId(), currentUser);
        if (claim != null && claim.replay()) return toResponse(incomeRepository.findByAccountIdAndId(command.accountId(), claim.resourceId())
                .orElseThrow(() -> new IllegalStateException("Idempotent income resource is missing.")));
        YearMonth initialPeriod = command.financialPeriod() == null ? null : command.financialPeriod().stored();
        Income income = Income.create(command.accountId(), command.categoryId(), assignedParticipantId, command.description(), command.amount(), command.incomeDate(), command.financialAccountId(), initialPeriod);
        Income saved = incomeRepository.save(income);
        recordAudit("INCOME_CREATED", saved, null, saved, currentUser);
        recordPeriodAudit(saved, null, currentUser);
        complete(claim, ResourceType.INCOME, saved.id());
        return toResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<IncomeResponse> listIncomes(ListIncomesQuery query) {
        accountAuthorizationService.requireActiveMember(query.accountId(), currentParticipantId());
        ListIncomesQuery effective = query;
        boolean assigned = query.basis() == IncomeBasis.ASSIGNED && query.year() != null;
        if (query.periodType() != null || query.cycleStartDay() != null) {
            // EF-07: year+month with a cycle mode filter by the resolved range (the stored income dates are never changed); calendar keeps the legacy filter
            var resolver = periodResolution.resolver(query.accountId(), query.periodType(), query.cycleStartDay());
            if (query.periodType() != null && query.periodType() != PeriodType.CALENDAR_MONTH) {
                if (query.year() == null) {
                    throw new BusinessRuleViolationException("INCOME_DATE_INVALID", "A cycle period type requires a year.");
                }
                // year without month = the financial year: from the start of its January period to the end of its December period (never calendar Jan 1 - Dec 31)
                ResolvedPeriod period = query.month() == null
                        ? yearWindow(resolver, query.year())
                        : resolver.resolve(YearMonth.of(query.year(), query.month()));
                if (assigned) {
                    // F1: explicit assignments of the label plus the automatic incomes whose date falls in the window; explicit from/to still apply to the received date
                    effective = query.withPeriodWindow(period.start(), period.end());
                } else {
                    LocalDate from = query.from() == null || query.from().isBefore(period.start()) ? period.start() : query.from();
                    LocalDate to = query.to() == null || query.to().isAfter(period.end()) ? period.end() : query.to();
                    if (from.isAfter(to)) {
                        return new PageResponse<>(List.of(), query.pageQuery().page(), query.pageQuery().size(), 0, 0);
                    }
                    effective = query.withPeriodRange(from, to);
                }
            }
        }
        PageResponse<Income> page = incomeRepository.findAll(effective);
        PeriodResolver resolver = periodResolution.operative(query.accountId());
        return new PageResponse<>(
                page.content().stream().map(income -> toResponse(income, resolver)).toList(),
                page.page(),
                page.size(),
                page.totalElements(),
                page.totalPages()
        );
    }

    private static ResolvedPeriod yearWindow(PeriodResolver resolver, int year) {
        ResolvedPeriod january = resolver.resolve(YearMonth.of(year, 1));
        ResolvedPeriod december = resolver.resolve(YearMonth.of(year, 12));
        return new ResolvedPeriod(january.label(), january.start(), december.end(), january.type(), false);
    }

    @Override
    @Transactional(readOnly = true)
    public IncomeResponse getIncome(Long accountId, Long incomeId) {
        accountAuthorizationService.requireActiveMember(accountId, currentParticipantId());
        return toResponse(findIncome(accountId, incomeId));
    }

    @Override
    @Transactional
    public IncomeResponse updateIncome(UpdateIncomeCommand command) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        lockAccountWrite(command.accountId());
        Income income = findIncome(command.accountId(), command.incomeId());
        ensureCanMutate(income, access, currentUser.participantId(), "INCOME_UPDATE_NOT_ALLOWED");
        var claim = claim(IdempotentOperation.UPDATE_INCOME, command, command.accountId(), currentUser);
        if (claim != null && claim.replay()) return toResponse(findIncome(command.accountId(), claim.resourceId()));
        income.ensureActive();
        if (referenceGuard != null && command.amount() != null && command.amount().amount().compareTo(income.amount().amount()) < 0) {
            referenceGuard.requireRecordCanChange(command.accountId(), CashReferenceGuardPort.RecordKind.INCOME, income.id(), command.amount().amount());
        }
        if (assetGuard != null) {
            assetGuard.requireIncomeUnchanged(command.accountId(), income.id(), command.amount() == null ? null : command.amount().amount(), command.incomeDate());
        }
        validateCategory(command.accountId(), command.categoryId());
        Long assignedParticipantId = command.participantId() == null
                ? income.participantId()
                : assignedParticipantValidator.resolveAssignedParticipantId(access, command.participantId());
        Income updated = income.update(command.categoryId(), assignedParticipantId, command.description(), command.amount(), command.incomeDate());
        if (command.financialPeriod() != null) {
            updated = updated.withAssignedPeriod(command.financialPeriod().stored());
        }
        if (command.financialAccountId() != null) {
            updated = updated.withFinancialAccount(command.financialAccountId());
        }
        if (updated.financialAccountId() != null && (command.financialAccountId() != null || !updated.incomeDate().equals(income.incomeDate()))) {
            // EF-08: a new destination, or a moved date, must stay after the opening day of the destination (untouched destinations are not re-validated)
            destinationPort.validate(command.accountId(), updated.financialAccountId(), updated.incomeDate(), command.financialAccountId() != null ? memberOwnerOrNull(access) : null);
        }
        Income saved = incomeRepository.save(updated);
        recordAudit("INCOME_UPDATED", saved, income, saved, currentUser);
        recordPeriodAudit(saved, income.assignedPeriod(), currentUser);
        complete(claim, ResourceType.INCOME, saved.id());
        return toResponse(saved);
    }

    @Override
    @Transactional
    public IncomeResponse duplicateIncome(DuplicateIncomeCommand command) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        lockAccountWrite(command.accountId());
        Income source = findIncome(command.accountId(), command.incomeId());
        ensureCanMutate(source, access, currentUser.participantId(), "INCOME_DUPLICATE_NOT_ALLOWED");
        var claim = claim(IdempotentOperation.DUPLICATE_INCOME, command, command.accountId(), currentUser);
        if (claim != null && claim.replay()) {
            return toResponse(incomeRepository.findByAccountIdAndId(command.accountId(), claim.resourceId())
                    .orElseThrow(() -> new IllegalStateException("Idempotent duplicated income resource is missing.")));
        }
        if (source.status() != IncomeStatus.ACTIVE) {
            throw new BusinessRuleViolationException("INCOME_DUPLICATE_NOT_ALLOWED", "Only active incomes can be duplicated.");
        }
        validateCategory(command.accountId(), source.categoryId());
        String description = command.description() == null || command.description().isBlank()
                ? source.description()
                : command.description();
        Income duplicate = Income.create(
                source.accountId(),
                source.categoryId(),
                source.participantId(),
                description,
                command.amount() == null ? source.amount() : command.amount(),
                command.incomeDate()
        );
        Income saved = incomeRepository.save(duplicate);
        recordAudit("INCOME_CREATED", saved, null, saved, currentUser);
        complete(claim, ResourceType.INCOME, saved.id());
        return toResponse(saved);
    }

    @Override
    @Transactional
    public void cancelIncome(Long accountId, Long incomeId) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(accountId, currentUser.participantId());
        Income income = findIncome(accountId, incomeId);
        ensureCanMutate(income, access, currentUser.participantId(), "INCOME_CANCEL_NOT_ALLOWED");
        var claim = claim(IdempotentOperation.CANCEL_INCOME, Map.of("accountId", accountId, "incomeId", incomeId), accountId, currentUser);
        if (claim != null && claim.replay()) return;
        income.ensureActive();
        if (referenceGuard != null) {
            referenceGuard.requireRecordCanChange(accountId, CashReferenceGuardPort.RecordKind.INCOME, income.id(), java.math.BigDecimal.ZERO);
        }
        if (assetGuard != null) {
            assetGuard.requireIncomeNotReferenced(accountId, income.id());
        }
        Income cancelled = income.cancel();
        incomeRepository.save(cancelled);
        recordAudit("INCOME_CANCELLED", income, income, cancelled, currentUser);
        complete(claim, ResourceType.INCOME, incomeId);
    }

    @Override
    @Transactional
    public IncomeResponse assignPeriod(AssignIncomePeriodCommand command) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        lockAccountWrite(command.accountId());
        Income income = findIncome(command.accountId(), command.incomeId());
        ensureCanMutate(income, access, currentUser.participantId(), "INCOME_UPDATE_NOT_ALLOWED");
        var claim = claim(IdempotentOperation.ASSIGN_INCOME_PERIOD, command, command.accountId(), currentUser);
        if (claim != null && claim.replay()) return toResponse(findIncome(command.accountId(), claim.resourceId()));
        income.ensureActive();
        YearMonth target = command.financialPeriod().stored();
        Income saved = income;
        if (!java.util.Objects.equals(income.assignedPeriod(), target)) {
            saved = incomeRepository.save(income.withAssignedPeriod(target));
            recordPeriodAudit(saved, income.assignedPeriod(), currentUser);
        }
        complete(claim, ResourceType.INCOME, saved.id());
        return toResponse(saved);
    }

    /** Bulk assignment (all or nothing): at most {@value #MAX_BATCH} incomes, every one active and mutable by the caller. */
    @Override
    @Transactional
    public IncomePeriodAssignmentResponse assignPeriods(AssignIncomePeriodsCommand command) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        List<Long> ids = command.incomeIds() == null ? List.of() : command.incomeIds().stream().filter(java.util.Objects::nonNull).distinct().sorted().toList();
        if (ids.isEmpty()) {
            throw new BusinessRuleViolationException("INCOME_PERIOD_BATCH_EMPTY", "Select at least one income.");
        }
        if (ids.size() > MAX_BATCH) {
            throw new BusinessRuleViolationException("INCOME_PERIOD_BATCH_TOO_LARGE", "At most " + MAX_BATCH + " incomes can be assigned at once.");
        }
        lockAccountWrite(command.accountId());
        List<Income> incomes = incomeRepository.findAllByAccountIdAndIdIn(command.accountId(), ids);
        if (incomes.size() != ids.size()) {
            throw new NotFoundException("INCOME_NOT_FOUND", "Income was not found.");
        }
        for (Income income : incomes) {
            ensureCanMutate(income, access, currentUser.participantId(), "INCOME_UPDATE_NOT_ALLOWED");
        }
        var claim = claim(IdempotentOperation.ASSIGN_INCOME_PERIODS, Map.of("accountId", command.accountId(), "incomeIds", ids, "auto", command.financialPeriod().auto(),
                "period", String.valueOf(command.financialPeriod().period())), command.accountId(), currentUser);
        boolean replay = claim != null && claim.replay();
        YearMonth target = command.financialPeriod().stored();
        List<Income> result = incomes;
        if (!replay) {
            for (Income income : incomes) {
                income.ensureActive();
            }
            List<Income> changed = incomes.stream().filter(i -> !java.util.Objects.equals(i.assignedPeriod(), target)).map(i -> i.withAssignedPeriod(target)).toList();
            if (!changed.isEmpty()) {
                var previous = new java.util.HashMap<Long, YearMonth>();
                incomes.forEach(i -> previous.put(i.id(), i.assignedPeriod()));
                var saved = incomeRepository.saveAll(command.accountId(), changed);
                saved.forEach(i -> recordPeriodAudit(i, previous.get(i.id()), currentUser));
                var savedById = new java.util.HashMap<Long, Income>();
                saved.forEach(i -> savedById.put(i.id(), i));
                result = incomes.stream().map(i -> savedById.getOrDefault(i.id(), i)).toList();
            }
            complete(claim, ResourceType.INCOME, ids.getFirst());
        }
        PeriodResolver resolver = periodResolution.operative(command.accountId());
        var totals = new java.util.TreeMap<YearMonth, long[]>();
        var amounts = new java.util.TreeMap<YearMonth, java.math.BigDecimal>();
        java.math.BigDecimal total = java.math.BigDecimal.ZERO;
        for (Income income : result) {
            YearMonth label = com.easyfinance.income.domain.model.IncomePeriodRule.effectiveLabel(income.assignedPeriod(), income.incomeDate());
            totals.computeIfAbsent(label, k -> new long[1])[0]++;
            amounts.merge(label, income.amount().amount(), java.math.BigDecimal::add);
            total = total.add(income.amount().amount());
        }
        List<IncomePeriodAssignmentResponse.ByPeriod> by = totals.entrySet().stream()
                .map(e -> new IncomePeriodAssignmentResponse.ByPeriod(e.getKey().getYear(), e.getKey().getMonthValue(), (int) e.getValue()[0], amounts.get(e.getKey()))).toList();
        return new IncomePeriodAssignmentResponse(result.size(), total, by);
    }

    private static final int MAX_BATCH = 200;

    private void recordPeriodAudit(Income after, YearMonth before, CurrentUser user) {
        if (audit == null || java.util.Objects.equals(before, after.assignedPeriod())) return;
        String type = after.assignedPeriod() == null ? "INCOME_PERIOD_CLEARED" : "INCOME_PERIOD_ASSIGNED";
        audit.record(new AuditEvent(type, "INCOME", after.id(), after.accountId(), user.userId(), user.participantId(), Map.of(),
                Map.of("assignedPeriod", before == null ? "AUTO" : before.toString()), Map.of("assignedPeriod", after.assignedPeriod() == null ? "AUTO" : after.assignedPeriod().toString())));
    }

    private CurrentUser currentUser() {
        return currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }

    private void lockAccountWrite(Long accountId) {
        if (accountWriteLock != null) accountWriteLock.lockWrite(accountId);
    }

    private void recordAudit(String type, Income aggregate, Income before, Income after, CurrentUser user) {
        if (audit == null) return;
        audit.record(new AuditEvent(type, "INCOME", aggregate.id(), aggregate.accountId(), user.userId(), user.participantId(), Map.of(),
                before == null ? null : incomeSnapshot(before), incomeSnapshot(after)));
    }

    private IdempotencyService.Claim claim(IdempotentOperation operation, Object request, Long accountId, CurrentUser user) {
        if (idempotency == null || RequestIdempotencyContext.key() == null) return null;
        return idempotency.claim(accountId, operation, RequestIdempotencyContext.key(), RequestHash.of(request), user.userId());
    }

    private void complete(IdempotencyService.Claim claim, ResourceType type, Long id) {
        if (claim != null) idempotency.complete(claim, type, id);
    }

    private static Map<String, Object> incomeSnapshot(Income income) {
        return Map.of("id", income.id(), "categoryId", income.categoryId(), "participantId", income.participantId(),
                "amount", income.amount().amount(), "incomeDate", income.incomeDate(), "status", income.status().name(),
                "financialAccountId", income.financialAccountId() == null ? "UNASSIGNED" : income.financialAccountId(),
                "assignedPeriod", income.assignedPeriod() == null ? "AUTO" : income.assignedPeriod().toString());
    }

    private Long currentParticipantId() {
        return currentUser().participantId();
    }

    private Income findIncome(Long accountId, Long incomeId) {
        return incomeRepository.findByAccountIdAndId(accountId, incomeId)
                .orElseThrow(() -> new NotFoundException("INCOME_NOT_FOUND", "Income was not found."));
    }

    private void ensureCanMutate(Income income, AccountAccess access, Long participantId, String errorCode) {
        if (income.participantId().equals(participantId) || access.membership().role() == AccountParticipantRole.ACCOUNT_ADMIN) {
            return;
        }
        throw new ForbiddenOperationException(errorCode, "Income operation is not allowed.");
    }

    private void validateCategory(Long accountId, Long categoryId) {
        if (categoryId == null) {
            throw new BusinessRuleViolationException("INCOME_CATEGORY_REQUIRED", "Income category is required.");
        }
        CategoryValidationView category = catalogValidationPort.findCategoryForValidation(accountId, categoryId)
                .orElseThrow(() -> new NotFoundException("INCOME_CATEGORY_NOT_FOUND", "Income category was not found."));
        if (category.status() != CatalogStatus.ACTIVE) {
            throw new BusinessRuleViolationException("INCOME_CATEGORY_INACTIVE", "Income category is inactive.");
        }
        if (category.type() != CategoryType.INCOME) {
            throw new BusinessRuleViolationException("INCOME_CATEGORY_INVALID_TYPE", "Income category must be an INCOME category.");
        }
    }

    private IncomeResponse toResponse(Income income) {
        return toResponse(income, periodResolution.operative(income.accountId()));
    }

    private IncomeResponse toResponse(Income income, PeriodResolver resolver) {
        // F1: the effective period and its window come from the account's configuration; the received date (incomeDate) is never altered
        YearMonth automaticLabel = com.easyfinance.income.domain.model.IncomePeriodRule.automaticLabel(income.incomeDate());
        YearMonth effective = com.easyfinance.income.domain.model.IncomePeriodRule.effectiveLabel(income.assignedPeriod(), income.incomeDate());
        ResolvedPeriod window = resolver.resolve(effective); // the window of the LABEL (cycle limits unchanged), never the cycle containing the date
        return new IncomeResponse(
                income.id(),
                income.accountId(),
                income.categoryId(),
                income.participantId(),
                income.description(),
                income.amount().amount(),
                income.amount().currency().name(),
                income.incomeDate(),
                income.status().name(),
                income.createdAt(),
                income.updatedAt(),
                income.financialAccountId(),
                new IncomeResponse.PeriodView(effective.getYear(), effective.getMonthValue(), income.assignedPeriod() != null ? "EXPLICIT" : "AUTO", window.start(), window.end()),
                new IncomeResponse.SuggestedPeriod(automaticLabel.getYear(), automaticLabel.getMonthValue())
        );
    }
}
