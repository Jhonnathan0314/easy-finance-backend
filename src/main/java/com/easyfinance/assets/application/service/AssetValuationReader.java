package com.easyfinance.assets.application.service;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.AssetRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.CapitalizationRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.LinkedDebtRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.OwnershipRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.ValuationRow;
import com.easyfinance.assets.application.service.AssetAssembler.Computed;
import com.easyfinance.assets.domain.AssetValueMath;
import com.easyfinance.assets.domain.AssetValueMath.Decomposition;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Read-only reader of the value of the non-financial assets of an account at a date (and of how that value changed between two dates). The ONLY source of the asset component of the net worth
 * and of the additive EF-12 fields of EF-09: it composes nothing else and stores nothing. Pure reads.
 */
@Service
public class AssetValuationReader {

    /** One asset at a date. linkedDebtId / linkedDebtRemaining: the informative debt link and the principal of that debt AT the date (null without link). */
    public record Point(AssetRow asset, Computed computed, Long linkedDebtId, BigDecimal linkedDebtRemaining) {
        public BigDecimal attributable() {
            return computed.value().attributable();
        }
    }

    public record AssetChange(AssetRow asset, Decomposition parts) {
    }

    public record Changes(Decomposition total, List<AssetChange> assets) {
    }

    private final AssetRepositoryPort repository;

    public AssetValuationReader(AssetRepositoryPort repository) {
        this.repository = repository;
    }

    /** Every asset of the account (archived ones too: their history still counts) at the date. */
    public List<Point> at(long accountId, LocalDate asOf) {
        List<AssetRow> assets = repository.listAssetsAnyState(accountId);
        Map<Long, List<ValuationRow>> vals = repository.activeValuationsByAsset(accountId);
        Map<Long, List<OwnershipRow>> owns = repository.activeOwnershipByAsset(accountId);
        Map<Long, List<CapitalizationRow>> caps = repository.activeCapitalizationsByAsset(accountId);
        Map<Long, List<LinkedDebtRow>> linkedDebts = repository.activeLinkedDebtsByAsset(accountId);
        Map<Long, BigDecimal> debts = linkedDebts.isEmpty() ? Map.of() : repository.debtPrincipalAt(accountId, asOf);
        List<Point> out = new ArrayList<>();
        for (AssetRow a : assets) {
            Computed c = AssetAssembler.compute(a, vals.getOrDefault(a.id(), List.of()), owns.getOrDefault(a.id(), List.of()), caps.getOrDefault(a.id(), List.of()), asOf);
            List<LinkedDebtRow> rows = linkedDebts.getOrDefault(a.id(), List.of());
            Long firstDebt = rows.isEmpty() ? null : rows.getFirst().id();
            BigDecimal pending = rows.isEmpty() ? null : AssetDebtBalance.pending(rows.stream().map(row -> new LinkedDebtRow(row.id(), row.name(), row.state(), row.total(),
                    debts.getOrDefault(row.id(), row.remaining()), row.capitalMovementPrincipal(), row.capitalMovementCount())).toList());
            out.add(new Point(a, c, firstDebt, pending));
        }
        return out;
    }

    /** Sum of the attributable value of the recognized assets (the NOT_RECOGNIZED ones are excluded, never zero). */
    public static BigDecimal total(List<Point> points) {
        BigDecimal total = BigDecimal.ZERO;
        for (Point p : points) {
            if (p.attributable() != null) {
                total = total.add(p.attributable());
            }
        }
        return total;
    }

    /** Change of the attributable value in (after, to], split by cause; the parts add up exactly to total(at(to)) - total(at(after)). */
    public Changes changes(long accountId, LocalDate after, LocalDate to) {
        List<AssetRow> assets = repository.listAssetsAnyState(accountId);
        Map<Long, List<ValuationRow>> vals = repository.activeValuationsByAsset(accountId);
        Map<Long, List<OwnershipRow>> owns = repository.activeOwnershipByAsset(accountId);
        Decomposition total = Decomposition.zero();
        List<AssetChange> out = new ArrayList<>();
        for (AssetRow a : assets) {
            Decomposition d = AssetValueMath.decompose(
                    vals.getOrDefault(a.id(), List.of()).stream().map(v -> new AssetValueMath.Valuation(v.id(), v.date(), v.amount(), v.method())).toList(),
                    owns.getOrDefault(a.id(), List.of()).stream().map(o -> new AssetValueMath.Ownership(o.id(), o.effectiveFrom(), o.percent(), o.origin())).toList(), after, to);
            if (d.total().signum() != 0 || d.recognition().signum() != 0 || d.revaluation().signum() != 0 || d.ownershipAdjustment().signum() != 0 || d.disposal().signum() != 0) {
                out.add(new AssetChange(a, d));
            }
            total = total.plus(d);
        }
        return new Changes(total, out);
    }

    public boolean anyAsset(long accountId) {
        return repository.anyAsset(accountId);
    }

    /** True when at least one asset is recognized (has a valuation and an ownership in force) at the date. */
    public static boolean anyRecognized(List<Point> points) {
        return points.stream().anyMatch(p -> p.computed().value().recognized());
    }
}
