package com.easyfinance.assets.application.usecase;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.AssetRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.OwnershipRow;
import com.easyfinance.assets.application.response.AssetViews.AssetResult;
import com.easyfinance.assets.application.response.AssetViews.AssetView;
import com.easyfinance.assets.application.service.AssetAccess;
import com.easyfinance.assets.application.service.AssetAccess.Actor;
import com.easyfinance.assets.application.service.AssetAssembler;
import com.easyfinance.assets.application.service.AssetValidation;
import com.easyfinance.assets.domain.AssetKind;
import com.easyfinance.assets.domain.AssetRules;
import com.easyfinance.assets.domain.AssetScope;
import com.easyfinance.assets.domain.AssetState;
import com.easyfinance.funds.domain.Hashes;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Asset lifecycle: create (with its INITIAL ownership version), edit, archive / reopen, read. Lock order: account row FOR SHARE -> idempotency key -> asset FOR UPDATE.
 * Rejections write and audit nothing (the audit is the last statement). The value of an asset is never stored here: it is the last declared valuation x the ownership percent (see AssetValueMath).
 */
@Service
public class AssetUseCase {

    public record CreateAsset(String name, String kind, String scope, Long ownerParticipantId, LocalDate acquisitionDate, String acquisitionDatePrecision, BigDecimal declaredAcquisitionCost,
                              BigDecimal ownershipPercent, LocalDate ownershipEffectiveFrom, String notes, String idempotencyKey) {
    }

    /** Null fields stay untouched. */
    public record UpdateAsset(Long version, String name, String notes, LocalDate acquisitionDate, String acquisitionDatePrecision, BigDecimal declaredAcquisitionCost) {
    }

    private final LiquidityContext ctx;
    private final AssetAccess access;
    private final AssetRepositoryPort repository;
    private final AssetAssembler assembler;

    public AssetUseCase(LiquidityContext ctx, AssetAccess access, AssetRepositoryPort repository, AssetAssembler assembler) {
        this.ctx = ctx;
        this.access = access;
        this.repository = repository;
        this.assembler = assembler;
    }

    static AssetKind kind(String kind) {
        try {
            return AssetKind.valueOf(kind == null ? "" : kind.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BusinessRuleViolationException("ASSET_KIND_NOT_ALLOWED", "kind must be one of " + java.util.Arrays.toString(AssetKind.values()) + ": financial instruments and receivables are not assets.");
        }
    }

    private static AssetScope scope(String scope) {
        try {
            return AssetScope.valueOf(scope == null ? "" : scope.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BusinessRuleViolationException("ASSET_FIELDS_REQUIRED", "scope must be FAMILY or INDIVIDUAL.");
        }
    }

    private static String name(String name) {
        if (name == null || name.isBlank() || name.trim().length() > 150) {
            throw new BusinessRuleViolationException("ASSET_NAME_INVALID", "name is required (max 150 characters).");
        }
        return name.trim().replaceAll("\\s+", " ");
    }

    // ------------------------------------------------------------------------------------------------ create
    @Transactional
    public AssetResult create(Long accountId, CreateAsset c) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(c.idempotencyKey());
        String name = name(c.name());
        AssetKind kind = kind(c.kind());
        AssetScope scope = scope(c.scope());
        String notes = AssetValidation.optionalText(c.notes(), 1000, "ASSET_NOTES_INVALID", "notes");
        String precision = c.acquisitionDatePrecision() == null ? (c.acquisitionDate() == null ? "UNKNOWN" : "EXACT") : c.acquisitionDatePrecision().toUpperCase();
        if (!AssetRules.PRECISIONS.contains(precision) || ("UNKNOWN".equals(precision)) != (c.acquisitionDate() == null)) {
            throw new BusinessRuleViolationException("ASSET_ACQUISITION_DATE_INVALID", "acquisitionDatePrecision must be EXACT, MONTH or UNKNOWN, and UNKNOWN is the only one without acquisitionDate.");
        }
        if ("EXACT".equals(precision) && c.acquisitionDate().isAfter(ctx.today())) {
            throw new BusinessRuleViolationException("ASSET_ACQUISITION_DATE_INVALID", "An exact acquisitionDate cannot be after today (" + ctx.today() + ").");
        }
        BigDecimal declared = c.declaredAcquisitionCost() == null ? null : AssetValidation.money(c.declaredAcquisitionCost(), false, "ASSET_COST_INVALID", "declaredAcquisitionCost");
        BigDecimal percent = AssetValidation.percent(c.ownershipPercent() == null ? new BigDecimal("100") : c.ownershipPercent(), true, "ownershipPercent");
        LocalDate effective = AssetValidation.pastOrToday(c.ownershipEffectiveFrom() == null ? ctx.today() : c.ownershipEffectiveFrom(), ctx.today(), "ownershipEffectiveFrom");
        Long owner;
        if (scope == AssetScope.FAMILY) {
            if (c.ownerParticipantId() != null) {
                throw new BusinessRuleViolationException("ASSET_OWNER_INVALID", "A FAMILY asset has no owner.");
            }
            owner = null;
        } else {
            owner = c.ownerParticipantId() == null ? actor.participantId() : c.ownerParticipantId();
        }
        String hash = Hashes.sha256("asset|" + name.toLowerCase() + '|' + kind + '|' + scope + '|' + owner + '|' + c.acquisitionDate() + '|' + precision + '|' + declared + '|' + percent.toPlainString() + '|' + effective + '|'
                + (notes == null ? "" : notes));

        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "ASSET", key);
        AssetRow existing = repository.assetByKey(accountId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return new AssetResult(assembler.view(accountId, existing, ctx.today()), true);
        }
        if (!AssetRules.canManage(actor.admin(), actor.participantId(), scope, owner)) {
            throw new ForbiddenOperationException(AssetAccess.OPERATION_NOT_ALLOWED, "Only an administrator can create FAMILY assets or assets owned by another participant.");
        }
        if (owner != null && !repository.isActiveMember(accountId, owner)) {
            throw new BusinessRuleViolationException("ASSET_OWNER_INVALID", "ownerParticipantId must be an active participant of the account.");
        }
        String normalized = Hashes.normalizeName(name);
        if (repository.liveNameExists(accountId, normalized, null)) {
            throw new ConflictException("ASSET_NAME_EXISTS", "There is already an asset with that name.");
        }
        AssetRow created = repository.insertAsset(accountId, name, normalized, kind, scope, owner, c.acquisitionDate(), precision, declared, notes, key, hash, actor.userId());
        OwnershipRow initial = repository.insertOwnership(accountId, created.id(), effective, percent, "INITIAL", null, null, null, key, hash, actor.userId());
        ctx.audit("ASSET_CREATED", "ASSET", created.id(), accountId, map("kind", kind.name(), "scope", scope.name(), "ownershipVersionId", initial.id(), "ownershipPercent", percent, "effectiveFrom", effective), null, state(created));
        return new AssetResult(assembler.view(accountId, created, ctx.today()), false);
    }

    // ------------------------------------------------------------------------------------------------ update
    @Transactional
    public AssetResult update(Long accountId, Long assetId, UpdateAsset u) {
        Actor actor = access.writer(accountId);
        if (u.version() == null) {
            throw new BusinessRuleViolationException("ASSET_VERSION_REQUIRED", "version is required (optimistic concurrency).");
        }
        ctx.lockAccountShared(accountId);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        if (asset.state() == AssetState.ARCHIVED) {
            throw new BusinessRuleViolationException("ASSET_NOT_ACTIVE", "An archived asset cannot be modified: reopen it first.");
        }
        if (asset.version() != u.version()) {
            throw new ConflictException("ASSET_VERSION_CONFLICT", "The asset was modified by someone else (current version " + asset.version() + ").");
        }
        String name = u.name() == null ? asset.name() : name(u.name());
        String notes = u.notes() == null ? asset.notes() : AssetValidation.optionalText(u.notes(), 1000, "ASSET_NOTES_INVALID", "notes");
        BigDecimal declared = u.declaredAcquisitionCost() == null ? asset.declaredAcquisitionCost() : AssetValidation.money(u.declaredAcquisitionCost(), false, "ASSET_COST_INVALID", "declaredAcquisitionCost");
        LocalDate acqDate = asset.acquisitionDate();
        String precision = asset.acquisitionPrecision();
        if (u.acquisitionDate() != null || u.acquisitionDatePrecision() != null) {
            acqDate = u.acquisitionDate() != null ? u.acquisitionDate() : acqDate;
            if (u.acquisitionDatePrecision() != null) {
                precision = u.acquisitionDatePrecision().toUpperCase();
                if ("UNKNOWN".equals(precision)) {
                    acqDate = null;
                }
            } else if ("UNKNOWN".equals(precision)) {
                precision = "EXACT";
            }
            if (!AssetRules.PRECISIONS.contains(precision) || "UNKNOWN".equals(precision) != (acqDate == null)) {
                throw new BusinessRuleViolationException("ASSET_ACQUISITION_DATE_INVALID", "acquisitionDatePrecision must be EXACT, MONTH or UNKNOWN, and UNKNOWN is the only one without acquisitionDate.");
            }
            if ("EXACT".equals(precision) && acqDate.isAfter(ctx.today())) {
                throw new BusinessRuleViolationException("ASSET_ACQUISITION_DATE_INVALID", "An exact acquisitionDate cannot be after today (" + ctx.today() + ").");
            }
        }
        String normalized = Hashes.normalizeName(name);
        if (!name.equals(asset.name()) && repository.liveNameExists(accountId, normalized, assetId)) {
            throw new ConflictException("ASSET_NAME_EXISTS", "There is already an asset with that name.");
        }
        AssetRow next = new AssetRow(asset.id(), asset.accountId(), name, asset.kind(), asset.scope(), asset.ownerParticipantId(), acqDate, precision, declared, asset.state(), notes, asset.version(), asset.requestHash(),
                asset.createdAt(), asset.updatedAt());
        if (java.util.Objects.equals(name, asset.name()) && java.util.Objects.equals(notes, asset.notes()) && java.util.Objects.equals(acqDate, asset.acquisitionDate()) && precision.equals(asset.acquisitionPrecision())
                && cmp(declared, asset.declaredAcquisitionCost())) {
            return new AssetResult(assembler.view(accountId, asset, ctx.today()), false);
        }
        AssetRow saved = repository.saveAsset(next, normalized, actor.userId());
        ctx.audit("ASSET_UPDATED", "ASSET", assetId, accountId, map(), state(asset), state(saved));
        return new AssetResult(assembler.view(accountId, saved, ctx.today()), false);
    }

    private static boolean cmp(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    // ------------------------------------------------------------------------------------------------ archive / reopen
    /** An archived asset keeps its history (value history still counts) but cannot be written; it can only be archived when it carries no current value (DISPOSED or never valued). */
    @Transactional
    public AssetResult archive(Long accountId, Long assetId, Long version) {
        return changeState(accountId, assetId, version, true);
    }

    @Transactional
    public AssetResult reopen(Long accountId, Long assetId, Long version) {
        return changeState(accountId, assetId, version, false);
    }

    private AssetResult changeState(Long accountId, Long assetId, Long version, boolean archive) {
        Actor actor = access.writer(accountId);
        if (version == null) {
            throw new BusinessRuleViolationException("ASSET_VERSION_REQUIRED", "version is required (optimistic concurrency).");
        }
        ctx.lockAccountShared(accountId);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        if (archive == (asset.state() == AssetState.ARCHIVED)) {
            return new AssetResult(assembler.view(accountId, asset, ctx.today()), true);
        }
        if (asset.version() != version) {
            throw new ConflictException("ASSET_VERSION_CONFLICT", "The asset was modified by someone else (current version " + asset.version() + ").");
        }
        AssetState target;
        if (archive) {
            BigDecimal value = assembler.view(accountId, asset, ctx.today()).attributableValue();
            if (value != null && value.signum() > 0) {
                throw new BusinessRuleViolationException("ASSET_ARCHIVE_NOT_ALLOWED", "An asset that still carries value cannot be archived: dispose of it, or cancel its valuations, first.");
            }
            target = AssetState.ARCHIVED;
        } else {
            if (repository.liveNameExists(accountId, Hashes.normalizeName(asset.name()), assetId)) {
                throw new ConflictException("ASSET_NAME_EXISTS", "There is already an asset with that name.");
            }
            List<OwnershipRow> versions = repository.ownership(accountId, assetId, "ACTIVE");
            OwnershipRow current = versions.stream().filter(o -> !o.effectiveFrom().isAfter(ctx.today())).reduce((a, b) -> b).orElse(null);
            boolean disposed = current != null && current.percent().signum() == 0 && !repository.disposals(accountId, assetId, "ACTIVE").isEmpty();
            target = disposed ? AssetState.DISPOSED : AssetState.ACTIVE;
        }
        AssetRow saved = repository.saveAsset(new AssetRow(asset.id(), asset.accountId(), asset.name(), asset.kind(), asset.scope(), asset.ownerParticipantId(), asset.acquisitionDate(), asset.acquisitionPrecision(),
                asset.declaredAcquisitionCost(), target, asset.notes(), asset.version(), asset.requestHash(), asset.createdAt(), asset.updatedAt()), Hashes.normalizeName(asset.name()), actor.userId());
        ctx.audit(archive ? "ASSET_ARCHIVED" : "ASSET_REOPENED", "ASSET", assetId, accountId, map(), state(asset), state(saved));
        return new AssetResult(assembler.view(accountId, saved, ctx.today()), false);
    }

    // ------------------------------------------------------------------------------------------------ reads
    @Transactional(readOnly = true)
    public List<AssetView> list(Long accountId, String kind, String state, String scope) {
        access.reader(accountId);
        AssetState s = null;
        if (state != null) {
            try {
                s = AssetState.valueOf(state.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new BusinessRuleViolationException("ASSET_STATE_INVALID", "state must be ACTIVE, DISPOSED or ARCHIVED.");
            }
        }
        AssetScope sc = scope == null ? null : scope(scope);
        AssetKind k = kind == null ? null : kind(kind);
        return assembler.views(accountId, repository.listAssets(accountId, k, s, sc), ctx.today());
    }

    @Transactional(readOnly = true)
    public AssetView get(Long accountId, Long assetId) {
        access.reader(accountId);
        return assembler.view(accountId, access.visible(accountId, assetId), ctx.today());
    }

    static Map<String, Object> state(AssetRow a) {
        return map("name", a.name(), "kind", a.kind().name(), "scope", a.scope().name(), "ownerParticipantId", a.ownerParticipantId(), "state", a.state().name(), "acquisitionDate", a.acquisitionDate(),
                "acquisitionDatePrecision", a.acquisitionPrecision(), "declaredAcquisitionCost", a.declaredAcquisitionCost(), "version", a.version());
    }
}
