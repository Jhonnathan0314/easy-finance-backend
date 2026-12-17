package com.easyfinance.assets.application.usecase;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.AssetRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DebtLinkRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DebtRef;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DebtAllocationRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DisposalRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.OwnershipRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.ValuationRow;
import com.easyfinance.assets.application.response.AssetViews.AssetView;
import com.easyfinance.assets.application.response.AssetViews.DebtLinkResult;
import com.easyfinance.assets.application.response.AssetViews.DebtLinkView;
import com.easyfinance.assets.application.response.AssetViews.DebtAllocationOption;
import com.easyfinance.assets.application.response.AssetViews.OwnershipResult;
import com.easyfinance.assets.application.response.AssetViews.OwnershipView;
import com.easyfinance.assets.application.response.AssetViews.ValuationResult;
import com.easyfinance.assets.application.response.AssetViews.ValuationView;
import com.easyfinance.assets.application.service.AssetAccess;
import com.easyfinance.assets.application.service.AssetAccess.Actor;
import com.easyfinance.assets.application.service.AssetAssembler;
import com.easyfinance.assets.application.service.AssetMappers;
import com.easyfinance.assets.application.service.AssetValidation;
import com.easyfinance.assets.domain.AssetRules;
import com.easyfinance.assets.domain.AssetState;
import com.easyfinance.funds.domain.Hashes;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Declared valuations, versioned ownership and informative debt links of an asset. Records are immutable: they are only cancelled (with a reason) or replaced (cancel + new in one transaction).
 * Lock order: account FOR SHARE -> idempotency key -> asset FOR UPDATE -> debt FOR SHARE. History behind an ACTIVE disposal is frozen: records dated on or before it cannot be created, cancelled or replaced (409 ASSET_HAS_ACTIVE_DISPOSAL).
 */
@Service
public class AssetRecordsUseCase {

    public static final String HAS_DISPOSAL = "ASSET_HAS_ACTIVE_DISPOSAL";

    public record ValuationCommand(LocalDate valuationDate, BigDecimal amount, String method, String sourceNote, String reason, String idempotencyKey) {
    }

    public record OwnershipCommand(LocalDate effectiveFrom, BigDecimal percent, String reason, String idempotencyKey) {
    }

    private final LiquidityContext ctx;
    private final AssetAccess access;
    private final AssetRepositoryPort repository;
    private final AssetAssembler assembler;

    public AssetRecordsUseCase(LiquidityContext ctx, AssetAccess access, AssetRepositoryPort repository, AssetAssembler assembler) {
        this.ctx = ctx;
        this.access = access;
        this.repository = repository;
        this.assembler = assembler;
    }

    private AssetView view(Long accountId, Long assetId) {
        return assembler.view(accountId, repository.findAsset(accountId, assetId).orElseThrow(AssetAccess::notFound), ctx.today());
    }

    /** Latest date of an ACTIVE disposal of the asset (history up to it is frozen), or null. */
    private LocalDate frozenUntil(Long accountId, Long assetId) {
        return repository.disposals(accountId, assetId, "ACTIVE").stream().map(DisposalRow::date).max(LocalDate::compareTo).orElse(null);
    }

    private static void requireNotFrozen(LocalDate frozen, LocalDate... dates) {
        for (LocalDate d : dates) {
            if (frozen != null && d != null && !d.isAfter(frozen)) {
                throw new ConflictException(HAS_DISPOSAL, "The asset has an active disposal dated " + frozen + ": records dated on or before it cannot be created, cancelled or replaced. Cancel the disposal first.");
            }
        }
    }

    private static void requireWritable(AssetRow asset) {
        if (asset.state() == AssetState.ARCHIVED) {
            throw new BusinessRuleViolationException("ASSET_NOT_ACTIVE", "The asset is archived: reopen it to change it.");
        }
    }

    // ================================================================================================ valuations
    @Transactional
    public ValuationResult createValuation(Long accountId, Long assetId, ValuationCommand c) {
        return writeValuation(accountId, assetId, null, c);
    }

    @Transactional
    public ValuationResult replaceValuation(Long accountId, Long assetId, Long valuationId, ValuationCommand c) {
        return writeValuation(accountId, assetId, valuationId, c);
    }

    private ValuationResult writeValuation(Long accountId, Long assetId, Long replacedId, ValuationCommand c) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(c.idempotencyKey());
        LocalDate date = AssetValidation.pastOrToday(c.valuationDate(), ctx.today(), "valuationDate");
        BigDecimal amount = AssetValidation.money(c.amount(), false, "ASSET_VALUATION_AMOUNT_INVALID", "amount");
        String method = c.method() == null ? "" : c.method().trim().toUpperCase();
        if (!AssetRules.METHODS.contains(method)) {
            throw new BusinessRuleViolationException("ASSET_VALUATION_METHOD_INVALID", "method must be one of " + new java.util.TreeSet<>(AssetRules.METHODS) + ".");
        }
        String note = AssetValidation.optionalText(c.sourceNote(), 500, "ASSET_VALUATION_NOTE_INVALID", "sourceNote");
        String reason = AssetValidation.optionalText(c.reason(), 500, "ASSET_REASON_REQUIRED", "reason");
        if (replacedId != null && reason == null) {
            throw new BusinessRuleViolationException("ASSET_REASON_REQUIRED", "reason is required to replace a valuation.");
        }
        String hash = Hashes.sha256("valuation|" + assetId + '|' + replacedId + '|' + date + '|' + amount.toPlainString() + '|' + method + '|' + (note == null ? "" : note) + '|' + (reason == null ? "" : reason));

        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "ASSET_VALUATION:" + assetId, key);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        ValuationRow existing = repository.valuationByKey(accountId, assetId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return new ValuationResult(AssetMappers.valuation(existing), view(accountId, assetId), true);
        }
        requireWritable(asset);
        ValuationRow replaced = null;
        if (replacedId != null) {
            replaced = repository.findValuation(accountId, assetId, replacedId).orElseThrow(() -> new NotFoundException("ASSET_VALUATION_NOT_FOUND", "Valuation was not found."));
            if (!"ACTIVE".equals(replaced.status())) {
                throw new ConflictException("ASSET_RECORD_NOT_ACTIVE", "Only an ACTIVE valuation can be replaced.");
            }
        }
        requireNotFrozen(frozenUntil(accountId, assetId), date, replaced == null ? null : replaced.date());
        if (repository.ownership(accountId, assetId, "ACTIVE").stream().noneMatch(o -> !o.effectiveFrom().isAfter(date))) {
            throw new BusinessRuleViolationException("ASSET_OWNERSHIP_NOT_DEFINED", "The asset has no ownership version in force on " + date + ": register the ownership first.");
        }
        long replacedIdValue = replaced == null ? -1 : replaced.id();
        if (repository.valuations(accountId, assetId, "ACTIVE").stream().anyMatch(v -> v.date().equals(date) && v.id() != replacedIdValue)) {
            throw new ConflictException("ASSET_VALUATION_DATE_DUPLICATED", "There is already an ACTIVE valuation of this asset dated " + date + ": cancel or replace it.");
        }
        if (replaced != null) {
            repository.cancelValuation(accountId, replaced.id(), "Replaced: " + reason, actor.userId());
        }
        ValuationRow created = repository.insertValuation(accountId, assetId, date, amount, method, note, replacedId, key, hash, actor.userId());
        if (replaced != null) {
            ctx.audit("ASSET_VALUATION_REPLACED", "ASSET_VALUATION", created.id(), accountId, map("assetId", assetId, "replacedValuationId", replaced.id(), "reason", reason), valuationState(replaced), valuationState(created));
        } else {
            ctx.audit("ASSET_VALUATION_CREATED", "ASSET_VALUATION", created.id(), accountId, map("assetId", assetId), null, valuationState(created));
        }
        return new ValuationResult(AssetMappers.valuation(created), view(accountId, assetId), false);
    }

    @Transactional
    public ValuationResult cancelValuation(Long accountId, Long assetId, Long valuationId, String reasonText) {
        Actor actor = access.writer(accountId);
        String reason = AssetValidation.requiredReason(reasonText);
        ctx.lockAccountShared(accountId);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        ValuationRow v = repository.findValuation(accountId, assetId, valuationId).orElseThrow(() -> new NotFoundException("ASSET_VALUATION_NOT_FOUND", "Valuation was not found."));
        if ("CANCELLED".equals(v.status())) {
            return new ValuationResult(AssetMappers.valuation(v), view(accountId, assetId), true);
        }
        requireWritable(asset);
        requireNotFrozen(frozenUntil(accountId, assetId), v.date());
        repository.cancelValuation(accountId, valuationId, reason, actor.userId());
        ValuationRow cancelled = repository.findValuation(accountId, assetId, valuationId).orElseThrow();
        ctx.audit("ASSET_VALUATION_CANCELLED", "ASSET_VALUATION", valuationId, accountId, map("assetId", assetId, "reason", reason), valuationState(v), valuationState(cancelled));
        return new ValuationResult(AssetMappers.valuation(cancelled), view(accountId, assetId), false);
    }

    @Transactional(readOnly = true)
    public List<ValuationView> valuations(Long accountId, Long assetId, String status) {
        access.reader(accountId);
        access.visible(accountId, assetId);
        return repository.valuations(accountId, assetId, status(status)).stream().map(AssetMappers::valuation).toList();
    }

    private static String status(String status) {
        if (status == null) {
            return null;
        }
        String s = status.toUpperCase();
        if (!s.equals("ACTIVE") && !s.equals("CANCELLED")) {
            throw new BusinessRuleViolationException("ASSET_STATUS_INVALID", "status must be ACTIVE or CANCELLED.");
        }
        return s;
    }

    private static java.util.Map<String, Object> valuationState(ValuationRow v) {
        return map("valuationDate", v.date(), "amount", v.amount(), "method", v.method(), "status", v.status());
    }

    // ================================================================================================ ownership
    @Transactional
    public OwnershipResult createOwnership(Long accountId, Long assetId, OwnershipCommand c) {
        return writeOwnership(accountId, assetId, null, c);
    }

    @Transactional
    public OwnershipResult replaceOwnership(Long accountId, Long assetId, Long versionId, OwnershipCommand c) {
        return writeOwnership(accountId, assetId, versionId, c);
    }

    private OwnershipResult writeOwnership(Long accountId, Long assetId, Long replacedId, OwnershipCommand c) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(c.idempotencyKey());
        LocalDate from = AssetValidation.pastOrToday(c.effectiveFrom(), ctx.today(), "effectiveFrom");
        BigDecimal percent = AssetValidation.percent(c.percent(), false, "percent");
        String reason = AssetValidation.optionalText(c.reason(), 500, "ASSET_REASON_REQUIRED", "reason");
        if (replacedId != null && reason == null) {
            throw new BusinessRuleViolationException("ASSET_REASON_REQUIRED", "reason is required to replace an ownership version.");
        }
        String hash = Hashes.sha256("ownership|" + assetId + '|' + replacedId + '|' + from + '|' + percent.toPlainString() + '|' + (reason == null ? "" : reason));

        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "ASSET_OWNERSHIP:" + assetId, key);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        OwnershipRow existing = repository.ownershipByKey(accountId, assetId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return new OwnershipResult(AssetMappers.ownership(existing), view(accountId, assetId), true);
        }
        requireWritable(asset);
        OwnershipRow replaced = null;
        if (replacedId != null) {
            replaced = repository.findOwnership(accountId, assetId, replacedId).orElseThrow(() -> new NotFoundException("ASSET_OWNERSHIP_NOT_FOUND", "Ownership version was not found."));
            if (!"ACTIVE".equals(replaced.status())) {
                throw new ConflictException("ASSET_RECORD_NOT_ACTIVE", "Only an ACTIVE ownership version can be replaced.");
            }
            requireNotDisposalVersion(replaced);
        }
        requireNotFrozen(frozenUntil(accountId, assetId), from, replaced == null ? null : replaced.effectiveFrom());
        long replacedIdValue = replaced == null ? -1 : replaced.id();
        List<OwnershipRow> remaining = repository.ownership(accountId, assetId, "ACTIVE").stream().filter(o -> o.id() != replacedIdValue).toList();
        if (remaining.stream().anyMatch(o -> o.effectiveFrom().equals(from))) {
            throw new ConflictException("ASSET_OWNERSHIP_DATE_DUPLICATED", "There is already an ACTIVE ownership version effective " + from + ": cancel or replace it.");
        }
        List<LocalDate> dates = new java.util.ArrayList<>(remaining.stream().map(OwnershipRow::effectiveFrom).toList());
        dates.add(from);
        requireCoversValuations(accountId, assetId, dates);
        if (replaced != null) {
            repository.cancelOwnership(accountId, replaced.id(), "Replaced: " + reason, actor.userId());
        }
        String origin = replaced != null && "INITIAL".equals(replaced.origin()) ? "INITIAL" : "ADJUSTMENT";
        OwnershipRow created = repository.insertOwnership(accountId, assetId, from, percent, origin, null, reason, replacedId, key, hash, actor.userId());
        if (replaced != null) {
            ctx.audit("ASSET_OWNERSHIP_REPLACED", "ASSET_OWNERSHIP", created.id(), accountId, map("assetId", assetId, "replacedVersionId", replaced.id(), "reason", reason), ownershipState(replaced), ownershipState(created));
        } else {
            ctx.audit("ASSET_OWNERSHIP_ADJUSTED", "ASSET_OWNERSHIP", created.id(), accountId, map("assetId", assetId), null, ownershipState(created));
        }
        return new OwnershipResult(AssetMappers.ownership(created), view(accountId, assetId), false);
    }

    @Transactional
    public OwnershipResult cancelOwnership(Long accountId, Long assetId, Long versionId, String reasonText) {
        Actor actor = access.writer(accountId);
        String reason = AssetValidation.requiredReason(reasonText);
        ctx.lockAccountShared(accountId);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        OwnershipRow o = repository.findOwnership(accountId, assetId, versionId).orElseThrow(() -> new NotFoundException("ASSET_OWNERSHIP_NOT_FOUND", "Ownership version was not found."));
        if ("CANCELLED".equals(o.status())) {
            return new OwnershipResult(AssetMappers.ownership(o), view(accountId, assetId), true);
        }
        requireWritable(asset);
        requireNotDisposalVersion(o);
        requireNotFrozen(frozenUntil(accountId, assetId), o.effectiveFrom());
        requireCoversValuations(accountId, assetId, repository.ownership(accountId, assetId, "ACTIVE").stream().filter(x -> x.id() != versionId).map(OwnershipRow::effectiveFrom).toList());
        repository.cancelOwnership(accountId, versionId, reason, actor.userId());
        OwnershipRow cancelled = repository.findOwnership(accountId, assetId, versionId).orElseThrow();
        ctx.audit("ASSET_OWNERSHIP_CANCELLED", "ASSET_OWNERSHIP", versionId, accountId, map("assetId", assetId, "reason", reason), ownershipState(o), ownershipState(cancelled));
        return new OwnershipResult(AssetMappers.ownership(cancelled), view(accountId, assetId), false);
    }

    private static void requireNotDisposalVersion(OwnershipRow o) {
        if ("DISPOSAL".equals(o.origin())) {
            throw new BusinessRuleViolationException("OWNERSHIP_VERSION_MANAGED_BY_DISPOSAL", "This ownership version was created by a disposal: cancel the disposal instead.");
        }
    }

    /** Every ACTIVE valuation must keep an ownership version in force on its date. */
    private void requireCoversValuations(Long accountId, Long assetId, List<LocalDate> versionDates) {
        for (ValuationRow v : repository.valuations(accountId, assetId, "ACTIVE")) {
            if (versionDates.stream().noneMatch(d -> !d.isAfter(v.date()))) {
                throw new BusinessRuleViolationException("ASSET_OWNERSHIP_NOT_DEFINED", "The change would leave the valuation dated " + v.date() + " without an ownership version in force.");
            }
        }
    }

    @Transactional(readOnly = true)
    public List<OwnershipView> ownership(Long accountId, Long assetId, String status) {
        access.reader(accountId);
        access.visible(accountId, assetId);
        return repository.ownership(accountId, assetId, status(status)).stream().map(AssetMappers::ownership).toList();
    }

    private static java.util.Map<String, Object> ownershipState(OwnershipRow o) {
        return map("effectiveFrom", o.effectiveFrom(), "percent", o.percent(), "origin", o.origin(), "status", o.status());
    }

    // ================================================================================================ debt links
    @Transactional
    public DebtLinkResult createDebtLink(Long accountId, Long assetId, Long debtId, BigDecimal requestedPercent, String idempotencyKey) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(idempotencyKey);
        if (debtId == null) {
            throw new BusinessRuleViolationException("ASSET_DEBT_INVALID", "debtId is required.");
        }
        BigDecimal allocationPercent = allocationPercent(requestedPercent);
        String hash = Hashes.sha256("debtlink|" + assetId + '|' + debtId + '|' + allocationPercent.toPlainString());
        ctx.lockAccountExclusive(accountId);
        repository.lockIdempotencyKey(accountId, "ASSET_DEBT_LINK:" + assetId, key);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        DebtLinkRow existing = repository.debtLinkByKey(accountId, assetId, key).orElse(null);
        if (existing != null) {
            String legacyHash = Hashes.sha256("debtlink|" + assetId + '|' + debtId);
            boolean legacyReplay = existing.requestHash().equals(legacyHash) && allocationPercent.compareTo(BigDecimal.valueOf(100)) == 0;
            if (!existing.requestHash().equals(hash) && !legacyReplay) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return new DebtLinkResult(AssetMappers.debtLink(existing), view(accountId, assetId), true);
        }
        requireWritable(asset);
        DebtRef debt = repository.findDebt(accountId, debtId, true).filter(d -> !"CANCELLED".equals(d.state()))
                .orElseThrow(() -> new BusinessRuleViolationException("ASSET_DEBT_INVALID", "The debt does not exist in this account or is cancelled."));
        if (repository.debtLinks(accountId, assetId, "ACTIVE").stream().anyMatch(l -> l.debtId() == debt.id())) {
            throw new BusinessRuleViolationException("ASSET_DEBT_ALREADY_LINKED", "The debt already has an active link to this asset.");
        }
        requireAvailableAllocation(repository.activeDebtAllocationPercent(accountId, debt.id(), null), allocationPercent);
        DebtLinkRow created = repository.insertDebtLink(accountId, assetId, debt.id(), allocationPercent, key, hash, actor.userId());
        ctx.audit("ASSET_DEBT_LINKED", "ASSET_DEBT_LINK", created.id(), accountId, map("assetId", assetId, "debtId", debt.id()), null, map("status", created.status(), "allocationPercent", allocationPercent));
        return new DebtLinkResult(AssetMappers.debtLink(created), view(accountId, assetId), false);
    }

    @Transactional
    public DebtLinkResult replaceDebtLink(Long accountId, Long assetId, Long linkId, Long debtId, BigDecimal requestedPercent, String reasonText, String idempotencyKey) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(idempotencyKey);
        String reason = AssetValidation.requiredReason(reasonText);
        BigDecimal allocationPercent = allocationPercent(requestedPercent);
        String hash = Hashes.sha256("debtlink-replace|" + assetId + '|' + linkId + '|' + debtId + '|' + allocationPercent.toPlainString() + '|' + reason);
        ctx.lockAccountExclusive(accountId);
        repository.lockIdempotencyKey(accountId, "ASSET_DEBT_LINK:" + assetId, key);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        DebtLinkRow replay = repository.debtLinkByKey(accountId, assetId, key).orElse(null);
        if (replay != null) {
            if (!replay.requestHash().equals(hash)) throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            return new DebtLinkResult(AssetMappers.debtLink(replay), view(accountId, assetId), true);
        }
        requireWritable(asset);
        DebtLinkRow current = repository.findDebtLink(accountId, assetId, linkId).filter(l -> "ACTIVE".equals(l.status()))
                .orElseThrow(() -> new NotFoundException("ASSET_DEBT_LINK_NOT_FOUND", "Active debt link was not found."));
        DebtRef debt = repository.findDebt(accountId, debtId, true).filter(d -> d.id() == current.debtId() && !"CANCELLED".equals(d.state()))
                .orElseThrow(() -> new BusinessRuleViolationException("ASSET_DEBT_INVALID", "The replacement must keep the linked debt."));
        requireAvailableAllocation(repository.activeDebtAllocationPercent(accountId, debt.id(), current.id()), allocationPercent);
        repository.cancelDebtLink(accountId, current.id(), reason, actor.userId());
        DebtLinkRow created = repository.insertDebtLink(accountId, assetId, debt.id(), allocationPercent, key, hash, actor.userId());
        ctx.audit("ASSET_DEBT_LINK_REPLACED", "ASSET_DEBT_LINK", created.id(), accountId, map("assetId", assetId, "debtId", debt.id(), "reason", reason), map("status", current.status(), "allocationPercent", current.allocationPercent()), map("status", created.status(), "allocationPercent", allocationPercent));
        return new DebtLinkResult(AssetMappers.debtLink(created), view(accountId, assetId), false);
    }

    private static BigDecimal allocationPercent(BigDecimal value) {
        BigDecimal percent = value == null ? BigDecimal.valueOf(100) : value;
        if (percent.signum() <= 0 || percent.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new BusinessRuleViolationException("ASSET_DEBT_ALLOCATION_INVALID", "The allocation percentage must be greater than 0 and no more than 100.");
        }
        return percent.setScale(9, RoundingMode.HALF_UP).stripTrailingZeros();
    }

    private static void requireAvailableAllocation(BigDecimal used, BigDecimal requested) {
        if (used.add(requested).compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new BusinessRuleViolationException("ASSET_DEBT_ALLOCATION_EXCEEDS_100", "The active allocations of this debt cannot exceed 100%.");
        }
    }

    @Transactional
    public DebtLinkResult cancelDebtLink(Long accountId, Long assetId, Long linkId, String reasonText) {
        Actor actor = access.writer(accountId);
        String reason = AssetValidation.requiredReason(reasonText);
        ctx.lockAccountShared(accountId);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        DebtLinkRow l = repository.findDebtLink(accountId, assetId, linkId).orElseThrow(() -> new NotFoundException("ASSET_DEBT_LINK_NOT_FOUND", "Debt link was not found."));
        if ("CANCELLED".equals(l.status())) {
            return new DebtLinkResult(AssetMappers.debtLink(l), view(accountId, assetId), true);
        }
        requireWritable(asset);
        repository.cancelDebtLink(accountId, linkId, reason, actor.userId());
        DebtLinkRow cancelled = repository.findDebtLink(accountId, assetId, linkId).orElseThrow();
        ctx.audit("ASSET_DEBT_LINK_CANCELLED", "ASSET_DEBT_LINK", linkId, accountId, map("assetId", assetId, "debtId", l.debtId(), "reason", reason), map("status", l.status()), map("status", cancelled.status()));
        return new DebtLinkResult(AssetMappers.debtLink(cancelled), view(accountId, assetId), false);
    }

    @Transactional(readOnly = true)
    public List<DebtLinkView> debtLinks(Long accountId, Long assetId, String status) {
        access.reader(accountId);
        access.visible(accountId, assetId);
        return repository.debtLinks(accountId, assetId, status(status)).stream().map(AssetMappers::debtLink).toList();
    }

    @Transactional(readOnly = true)
    public List<DebtAllocationOption> debtAllocationOptions(Long accountId, Long excludingAssetId) {
        access.reader(accountId);
        return repository.debtAllocationOptions(accountId, excludingAssetId).stream().map(d -> {
            BigDecimal available = BigDecimal.valueOf(100).subtract(d.allocatedPercent());
            return new DebtAllocationOption(d.id(), d.name(), d.state(), d.total(), d.remaining(), d.allocatedPercent(), available,
                    d.total().multiply(available).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
        }).filter(d -> d.availablePercent().signum() > 0).toList();
    }
}
