package com.easyfinance.liquidity.application.usecase;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.CreateTransfer;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.Transfers;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.TransferRow;
import com.easyfinance.liquidity.application.response.LiquidityViews.PageView;
import com.easyfinance.liquidity.application.response.LiquidityViews.TransferView;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.liquidity.domain.ReconciliationRules;
import com.easyfinance.liquidity.domain.TransferRules;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Transfers between financial accounts (R3). No expense/income is created. The kind is derived (ASSET_TRANSFER / LIABILITY_PAYMENT). ADMIN: any pair; MEMBER: only between
 * accounts it owns. Idempotent by idempotencyKey. Locks: account FOR SHARE -> key -> both financial account rows by ascending id (serialises with opening balances and cancellations).
 */
@Service
public class TransferUseCase implements Transfers {

    private static final Set<String> KINDS = Set.of("ASSET_TRANSFER", "LIABILITY_PAYMENT");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "CANCELLED");

    private final LiquidityContext ctx;
    private final LiquidityRepositoryPort repository;
    private com.easyfinance.shared.application.FundReferenceGuardPort fundGuard;

    /** EF-10: a transfer that active fund contributions reference cannot be cancelled. Absent in plain unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFundGuard(com.easyfinance.shared.application.FundReferenceGuardPort fundGuard) {
        this.fundGuard = fundGuard;
    }

    public TransferUseCase(LiquidityContext ctx, LiquidityRepositoryPort repository) {
        this.ctx = ctx;
        this.repository = repository;
    }

    @Override
    @Transactional
    public TransferView create(Long accountId, CreateTransfer command) {
        var user = ctx.user();
        AccountAccess access = ctx.writer(accountId);
        String key = LiquidityContext.requireKey(command.idempotencyKey());
        if (command.fromFinancialAccountId() == null || command.toFinancialAccountId() == null || command.transferDate() == null) {
            throw new BusinessRuleViolationException("TRANSFER_FIELDS_REQUIRED", "fromFinancialAccountId, toFinancialAccountId and transferDate are required.");
        }
        BigDecimal amount = LiquidityContext.scale2(command.amount(), "TRANSFER_AMOUNT_INVALID", "amount must be greater than zero with at most 2 decimals.");
        if (amount.signum() <= 0) {
            throw new BusinessRuleViolationException("TRANSFER_AMOUNT_INVALID", "amount must be greater than zero.");
        }
        if (command.fromFinancialAccountId().equals(command.toFinancialAccountId())) {
            throw new BusinessRuleViolationException("TRANSFER_SAME_ACCOUNT", "The source and destination of a transfer must differ.");
        }
        String description = command.description() == null || command.description().isBlank() ? null : command.description().trim();
        String hash = ReconciliationRules.sha256("transfer|" + command.fromFinancialAccountId() + '|' + command.toFinancialAccountId() + '|' + amount.toPlainString() + '|'
                + command.transferDate() + '|' + (description == null ? "" : description));

        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "TRANSFER", key);
        repository.lockFinancialAccounts(accountId, List.of(command.fromFinancialAccountId(), command.toFinancialAccountId()));
        TransferRow existing = repository.transferByKey(accountId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return view(existing, true);
        }
        FaRow from = repository.findFinancialAccount(accountId, command.fromFinancialAccountId()).orElseThrow(FinancialAccountUseCase::notFound);
        FaRow to = repository.findFinancialAccount(accountId, command.toFinancialAccountId()).orElseThrow(FinancialAccountUseCase::notFound);
        requireMayTransfer(access, from, to, "TRANSFER_NOT_ALLOWED");
        if (command.transferDate().isAfter(ctx.today())) {
            throw new BusinessRuleViolationException("TRANSFER_DATE_IN_FUTURE", "The transfer date cannot be after today (" + ctx.today() + ").");
        }
        TransferRules.Derived derived = TransferRules.derive(from.kind(), to.kind());
        if (!"ACTIVE".equals(from.status()) || !"ACTIVE".equals(to.status())) {
            throw new BusinessRuleViolationException("TRANSFER_ACCOUNT_INACTIVE", "Both financial accounts must be active.");
        }
        for (FaRow fa : List.of(from, to)) {
            OpeningRow opening = repository.activeOpening(accountId, fa.id())
                    .orElseThrow(() -> new BusinessRuleViolationException("TRANSFER_ACCOUNT_NOT_INITIALIZED", "Financial account '" + fa.name() + "' has no opening balance."));
            if (!command.transferDate().isAfter(opening.balanceDate())) {
                throw new BusinessRuleViolationException("TRANSFER_BEFORE_OPENING", "The transfer date must be after the opening balance date of '" + fa.name() + "' (" + opening.balanceDate() + ").");
            }
        }
        TransferRow created = repository.insertTransfer(accountId, from.id(), to.id(), amount, command.transferDate(), derived.kind().name(), derived.subtype(), description, key, hash, user.userId());
        ctx.audit("ACCOUNT_TRANSFER_CREATED", "ACCOUNT_TRANSFER", created.id(), accountId, map("kind", created.kind(), "subtype", created.subtype()), null, state(created));
        return view(created, false);
    }

    @Override
    @Transactional(readOnly = true)
    public PageView<TransferView> list(Long accountId, LocalDate from, LocalDate to, Long financialAccountId, String kind, String status, int page, int size) {
        ctx.reader(accountId);
        if (page < 0 || size < 1 || size > 200) {
            throw new BusinessRuleViolationException("PAGINATION_INVALID", "page must be >= 0 and size between 1 and 200.");
        }
        if (kind != null && !KINDS.contains(kind)) {
            throw new BusinessRuleViolationException("TRANSFER_KIND_INVALID", "kind must be ASSET_TRANSFER or LIABILITY_PAYMENT.");
        }
        if (status != null && !STATUSES.contains(status)) {
            throw new BusinessRuleViolationException("TRANSFER_STATUS_INVALID", "status must be ACTIVE or CANCELLED.");
        }
        List<TransferView> content = repository.listTransfers(accountId, from, to, financialAccountId, kind, status, page, size).stream().map(r -> view(r, false)).toList();
        long total = repository.countTransfers(accountId, from, to, financialAccountId, kind, status);
        return new PageView<>(content, page, size, total, (int) Math.ceil(total / (double) size));
    }

    @Override
    @Transactional
    public TransferView cancel(Long accountId, Long transferId, String reason) {
        var user = ctx.user();
        AccountAccess access = ctx.writer(accountId);
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new BusinessRuleViolationException("TRANSFER_CANCEL_REASON_REQUIRED", "reason is required (max 500 characters).");
        }
        ctx.lockAccountShared(accountId);
        TransferRow probe = repository.findTransfer(accountId, transferId).orElseThrow(() -> new NotFoundException("TRANSFER_NOT_FOUND", "Transfer was not found."));
        repository.lockFinancialAccounts(accountId, List.of(probe.fromId(), probe.toId()));
        TransferRow transfer = repository.findTransfer(accountId, transferId).orElseThrow(() -> new NotFoundException("TRANSFER_NOT_FOUND", "Transfer was not found."));
        FaRow from = repository.findFinancialAccount(accountId, transfer.fromId()).orElseThrow(FinancialAccountUseCase::notFound);
        FaRow to = repository.findFinancialAccount(accountId, transfer.toId()).orElseThrow(FinancialAccountUseCase::notFound);
        requireMayTransfer(access, from, to, "TRANSFER_CANCEL_NOT_ALLOWED");
        if ("CANCELLED".equals(transfer.status())) {
            return view(transfer, true);
        }
        if (fundGuard != null) {
            fundGuard.requireTransferNotReferenced(accountId, transferId);
        }
        repository.cancelTransfer(accountId, transferId, reason.trim(), user.userId());
        TransferRow cancelled = repository.findTransfer(accountId, transferId).orElseThrow();
        ctx.audit("ACCOUNT_TRANSFER_CANCELLED", "ACCOUNT_TRANSFER", transferId, accountId, map("reason", reason.trim()), state(transfer), state(cancelled));
        return view(cancelled, false);
    }

    private static void requireMayTransfer(AccountAccess access, FaRow from, FaRow to, String code) {
        if (access.membership().role() == AccountParticipantRole.ACCOUNT_ADMIN) {
            return;
        }
        Long me = access.membership().participantId();
        if (!me.equals(from.ownerParticipantId()) || !me.equals(to.ownerParticipantId())) {
            throw new ForbiddenOperationException(code, "A member can only operate transfers between financial accounts it owns.");
        }
    }

    private static java.util.Map<String, Object> state(TransferRow r) {
        return map("fromFinancialAccountId", r.fromId(), "toFinancialAccountId", r.toId(), "amount", r.amount(), "transferDate", r.date(), "status", r.status());
    }

    private static TransferView view(TransferRow r, boolean replayed) {
        return new TransferView(r.id(), r.fromId(), r.toId(), r.amount(), r.date(), r.kind(), r.subtype(), r.description(), r.status(), r.cancelReason(), r.createdAt(), replayed);
    }
}
