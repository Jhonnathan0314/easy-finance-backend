package com.easyfinance.expenses.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.catalogs.application.port.in.GetCategoryPort;
import com.easyfinance.catalogs.application.port.in.CatalogValidationPort;
import com.easyfinance.catalogs.application.validation.PaymentMethodValidationView;
import com.easyfinance.catalogs.domain.model.CatalogStatus;
import com.easyfinance.catalogs.domain.model.PaymentMethodType;
import com.easyfinance.expenses.application.command.CreditCardClosingCommand;
import com.easyfinance.expenses.application.port.in.ConfirmCreditCardClosingPort;
import com.easyfinance.expenses.application.port.in.PreviewCreditCardClosingPort;
import com.easyfinance.expenses.application.port.out.ExpenseRepositoryPort;
import com.easyfinance.expenses.application.query.CreditCardClosingQuery;
import com.easyfinance.expenses.application.response.CreditCardClosingCategoryItem;
import com.easyfinance.expenses.application.response.CreditCardClosingPreviewResponse;
import com.easyfinance.expenses.application.response.CreditCardClosingResultResponse;
import com.easyfinance.expenses.application.response.ExpenseResponse;
import com.easyfinance.expenses.domain.model.Expense;
import com.easyfinance.expenses.domain.model.ExpensePaymentState;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import com.easyfinance.liquidity.domain.FinancialAccountKind;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class CreditCardClosingUseCase implements PreviewCreditCardClosingPort, ConfirmCreditCardClosingPort {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final CatalogValidationPort catalogValidationPort;
    private final GetCategoryPort getCategoryPort;
    private final ExpenseRepositoryPort expenseRepository;
    private final JdbcTemplate jdbc;
    private com.easyfinance.shared.application.CardClosingOverlapPort overlapPort;

    /** EF-11: only adds the CLOSING_OVERLAPS_STATEMENT warning; the closing itself is unchanged. Absent in plain unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOverlapPort(com.easyfinance.shared.application.CardClosingOverlapPort overlapPort) {
        this.overlapPort = overlapPort;
    }

    private List<String> overlapWarnings(CreditCardClosingCommand command) {
        return overlapPort == null ? List.of() : overlapPort.warnings(command.accountId(), command.paymentMethodId(), command.from(), command.to());
    }

    public CreditCardClosingUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            CatalogValidationPort catalogValidationPort,
            GetCategoryPort getCategoryPort,
            ExpenseRepositoryPort expenseRepository
    ) {
        this(currentUserProvider, accountAuthorizationService, catalogValidationPort, getCategoryPort, expenseRepository, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public CreditCardClosingUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            CatalogValidationPort catalogValidationPort,
            GetCategoryPort getCategoryPort,
            ExpenseRepositoryPort expenseRepository,
            JdbcTemplate jdbc
    ) {
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.catalogValidationPort = catalogValidationPort;
        this.getCategoryPort = getCategoryPort;
        this.expenseRepository = expenseRepository;
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true)
    public CreditCardClosingPreviewResponse previewClosing(CreditCardClosingCommand command) {
        CurrentUser currentUser = currentUser();
        accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), currentUser.participantId());
        validateCreditCardPaymentMethod(command.accountId(), command.paymentMethodId());
        List<Expense> eligible = expenseRepository.findEligibleForClosing(toQuery(command));
        return buildPreview(command, eligible);
    }

    @Override
    @Transactional
    public CreditCardClosingResultResponse confirmClosing(CreditCardClosingCommand command) {
        CurrentUser currentUser = currentUser();
        accountAuthorizationService.requireActiveAdminForActiveAccount(command.accountId(), currentUser.participantId());
        validateCreditCardPaymentMethod(command.accountId(), command.paymentMethodId());
        CreditCardClosingQuery closingQuery = toQuery(command);
        String settlementKey = settlementKey(command);
        if (command.sourceFinancialAccountId() != null && jdbc != null) {
            if (command.targetState() != ExpensePaymentState.PAID || command.settlementDate() == null) {
                throw new BusinessRuleViolationException("CARD_SETTLEMENT_DATE_REQUIRED", "La fecha efectiva del pago es obligatoria cuando se registra una cuenta de origen.");
            }
            jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('card-settlement:' || ?::text || ':' || ?, 0))", rs -> {}, command.accountId(), settlementKey);
            var replay = jdbc.query("SELECT amount, payment_method_id, settlement_date, request_hash FROM card_settlements WHERE account_id=? AND idempotency_key=? AND status='ACTIVE'",
                    (rs, n) -> new SettlementReplay(rs.getBigDecimal("amount"), rs.getLong("payment_method_id"), rs.getObject("settlement_date", LocalDate.class), rs.getString("request_hash")), command.accountId(), settlementKey)
                    .stream().findFirst();
            if (replay.isPresent()) {
                if (!replay.get().requestHash().equals(settlementHash(command))) {
                    throw new BusinessRuleViolationException("IDEMPOTENCY_KEY_REUSED", "The idempotency key was already used with different card-closing parameters.");
                }
                return new CreditCardClosingResultResponse(replay.get().paymentMethodId(), command.from(), command.to(), replay.get().amount(), 0, command.targetState(), overlapWarnings(command));
            }
            validateSettlementAccount(command.accountId(), command.sourceFinancialAccountId());
        }
        List<Long> candidateIds = expenseRepository.findEligibleForClosing(closingQuery).stream()
                .filter(expense -> command.expenseIds() == null || command.expenseIds().contains(expense.id()))
                .map(Expense::id)
                .toList();
        // EF-03: lock the candidates and re-check eligibility so a record reconciled (or otherwise changed)
        // concurrently is never overwritten by a stale state change.
        List<Expense> eligible = expenseRepository.findEligibleForClosingForUpdate(closingQuery, candidateIds);
        if (eligible.isEmpty()) {
            throw new BusinessRuleViolationException("CREDIT_CARD_CLOSING_EMPTY", "There are no expenses to close in the selected range.");
        }
        List<Expense> updated = eligible.stream().map(expense -> expense.changePaymentState(command.targetState())).toList();
        List<Expense> saved = expenseRepository.saveAll(updated);
        BigDecimal total = saved.stream().map(expense -> expense.amount().amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (command.sourceFinancialAccountId() != null && jdbc != null && command.targetState() == ExpensePaymentState.PAID) {
            jdbc.update("INSERT INTO card_settlements(account_id,financial_account_id,payment_method_id,settlement_date,amount,idempotency_key,request_hash) VALUES(?,?,?,?,?,?,?)",
                    command.accountId(), command.sourceFinancialAccountId(), command.paymentMethodId(), java.sql.Date.valueOf(command.settlementDate()), total, settlementKey, settlementHash(command));
        }
        return new CreditCardClosingResultResponse(command.paymentMethodId(), command.from(), command.to(), total, saved.size(), command.targetState(), overlapWarnings(command));
    }

    private void validateSettlementAccount(Long accountId, Long financialAccountId) {
        var row = jdbc.query("SELECT kind,status FROM financial_accounts WHERE account_id=? AND id=?", (rs,n) -> new AccountKind(rs.getString("kind"), rs.getString("status")), accountId, financialAccountId)
                .stream().findFirst().orElseThrow(() -> new NotFoundException("FINANCIAL_ACCOUNT_NOT_FOUND", "The source financial account was not found."));
        if (!"ACTIVE".equals(row.status()) || FinancialAccountKind.valueOf(row.kind()) == FinancialAccountKind.CREDIT_CARD) {
            throw new BusinessRuleViolationException("CARD_SETTLEMENT_SOURCE_INVALID", "The source account must be an active bank, wallet or cash account.");
        }
    }

    private static String settlementKey(CreditCardClosingCommand command) {
        if (command.idempotencyKey() != null && !command.idempotencyKey().isBlank()) return command.idempotencyKey();
        return "closing-" + command.paymentMethodId() + "-" + command.from() + "-" + command.to() + "-" + (command.expenseIds() == null ? "range" : command.expenseIds().toString()) + "-" + command.sourceFinancialAccountId();
    }

    private static String settlementHash(CreditCardClosingCommand command) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((command.paymentMethodId() + "|" + command.from() + "|" + command.to() + "|" + command.categoryIds() + "|" + command.expenseIds() + "|" + command.sourceFinancialAccountId() + "|" + command.settlementDate() + "|" + command.targetState()).getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : digest) out.append(String.format("%02x", b));
            return out.toString();
        } catch (Exception ex) { throw new IllegalStateException(ex); }
    }

    private record AccountKind(String kind, String status) {}
    private record SettlementReplay(BigDecimal amount, Long paymentMethodId, LocalDate date, String requestHash) {}

    private CurrentUser currentUser() {
        return currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }

    private void validateCreditCardPaymentMethod(Long accountId, Long paymentMethodId) {
        if (paymentMethodId == null) {
            throw new BusinessRuleViolationException("EXPENSE_PAYMENT_METHOD_REQUIRED", "Expense payment method is required.");
        }
        PaymentMethodValidationView paymentMethod = catalogValidationPort.findPaymentMethodForValidation(accountId, paymentMethodId)
                .orElseThrow(() -> new NotFoundException("EXPENSE_PAYMENT_METHOD_NOT_FOUND", "Expense payment method was not found."));
        if (paymentMethod.status() != CatalogStatus.ACTIVE) {
            throw new BusinessRuleViolationException("EXPENSE_PAYMENT_METHOD_INACTIVE", "Expense payment method is inactive.");
        }
        if (paymentMethod.type() != PaymentMethodType.CREDIT_CARD) {
            throw new BusinessRuleViolationException("CREDIT_CARD_CLOSING_INVALID_PAYMENT_METHOD", "Payment method must be a credit card.");
        }
    }

    private static CreditCardClosingQuery toQuery(CreditCardClosingCommand command) {
        return new CreditCardClosingQuery(command.accountId(), command.paymentMethodId(), command.from(), command.to(), command.categoryIds(), command.targetState());
    }

    private CreditCardClosingPreviewResponse buildPreview(CreditCardClosingCommand command, List<Expense> eligible) {
        Map<Long, List<Expense>> byCategory = eligible.stream().collect(Collectors.groupingBy(Expense::categoryId));
        List<CreditCardClosingCategoryItem> items = byCategory.entrySet().stream()
                .map(entry -> {
                    String categoryName = getCategoryPort.getCategory(command.accountId(), entry.getKey()).name();
                    BigDecimal amount = entry.getValue().stream().map(expense -> expense.amount().amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
                    return new CreditCardClosingCategoryItem(entry.getKey(), categoryName, amount, entry.getValue().size());
                })
                .sorted(Comparator.comparing(CreditCardClosingCategoryItem::amount).reversed())
                .toList();
        BigDecimal total = eligible.stream().map(expense -> expense.amount().amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
        List<ExpenseResponse> expenseResponses = eligible.stream()
                .sorted(Comparator.comparing(Expense::expenseDate))
                .map(CreditCardClosingUseCase::toResponse)
                .toList();
        return new CreditCardClosingPreviewResponse(command.paymentMethodId(), command.from(), command.to(), total, eligible.size(), items, expenseResponses, overlapWarnings(command));
    }

    private static ExpenseResponse toResponse(Expense expense) {
        return new ExpenseResponse(
                expense.id(),
                expense.accountId(),
                expense.categoryId(),
                expense.paymentMethodId(),
                expense.participantId(),
                expense.description(),
                expense.amount().amount(),
                expense.amount().currency().name(),
                expense.expenseDate(),
                expense.paymentState().name(),
                expense.status().name(),
                expense.expenseType().name(),
                expense.sourceType().name(),
                expense.sourceDebtPaymentId(),
                expense.sourceDebtId(),
                expense.createdAt(),
                expense.updatedAt()
        );
    }
}
