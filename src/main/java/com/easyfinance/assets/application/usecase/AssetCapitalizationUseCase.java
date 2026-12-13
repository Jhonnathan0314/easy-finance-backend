package com.easyfinance.assets.application.usecase;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.AssetRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.CapitalizationRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DisposalRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.ExpenseRef;
import com.easyfinance.assets.application.response.AssetViews.AssetView;
import com.easyfinance.assets.application.response.AssetViews.CapitalizationCandidateView;
import com.easyfinance.assets.application.response.AssetViews.CapitalizationResult;
import com.easyfinance.assets.application.response.AssetViews.CapitalizationView;
import com.easyfinance.assets.application.service.AssetAccess;
import com.easyfinance.assets.application.service.AssetAccess.Actor;
import com.easyfinance.assets.application.service.AssetAssembler;
import com.easyfinance.assets.application.service.AssetMappers;
import com.easyfinance.assets.application.service.AssetValidation;
import com.easyfinance.assets.domain.AssetRules;
import com.easyfinance.assets.domain.AssetState;
import com.easyfinance.funds.domain.Hashes;
import com.easyfinance.liquidity.application.response.LiquidityViews.PageView;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Capitalizations: the user decides, expense by expense, that part of an existing expense is the ACQUISITION or an IMPROVEMENT of an asset (consumption is reclassified by reference in v_financial_events_v3)
 * or MAINTENANCE (only associates: consumption is untouched). Nothing here creates an expense or moves money, and nothing changes the VALUE of the asset (only declared valuations do).
 * Lock order: account FOR SHARE -> idempotency key -> asset FOR UPDATE -> expense FOR UPDATE. The reclassifying treatments are mutually exclusive with money-lent references and card classifications / refunds
 * over the same expense (accumulated, under the expense lock; the other writers apply the same rule through their own guards).
 */
@Service
public class AssetCapitalizationUseCase {

    public record CapitalizationCommand(String treatment, Long expenseId, BigDecimal amount, String reason, String idempotencyKey) {
    }

    private final LiquidityContext ctx;
    private final AssetAccess access;
    private final AssetRepositoryPort repository;
    private final AssetAssembler assembler;

    public AssetCapitalizationUseCase(LiquidityContext ctx, AssetAccess access, AssetRepositoryPort repository, AssetAssembler assembler) {
        this.ctx = ctx;
        this.access = access;
        this.repository = repository;
        this.assembler = assembler;
    }

    private AssetView view(Long accountId, Long assetId) {
        return assembler.view(accountId, repository.findAsset(accountId, assetId).orElseThrow(AssetAccess::notFound), ctx.today());
    }

    @Transactional
    public CapitalizationResult create(Long accountId, Long assetId, CapitalizationCommand c) {
        return write(accountId, assetId, null, c, null);
    }

    @Transactional
    public CapitalizationResult replace(Long accountId, Long assetId, Long capitalizationId, CapitalizationCommand c) {
        return write(accountId, assetId, capitalizationId, c, c.reason());
    }

    private CapitalizationResult write(Long accountId, Long assetId, Long replacedId, CapitalizationCommand c, String replaceReason) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(c.idempotencyKey());
        String treatment = c.treatment() == null ? "" : c.treatment().trim().toUpperCase();
        if (!AssetRules.TREATMENTS.contains(treatment)) {
            throw new BusinessRuleViolationException("CAPITALIZATION_TREATMENT_INVALID", "treatment must be ACQUISITION, IMPROVEMENT or MAINTENANCE.");
        }
        if (c.expenseId() == null) {
            throw new BusinessRuleViolationException("CAPITALIZATION_EXPENSE_NOT_ELIGIBLE", "expenseId is required.");
        }
        BigDecimal amount = AssetValidation.money(c.amount(), true, "CAPITALIZATION_AMOUNT_INVALID", "amount");
        String reason = AssetValidation.optionalText(c.reason(), 500, "ASSET_REASON_REQUIRED", "reason");
        if (replacedId != null && reason == null) {
            throw new BusinessRuleViolationException("ASSET_REASON_REQUIRED", "reason is required to replace a capitalization.");
        }
        String hash = Hashes.sha256("cap|" + assetId + '|' + replacedId + '|' + treatment + '|' + c.expenseId() + '|' + amount.toPlainString() + '|' + (reason == null ? "" : reason));

        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "ASSET_CAP:" + assetId, key);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        CapitalizationRow existing = repository.capitalizationByKey(accountId, assetId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return new CapitalizationResult(AssetMappers.capitalization(existing), view(accountId, assetId), true);
        }
        if (asset.state() != AssetState.ACTIVE) {
            throw new BusinessRuleViolationException("ASSET_NOT_ACTIVE", "The asset is " + asset.state() + ": only an ACTIVE asset can receive capitalizations.");
        }
        CapitalizationRow replaced = null;
        if (replacedId != null) {
            replaced = repository.findCapitalization(accountId, assetId, replacedId).orElseThrow(() -> new NotFoundException("ASSET_CAPITALIZATION_NOT_FOUND", "Capitalization was not found."));
            if (!"ACTIVE".equals(replaced.status())) {
                throw new ConflictException("ASSET_RECORD_NOT_ACTIVE", "Only an ACTIVE capitalization can be replaced.");
            }
            requireNotFrozen(accountId, assetId, replaced.date());
        }
        ExpenseRef expense = repository.findExpense(accountId, c.expenseId(), true).filter(ExpenseRef::eligible)
                .orElseThrow(() -> new BusinessRuleViolationException("CAPITALIZATION_EXPENSE_NOT_ELIGIBLE",
                        "The expense does not exist in this account or is not eligible: it must be ACTIVE, simple or installment, and not generated by / reconciled with a debt payment."));
        if (!actor.admin() && expense.participantId() != actor.participantId()) {
            throw new ForbiddenOperationException(AssetAccess.OPERATION_NOT_ALLOWED, "A member can only capitalize its own expenses.");
        }
        requireNotFrozen(accountId, assetId, expense.date());
        Long excluded = replaced == null ? null : replaced.id();
        if (amount.compareTo(expense.effective()) > 0) {
            throw new BusinessRuleViolationException("CAPITALIZATION_EXCEEDS_RECORD", "The amount exceeds the effective amount of the expense (" + expense.effective().toPlainString() + ").");
        }
        if (AssetRules.reclassifies(treatment)) {
            BigDecimal classified = repository.expenseClassified(accountId, expense.id(), excluded);
            if (classified.add(amount).compareTo(expense.effective()) > 0) {
                throw new BusinessRuleViolationException("CAPITALIZATION_EXPENSE_ALREADY_CLASSIFIED", "The expense has an effective amount of " + expense.effective().toPlainString() + ", of which " + classified.toPlainString()
                        + " is already reclassified (capitalizations, money lent, card classifications or refunds); this capitalization adds " + amount.toPlainString() + ".");
            }
        }
        if (replaced != null) {
            repository.cancelCapitalization(accountId, replaced.id(), "Replaced: " + replaceReason, actor.userId());
        }
        CapitalizationRow created = repository.insertCapitalization(accountId, assetId, treatment, expense.id(), amount, expense.date(), reason, replacedId, key, hash, actor.userId());
        if (replaced != null) {
            ctx.audit("ASSET_CAPITALIZATION_REPLACED", "ASSET_CAPITALIZATION", created.id(), accountId, map("assetId", assetId, "replacedCapitalizationId", replaced.id(), "reason", replaceReason), state(replaced), state(created));
        } else {
            ctx.audit("ASSET_CAPITALIZED", "ASSET_CAPITALIZATION", created.id(), accountId, map("assetId", assetId, "treatment", treatment, "expenseId", expense.id()), null, state(created));
        }
        return new CapitalizationResult(AssetMappers.capitalization(created), view(accountId, assetId), false);
    }

    private void requireNotFrozen(Long accountId, Long assetId, LocalDate date) {
        LocalDate frozen = repository.disposals(accountId, assetId, "ACTIVE").stream().map(DisposalRow::date).max(LocalDate::compareTo).orElse(null);
        if (frozen != null && !date.isAfter(frozen)) {
            throw new ConflictException(AssetRecordsUseCase.HAS_DISPOSAL, "The asset has an active disposal dated " + frozen + ": capitalizations dated on or before it cannot be cancelled or replaced. Cancel the disposal first.");
        }
    }

    @Transactional
    public CapitalizationResult cancel(Long accountId, Long assetId, Long capitalizationId, String reasonText) {
        Actor actor = access.writer(accountId);
        String reason = AssetValidation.requiredReason(reasonText);
        ctx.lockAccountShared(accountId);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        CapitalizationRow cap = repository.findCapitalization(accountId, assetId, capitalizationId).orElseThrow(() -> new NotFoundException("ASSET_CAPITALIZATION_NOT_FOUND", "Capitalization was not found."));
        if ("CANCELLED".equals(cap.status())) {
            return new CapitalizationResult(AssetMappers.capitalization(cap), view(accountId, assetId), true);
        }
        if (asset.state() == AssetState.ARCHIVED) {
            throw new BusinessRuleViolationException("ASSET_NOT_ACTIVE", "The asset is archived: reopen it to change it.");
        }
        requireNotFrozen(accountId, assetId, cap.date());
        repository.cancelCapitalization(accountId, capitalizationId, reason, actor.userId());
        CapitalizationRow cancelled = repository.findCapitalization(accountId, assetId, capitalizationId).orElseThrow();
        ctx.audit("ASSET_CAPITALIZATION_CANCELLED", "ASSET_CAPITALIZATION", capitalizationId, accountId, map("assetId", assetId, "reason", reason), state(cap), state(cancelled));
        return new CapitalizationResult(AssetMappers.capitalization(cancelled), view(accountId, assetId), false);
    }

    @Transactional(readOnly = true)
    public List<CapitalizationView> list(Long accountId, Long assetId, String status) {
        access.reader(accountId);
        access.visible(accountId, assetId);
        String s = status == null ? null : status.toUpperCase();
        if (s != null && !s.equals("ACTIVE") && !s.equals("CANCELLED")) {
            throw new BusinessRuleViolationException("ASSET_STATUS_INVALID", "status must be ACTIVE or CANCELLED.");
        }
        return repository.capitalizations(accountId, assetId, s).stream().map(AssetMappers::capitalization).toList();
    }

    /** Read-only: eligible expenses with what is still unclassified. Never reclassifies anything. */
    @Transactional(readOnly = true)
    public PageView<CapitalizationCandidateView> candidates(Long accountId, LocalDate from, LocalDate to, BigDecimal minAmount, Long categoryId, int page, int size) {
        access.reader(accountId);
        if (page < 0 || size < 1 || size > 200) {
            throw new BusinessRuleViolationException("PAGINATION_INVALID", "page must be >= 0 and size between 1 and 200.");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new BusinessRuleViolationException("DATE_RANGE_INVALID", "from cannot be after to.");
        }
        if (minAmount != null && minAmount.signum() < 0) {
            throw new BusinessRuleViolationException("CAPITALIZATION_AMOUNT_INVALID", "minAmount cannot be negative.");
        }
        List<CapitalizationCandidateView> content = repository.candidates(accountId, from, to, minAmount, categoryId, page, size).stream()
                .map(c -> new CapitalizationCandidateView(c.expenseId(), c.date(), c.description(), c.amount(), c.effective(), c.unclassified(), c.associated(), c.categoryId(), c.paymentMethodId(), c.participantId(), c.expenseType()))
                .toList();
        long total = repository.countCandidates(accountId, from, to, minAmount, categoryId);
        return new PageView<>(content, page, size, total, (int) Math.ceil(total / (double) size));
    }

    private static java.util.Map<String, Object> state(CapitalizationRow c) {
        return map("treatment", c.treatment(), "expenseId", c.expenseId(), "amount", c.amount(), "capitalizationDate", c.date(), "status", c.status());
    }
}
