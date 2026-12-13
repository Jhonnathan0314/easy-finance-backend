package com.easyfinance.assets.application.usecase;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.AssetRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DisposalIncomeRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DisposalRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.IncomeRef;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.OwnershipRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.ValuationRow;
import com.easyfinance.assets.application.response.AssetViews.AssetView;
import com.easyfinance.assets.application.response.AssetViews.DisposalResult;
import com.easyfinance.assets.application.response.AssetViews.DisposalView;
import com.easyfinance.assets.application.service.AssetAccess;
import com.easyfinance.assets.application.service.AssetAccess.Actor;
import com.easyfinance.assets.application.service.AssetAssembler;
import com.easyfinance.assets.application.service.AssetMappers;
import com.easyfinance.assets.application.service.AssetValidation;
import com.easyfinance.assets.domain.AssetState;
import com.easyfinance.assets.domain.AssetValueMath;
import com.easyfinance.funds.domain.Hashes;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.infrastructure.cashreference.CashReferenceMath;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Sale (total or partial) of an asset. A disposal REFERENCES existing incomes (it never creates income or cash): their referenced part stops being operating income and becomes sale proceeds in v_financial_events_v3.
 * carryingValue = last declared valuation on or before the sale x disposed percent, FROZEN at registration; recovery = min(proceeds, carrying); gainLoss = proceeds - carrying. A partial sale creates an ownership version
 * (origin DISPOSAL); the asset becomes DISPOSED only when the percent reaches 0. Lock order: account FOR SHARE -> idempotency key -> asset FOR UPDATE -> incomes FOR UPDATE ordered by id.
 */
@Service
public class AssetDisposalUseCase {

    public record IncomeShare(Long incomeId, BigDecimal amount) {
    }

    public record DisposalCommand(LocalDate disposalDate, BigDecimal disposedPercent, List<IncomeShare> incomes, String notes, String idempotencyKey) {
    }

    private final LiquidityContext ctx;
    private final AssetAccess access;
    private final AssetRepositoryPort repository;
    private final AssetAssembler assembler;

    public AssetDisposalUseCase(LiquidityContext ctx, AssetAccess access, AssetRepositoryPort repository, AssetAssembler assembler) {
        this.ctx = ctx;
        this.access = access;
        this.repository = repository;
        this.assembler = assembler;
    }

    private AssetView view(Long accountId, Long assetId) {
        return assembler.view(accountId, repository.findAsset(accountId, assetId).orElseThrow(AssetAccess::notFound), ctx.today());
    }

    private DisposalView mapped(Long accountId, DisposalRow d) {
        return AssetMappers.disposal(d, repository.disposalIncomes(accountId, List.of(d.id())));
    }

    @Transactional
    public DisposalResult create(Long accountId, Long assetId, DisposalCommand c) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(c.idempotencyKey());
        LocalDate date = AssetValidation.pastOrToday(c.disposalDate(), ctx.today(), "disposalDate");
        BigDecimal disposed = AssetValidation.percent(c.disposedPercent(), true, "disposedPercent");
        String notes = AssetValidation.optionalText(c.notes(), 500, "ASSET_NOTES_INVALID", "notes");
        if (c.incomes() == null || c.incomes().isEmpty()) {
            throw new BusinessRuleViolationException("DISPOSAL_PROCEEDS_NOT_FULLY_REFERENCED", "A disposal must reference at least one existing income (the proceeds are the sum of the referenced incomes).");
        }
        TreeMap<Long, BigDecimal> shares = new TreeMap<>();
        for (IncomeShare s : c.incomes()) {
            if (s == null || s.incomeId() == null) {
                throw new BusinessRuleViolationException("DISPOSAL_PROCEEDS_NOT_FULLY_REFERENCED", "incomeId is required in every income of the disposal.");
            }
            if (shares.put(s.incomeId(), AssetValidation.money(s.amount(), true, "DISPOSAL_INCOME_AMOUNT_INVALID", "income amount")) != null) {
                throw new BusinessRuleViolationException("DISPOSAL_INCOMES_INVALID", "An income can only appear once in a disposal.");
            }
        }
        String hash = Hashes.sha256("disposal|" + assetId + '|' + date + '|' + disposed.toPlainString() + '|' + shares + '|' + (notes == null ? "" : notes));

        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "ASSET_DISPOSAL:" + assetId, key);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        DisposalRow existing = repository.disposalByKey(accountId, assetId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return new DisposalResult(mapped(accountId, existing), view(accountId, assetId), true);
        }
        if (asset.state() != AssetState.ACTIVE) {
            throw new BusinessRuleViolationException("ASSET_NOT_ACTIVE", "The asset is " + asset.state() + ": only an ACTIVE asset can be disposed of.");
        }
        List<OwnershipRow> versions = repository.ownership(accountId, assetId, "ACTIVE");
        LocalDate lastChange = versions.stream().map(OwnershipRow::effectiveFrom).max(LocalDate::compareTo).orElse(null);
        if (lastChange != null && !date.isAfter(lastChange)) {
            throw new BusinessRuleViolationException("DISPOSAL_DATE_CONFLICT", "The disposal date must be after the latest ownership change of the asset (" + lastChange + ").");
        }
        OwnershipRow current = versions.stream().filter(o -> !o.effectiveFrom().isAfter(date)).max(Comparator.comparing(OwnershipRow::effectiveFrom)).orElseThrow(
                () -> new BusinessRuleViolationException("ASSET_OWNERSHIP_NOT_DEFINED", "The asset has no ownership version in force on " + date + "."));
        if (disposed.compareTo(current.percent()) > 0) {
            throw new BusinessRuleViolationException("DISPOSAL_PERCENT_EXCEEDS_OWNERSHIP", "disposedPercent (" + disposed.toPlainString() + ") exceeds the ownership in force (" + current.percent().toPlainString() + ").");
        }
        ValuationRow valuation = repository.valuations(accountId, assetId, "ACTIVE").stream().filter(v -> !v.date().isAfter(date)).max(Comparator.comparing(ValuationRow::date))
                .orElseThrow(() -> new BusinessRuleViolationException("DISPOSAL_REQUIRES_VALUATION", "The asset needs a declared valuation on or before " + date + ": a value is never invented."));
        BigDecimal proceeds = BigDecimal.ZERO;
        for (var e : shares.entrySet()) {
            IncomeRef income = repository.findIncome(accountId, e.getKey(), true).filter(i -> "ACTIVE".equals(i.status()))
                    .orElseThrow(() -> new BusinessRuleViolationException("DISPOSAL_PROCEEDS_NOT_FULLY_REFERENCED", "Income " + e.getKey() + " does not exist in this account or is not active."));
            BigDecimal classified = repository.incomeClassified(accountId, income.id(), null);
            if (!CashReferenceMath.fits(income.amount(), classified, e.getValue())) {
                throw new BusinessRuleViolationException("CASH_REFERENCE_EXCEEDS_RECORD", "Income " + income.id() + " has an amount of " + income.amount().toPlainString() + ", of which " + classified.toPlainString()
                        + " is already referenced by other active records; this disposal adds " + e.getValue().toPlainString() + ".");
            }
            proceeds = proceeds.add(e.getValue());
        }
        BigDecimal carrying = AssetValueMath.carryingValue(valuation.amount(), disposed);
        BigDecimal recovery = AssetValueMath.recoveryOfValue(proceeds, carrying);
        BigDecimal gainLoss = AssetValueMath.gainLoss(proceeds, carrying);
        DisposalRow created = repository.insertDisposal(accountId, assetId, date, current.percent(), disposed, valuation.id(), valuation.amount(), carrying, proceeds, recovery, gainLoss, notes, key, hash, actor.userId());
        for (var e : shares.entrySet()) {
            repository.insertDisposalIncome(accountId, created.id(), e.getKey(), e.getValue());
        }
        BigDecimal remaining = current.percent().subtract(disposed);
        repository.insertOwnership(accountId, assetId, date, remaining, "DISPOSAL", created.id(), "Disposal " + created.id(), null, "disposal:" + created.id(), hash, actor.userId());
        if (remaining.signum() == 0) {
            repository.saveAsset(withState(asset, AssetState.DISPOSED), com.easyfinance.funds.domain.Hashes.normalizeName(asset.name()), actor.userId());
        }
        ctx.audit("ASSET_DISPOSED", "ASSET_DISPOSAL", created.id(), accountId, map("assetId", assetId, "incomeIds", new ArrayList<>(shares.keySet()), "remainingPercent", remaining), null, state(created));
        return new DisposalResult(mapped(accountId, created), view(accountId, assetId), false);
    }

    private static AssetRow withState(AssetRow a, AssetState state) {
        return new AssetRow(a.id(), a.accountId(), a.name(), a.kind(), a.scope(), a.ownerParticipantId(), a.acquisitionDate(), a.acquisitionPrecision(), a.declaredAcquisitionCost(), state, a.notes(), a.version(),
                a.requestHash(), a.createdAt(), a.updatedAt());
    }

    /** Frees the incomes and removes the DISPOSAL ownership version. A later ACTIVE disposal must be cancelled first (its percentBefore depends on this one). */
    @Transactional
    public DisposalResult cancel(Long accountId, Long assetId, Long disposalId, String reasonText) {
        Actor actor = access.writer(accountId);
        String reason = AssetValidation.requiredReason(reasonText);
        ctx.lockAccountShared(accountId);
        AssetRow asset = access.locked(accountId, assetId);
        AssetAccess.requireManage(actor, asset);
        DisposalRow d = repository.findDisposal(accountId, assetId, disposalId).orElseThrow(() -> new NotFoundException("ASSET_DISPOSAL_NOT_FOUND", "Disposal was not found."));
        if ("CANCELLED".equals(d.status())) {
            return new DisposalResult(mapped(accountId, d), view(accountId, assetId), true);
        }
        if (asset.state() == AssetState.ARCHIVED) {
            throw new BusinessRuleViolationException("ASSET_NOT_ACTIVE", "The asset is archived: reopen it to change it.");
        }
        if (repository.disposals(accountId, assetId, "ACTIVE").stream().anyMatch(o -> o.id() != d.id() && (o.date().isAfter(d.date()) || (o.date().equals(d.date()) && o.id() > d.id())))) {
            throw new ConflictException(AssetRecordsUseCase.HAS_DISPOSAL, "A later disposal of this asset is active: cancel it first.");
        }
        repository.cancelDisposal(accountId, disposalId, reason, actor.userId());
        for (OwnershipRow o : repository.ownership(accountId, assetId, "ACTIVE")) {
            if (Objects.equals(o.disposalId(), disposalId)) {
                repository.cancelOwnership(accountId, o.id(), "Disposal " + disposalId + " cancelled", actor.userId());
            }
        }
        if (asset.state() == AssetState.DISPOSED) {
            repository.saveAsset(withState(asset, AssetState.ACTIVE), com.easyfinance.funds.domain.Hashes.normalizeName(asset.name()), actor.userId());
        }
        DisposalRow cancelled = repository.findDisposal(accountId, assetId, disposalId).orElseThrow();
        ctx.audit("ASSET_DISPOSAL_CANCELLED", "ASSET_DISPOSAL", disposalId, accountId, map("assetId", assetId, "reason", reason), state(d), state(cancelled));
        return new DisposalResult(mapped(accountId, cancelled), view(accountId, assetId), false);
    }

    @Transactional(readOnly = true)
    public List<DisposalView> list(Long accountId, Long assetId, String status) {
        access.reader(accountId);
        access.visible(accountId, assetId);
        String s = status == null ? null : status.toUpperCase();
        if (s != null && !s.equals("ACTIVE") && !s.equals("CANCELLED")) {
            throw new BusinessRuleViolationException("ASSET_STATUS_INVALID", "status must be ACTIVE or CANCELLED.");
        }
        List<DisposalRow> rows = repository.disposals(accountId, assetId, s);
        List<DisposalIncomeRow> incomes = repository.disposalIncomes(accountId, rows.stream().map(DisposalRow::id).toList());
        return rows.stream().map(r -> AssetMappers.disposal(r, incomes)).toList();
    }

    private static java.util.Map<String, Object> state(DisposalRow d) {
        return map("disposalDate", d.date(), "disposedPercent", d.disposedPercent(), "carryingValue", d.carryingValue(), "proceedsAmount", d.proceeds(), "gainLoss", d.gainLoss(), "status", d.status());
    }
}
