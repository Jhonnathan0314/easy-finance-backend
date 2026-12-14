package com.easyfinance.catalogs.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.catalogs.application.command.CreateCategoryCommand;
import com.easyfinance.catalogs.application.command.CreatePaymentMethodCommand;
import com.easyfinance.catalogs.application.command.UpdateCategoryCommand;
import com.easyfinance.catalogs.application.command.UpdatePaymentMethodCommand;
import com.easyfinance.catalogs.application.port.in.CreateCategoryPort;
import com.easyfinance.catalogs.application.port.in.CreatePaymentMethodPort;
import com.easyfinance.catalogs.application.port.in.DeactivateCategoryPort;
import com.easyfinance.catalogs.application.port.in.DeactivatePaymentMethodPort;
import com.easyfinance.catalogs.application.port.in.CatalogValidationPort;
import com.easyfinance.catalogs.application.port.in.GetCategoryPort;
import com.easyfinance.catalogs.application.port.in.GetPaymentMethodPort;
import com.easyfinance.catalogs.application.port.in.ListCategoriesPort;
import com.easyfinance.catalogs.application.port.in.ListPaymentMethodsPort;
import com.easyfinance.catalogs.application.port.in.UpdateCategoryPort;
import com.easyfinance.catalogs.application.port.in.UpdatePaymentMethodPort;
import com.easyfinance.catalogs.application.port.out.CategoryRepositoryPort;
import com.easyfinance.catalogs.application.port.out.PaymentMethodRepositoryPort;
import com.easyfinance.catalogs.application.query.ListCategoriesQuery;
import com.easyfinance.catalogs.application.query.ListPaymentMethodsQuery;
import com.easyfinance.catalogs.application.response.CategoryResponse;
import com.easyfinance.catalogs.application.response.PageResponse;
import com.easyfinance.catalogs.application.response.PaymentMethodResponse;
import com.easyfinance.catalogs.application.validation.CategoryValidationView;
import com.easyfinance.catalogs.application.validation.PaymentMethodValidationView;
import com.easyfinance.catalogs.domain.model.Category;
import com.easyfinance.catalogs.domain.model.CatalogStatus;
import com.easyfinance.catalogs.domain.model.CategoryType;
import com.easyfinance.catalogs.domain.model.PaymentMethod;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.easyfinance.receivables.application.service.IdempotencyService;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.ResourceType;
import com.easyfinance.shared.application.IdempotencyOutcomeContext;
import com.easyfinance.shared.application.RequestHash;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import java.util.Map;
import java.util.Objects;

@Service
public class CatalogManagementUseCase implements
        CreateCategoryPort,
        ListCategoriesPort,
        GetCategoryPort,
        UpdateCategoryPort,
        DeactivateCategoryPort,
        CreatePaymentMethodPort,
        ListPaymentMethodsPort,
        GetPaymentMethodPort,
        UpdatePaymentMethodPort,
        DeactivatePaymentMethodPort,
        CatalogValidationPort {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final CategoryRepositoryPort categoryRepository;
    private final PaymentMethodRepositoryPort paymentMethodRepository;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private IdempotencyService idempotency;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AuditEventPort audit;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.easyfinance.shared.infrastructure.lock.AccountWriteLock accountWriteLock;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIdempotency(IdempotencyService idempotency) { this.idempotency = idempotency; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAudit(AuditEventPort audit) { this.audit = audit; }

    public CatalogManagementUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            CategoryRepositoryPort categoryRepository,
            PaymentMethodRepositoryPort paymentMethodRepository
    ) {
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.categoryRepository = categoryRepository;
        this.paymentMethodRepository = paymentMethodRepository;
    }

    @Override
    @Transactional
    public CategoryResponse createCategory(CreateCategoryCommand command) {
        CurrentUser user = currentUser();
        accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), user.participantId());
        lockAccountWrite(command.accountId());
        IdempotencyService.Claim claim = claim(IdempotentOperation.CREATE_CATEGORY, command, command.accountId(), user);
        if (claim != null && claim.replay()) return toCategoryResponse(findCategory(command.accountId(), claim.resourceId()));
        Category parent = validateParent(command.accountId(), command.parentCategoryId(), command.type());
        Category category = Category.create(command.accountId(), command.parentCategoryId(), parent == null ? null : parent.name(), command.name(), command.description(), command.type());
        ensureCategoryNameAvailable(category);
        Category saved = categoryRepository.save(category);
        recordAudit("CATEGORY_CREATED", null, saved, user);
        complete(claim, ResourceType.CATEGORY, saved.id());
        return toCategoryResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<CategoryResponse> listCategories(ListCategoriesQuery query) {
        accountAuthorizationService.requireActiveMember(query.accountId(), currentParticipantId());
        PageResponse<Category> page = categoryRepository.findAll(query);
        return new PageResponse<>(
                page.content().stream().map(this::toCategoryResponse).toList(),
                page.page(),
                page.size(),
                page.totalElements(),
                page.totalPages()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public CategoryResponse getCategory(Long accountId, Long categoryId) {
        accountAuthorizationService.requireActiveMember(accountId, currentParticipantId());
        return toCategoryResponse(findCategory(accountId, categoryId));
    }

    @Override
    @Transactional
    public CategoryResponse updateCategory(UpdateCategoryCommand command) {
        CurrentUser user = currentUser();
        accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), user.participantId());
        lockAccountWrite(command.accountId());
        Category category = findCategory(command.accountId(), command.categoryId());
        IdempotencyService.Claim claim = claim(IdempotentOperation.UPDATE_CATEGORY, command, command.accountId(), user);
        if (claim != null && claim.replay()) return toCategoryResponse(findCategory(command.accountId(), claim.resourceId()));
        Category before = category;
        if (command.type() != null && command.type() != category.type()) {
            throw new BusinessRuleViolationException("CATEGORY_TYPE_CHANGE_NOT_ALLOWED", "Category type cannot be changed.");
        }
        if (command.parentCategorySpecified() && !Objects.equals(command.parentCategoryId(), category.parentCategoryId())) {
            if (Objects.equals(command.parentCategoryId(), category.id())) {
                throw new BusinessRuleViolationException("CATEGORY_PARENT_SELF_REFERENCE", "A category cannot be its own parent.");
            }
            if (categoryRepository.existsChild(command.accountId(), category.id())) {
                throw new BusinessRuleViolationException("CATEGORY_PARENT_CHANGE_NOT_ALLOWED_AFTER_USE", "A category with children cannot change parent.");
            }
            if (categoryRepository.hasFinancialUse(command.accountId(), category.id())) {
                throw new BusinessRuleViolationException("CATEGORY_PARENT_CHANGE_NOT_ALLOWED_AFTER_USE", "A category with financial use cannot change parent.");
            }
            Category parent = validateParent(command.accountId(), command.parentCategoryId(), category.type());
            if (parent != null && categoryRepository.hasActiveDescendantBudget(command.accountId(), parent.id())) {
                throw new BusinessRuleViolationException("CATEGORY_PARENT_CHANGE_BUDGET_SCOPE_OVERLAP", "The new parent has an active descendants budget.");
            }
            category = Category.restore(category.id(), category.accountId(), command.parentCategoryId(), parent == null ? null : parent.name(), category.name(), category.description(), category.type(), category.status(), category.createdAt(), category.updatedAt());
        }
        Category updated = category.update(command.name(), command.description());
        ensureCategoryNameAvailableForUpdate(updated);
        Category saved = categoryRepository.save(updated);
        recordAudit("CATEGORY_UPDATED", before, saved, user);
        complete(claim, ResourceType.CATEGORY, saved.id());
        return toCategoryResponse(saved);
    }

    @Override
    @Transactional
    public void deactivateCategory(Long accountId, Long categoryId) {
        CurrentUser user = currentUser();
        accountAuthorizationService.requireActiveAdminForActiveAccount(accountId, user.participantId());
        lockAccountWrite(accountId);
        Category category = findCategory(accountId, categoryId);
        IdempotencyService.Claim claim = claim(IdempotentOperation.DEACTIVATE_CATEGORY, Map.of("categoryId", categoryId), accountId, user);
        if (claim != null && claim.replay()) return;
        if (categoryRepository.existsActiveChild(accountId, categoryId)) {
            throw new BusinessRuleViolationException("CATEGORY_HAS_ACTIVE_CHILDREN", "A category with active subcategories cannot be deactivated.");
        }
        Category saved = categoryRepository.save(category.deactivate());
        recordAudit("CATEGORY_DEACTIVATED", category, saved, user);
        complete(claim, ResourceType.CATEGORY, saved.id());
    }

    @Override
    @Transactional
    public PaymentMethodResponse createPaymentMethod(CreatePaymentMethodCommand command) {
        accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), currentParticipantId());
        PaymentMethod paymentMethod = PaymentMethod.create(command.accountId(), command.name(), command.description(), command.type());
        ensurePaymentMethodNameAvailable(paymentMethod);
        return toPaymentMethodResponse(paymentMethodRepository.save(paymentMethod));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<PaymentMethodResponse> listPaymentMethods(ListPaymentMethodsQuery query) {
        accountAuthorizationService.requireActiveMember(query.accountId(), currentParticipantId());
        PageResponse<PaymentMethod> page = paymentMethodRepository.findAll(query);
        return new PageResponse<>(
                page.content().stream().map(this::toPaymentMethodResponse).toList(),
                page.page(),
                page.size(),
                page.totalElements(),
                page.totalPages()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentMethodResponse getPaymentMethod(Long accountId, Long paymentMethodId) {
        accountAuthorizationService.requireActiveMember(accountId, currentParticipantId());
        return toPaymentMethodResponse(findPaymentMethod(accountId, paymentMethodId));
    }

    @Override
    @Transactional
    public PaymentMethodResponse updatePaymentMethod(UpdatePaymentMethodCommand command) {
        accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), currentParticipantId());
        PaymentMethod paymentMethod = findPaymentMethod(command.accountId(), command.paymentMethodId());
        if (command.type() != null && command.type() != paymentMethod.type()) {
            throw new BusinessRuleViolationException("PAYMENT_METHOD_TYPE_CHANGE_NOT_ALLOWED", "Payment method type cannot be changed.");
        }
        PaymentMethod updated = paymentMethod.update(command.name(), command.description());
        ensurePaymentMethodNameAvailableForUpdate(updated);
        return toPaymentMethodResponse(paymentMethodRepository.save(updated));
    }

    @Override
    @Transactional
    public void deactivatePaymentMethod(Long accountId, Long paymentMethodId) {
        accountAuthorizationService.requireActiveAdminForActiveAccount(accountId, currentParticipantId());
        PaymentMethod paymentMethod = findPaymentMethod(accountId, paymentMethodId);
        paymentMethodRepository.save(paymentMethod.deactivate());
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<CategoryValidationView> findCategoryForValidation(Long accountId, Long categoryId) {
        return categoryRepository.findByAccountIdAndId(accountId, categoryId)
                .map(category -> new CategoryValidationView(category.id(), category.accountId(), category.type(), category.status()));
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<CategoryValidationView> findCategoryForValidation(Long accountId, String normalizedName) {
        return categoryRepository.findByAccountIdAndNormalizedName(accountId, normalizedName)
                .map(category -> new CategoryValidationView(category.id(), category.accountId(), category.type(), category.status()));
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<PaymentMethodValidationView> findPaymentMethodForValidation(Long accountId, Long paymentMethodId) {
        return paymentMethodRepository.findByAccountIdAndId(accountId, paymentMethodId)
                .map(paymentMethod -> new PaymentMethodValidationView(paymentMethod.id(), paymentMethod.accountId(), paymentMethod.type(), paymentMethod.status()));
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<PaymentMethodValidationView> findPaymentMethodForValidation(Long accountId, String normalizedName) {
        return paymentMethodRepository.findByAccountIdAndNormalizedName(accountId, normalizedName)
                .map(paymentMethod -> new PaymentMethodValidationView(paymentMethod.id(), paymentMethod.accountId(), paymentMethod.type(), paymentMethod.status()));
    }

    private Long currentParticipantId() {
        return currentUser().participantId();
    }

    private CurrentUser currentUser() {
        return currentUserProvider.currentUser().filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }

    private void lockAccountWrite(Long accountId) {
        if (accountWriteLock != null) accountWriteLock.lockWrite(accountId);
    }

    private IdempotencyService.Claim claim(IdempotentOperation operation, Object request, Long accountId, CurrentUser user) {
        if (idempotency == null || RequestIdempotencyContext.key() == null) return null;
        return idempotency.claim(accountId, operation, RequestIdempotencyContext.key(), RequestHash.of(request), user.userId());
    }

    private void complete(IdempotencyService.Claim claim, ResourceType type, Long id) {
        if (claim != null) idempotency.complete(claim, type, id);
    }

    private void recordAudit(String type, Category before, Category after, CurrentUser user) {
        if (audit == null) return;
        audit.record(new AuditEvent(type, "CATEGORY", after.id(), after.accountId(), user.userId(), user.participantId(), Map.of(),
                before == null ? null : categorySnapshot(before), categorySnapshot(after)));
    }

    private static Map<String, Object> categorySnapshot(Category category) {
        return Map.of("id", category.id(), "name", category.name(), "type", category.type().name(),
                "parentCategoryId", category.parentCategoryId() == null ? "ROOT" : category.parentCategoryId(),
                "status", category.status().name());
    }

    private Category findCategory(Long accountId, Long categoryId) {
        return categoryRepository.findByAccountIdAndId(accountId, categoryId)
                .orElseThrow(() -> new NotFoundException("CATEGORY_NOT_FOUND", "Category was not found."));
    }

    private PaymentMethod findPaymentMethod(Long accountId, Long paymentMethodId) {
        return paymentMethodRepository.findByAccountIdAndId(accountId, paymentMethodId)
                .orElseThrow(() -> new NotFoundException("PAYMENT_METHOD_NOT_FOUND", "Payment method was not found."));
    }

    private void ensureCategoryNameAvailable(Category category) {
        if (categoryRepository.existsActiveSibling(category.accountId(), category.parentCategoryId(), category.type(), category.normalizedName())) {
            throw new BusinessRuleViolationException("CATEGORY_ALREADY_EXISTS", "Category already exists.");
        }
    }

    private void ensureCategoryNameAvailableForUpdate(Category category) {
        if (categoryRepository.existsActiveSiblingExcept(category.accountId(), category.parentCategoryId(), category.type(), category.normalizedName(), category.id())) {
            throw new BusinessRuleViolationException("CATEGORY_ALREADY_EXISTS", "Category already exists among siblings.");
        }
    }

    private Category validateParent(Long accountId, Long parentId, CategoryType type) {
        if (parentId == null) return null;
        Category parent = findCategory(accountId, parentId);
        if (parent.status() != CatalogStatus.ACTIVE) {
            throw new BusinessRuleViolationException("CATEGORY_PARENT_INACTIVE", "Parent category is inactive.");
        }
        if (parent.parentCategoryId() != null) {
            throw new BusinessRuleViolationException("CATEGORY_PARENT_MUST_BE_ROOT", "A subcategory cannot have children.");
        }
        if (parent.type() != type) {
            throw new BusinessRuleViolationException("CATEGORY_PARENT_TYPE_MISMATCH", "Parent and child category types must match.");
        }
        return parent;
    }

    private void ensurePaymentMethodNameAvailable(PaymentMethod paymentMethod) {
        if (paymentMethodRepository.existsActiveByAccountIdAndNormalizedName(paymentMethod.accountId(), paymentMethod.normalizedName())) {
            throw new BusinessRuleViolationException("PAYMENT_METHOD_ALREADY_EXISTS", "Payment method already exists.");
        }
    }

    private void ensurePaymentMethodNameAvailableForUpdate(PaymentMethod paymentMethod) {
        if (paymentMethodRepository.existsActiveByAccountIdAndNormalizedNameAndIdNot(
                paymentMethod.accountId(),
                paymentMethod.normalizedName(),
                paymentMethod.id()
        )) {
            throw new BusinessRuleViolationException("PAYMENT_METHOD_ALREADY_EXISTS", "Payment method already exists.");
        }
    }

    private CategoryResponse toCategoryResponse(Category category) {
        return new CategoryResponse(
                category.id(),
                category.accountId(),
                category.parentCategoryId(),
                category.parentCategoryName(),
                category.depth(),
                category.path(),
                category.name(),
                category.description(),
                category.type().name(),
                category.status().name(),
                category.createdAt(),
                category.updatedAt()
        );
    }

    private PaymentMethodResponse toPaymentMethodResponse(PaymentMethod paymentMethod) {
        return new PaymentMethodResponse(
                paymentMethod.id(),
                paymentMethod.accountId(),
                paymentMethod.name(),
                paymentMethod.description(),
                paymentMethod.type().name(),
                paymentMethod.status().name(),
                paymentMethod.createdAt(),
                paymentMethod.updatedAt()
        );
    }
}
