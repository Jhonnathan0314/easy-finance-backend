package com.easyfinance.assets.application.service;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.AssetRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.CapitalizationRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DebtLinkRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DebtRef;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.LinkedDebtRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.OwnershipRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.ValuationRow;
import com.easyfinance.assets.application.response.AssetViews.AcquisitionCost;
import com.easyfinance.assets.application.response.AssetViews.AssetView;
import com.easyfinance.assets.application.response.AssetViews.CommercialValue;
import com.easyfinance.assets.application.response.AssetViews.LinkedDebt;
import com.easyfinance.assets.domain.AssetState;
import com.easyfinance.assets.domain.AssetValueMath;
import com.easyfinance.assets.domain.AssetValueMath.Value;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Builds the AssetView from the ACTIVE valuations / ownership versions / capitalizations at a date. The value math lives in {@link AssetValueMath}; nothing is stored. */
@Service
public class AssetAssembler {

    public static final String RECOGNIZED = "RECOGNIZED";
    public static final String NOT_RECOGNIZED = "NOT_RECOGNIZED";
    public static final String DISPOSED = "DISPOSED";

    /** Figures of one asset at a date (shared with the net worth reader). */
    public record Computed(Value value, BigDecimal acquisitionCost, String acquisitionBasis, BigDecimal improvements, BigDecimal costBasis, BigDecimal improvementsSinceValuation,
                           BigDecimal investmentNotYetValued, String recognition, BigDecimal percent) {
    }

    private final AssetRepositoryPort repository;

    public AssetAssembler(AssetRepositoryPort repository) {
        this.repository = repository;
    }

    public static Computed compute(AssetRow asset, List<ValuationRow> valuations, List<OwnershipRow> versions, List<CapitalizationRow> capitalizations, LocalDate asOf) {
        List<AssetValueMath.Valuation> vals = valuations.stream().map(v -> new AssetValueMath.Valuation(v.id(), v.date(), v.amount(), v.method())).toList();
        List<AssetValueMath.Ownership> owns = versions.stream().map(o -> new AssetValueMath.Ownership(o.id(), o.effectiveFrom(), o.percent(), o.origin())).toList();
        Value value = AssetValueMath.valueAt(vals, owns, asOf);
        List<CapitalizationRow> caps = capitalizations.stream().filter(c -> !c.date().isAfter(asOf)).toList();
        BigDecimal acquisition = caps.stream().filter(c -> "ACQUISITION".equals(c.treatment())).map(CapitalizationRow::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal improvements = caps.stream().filter(c -> "IMPROVEMENT".equals(c.treatment())).map(CapitalizationRow::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal cost;
        String basis;
        if (acquisition.signum() > 0) {
            cost = acquisition;
            basis = "CAPITALIZED";
        } else if (asset.declaredAcquisitionCost() != null) {
            cost = asset.declaredAcquisitionCost();
            basis = "DECLARED";
        } else {
            cost = null;
            basis = "UNKNOWN";
        }
        LocalDate valuationDate = value.valuation() == null ? null : value.valuation().date();
        BigDecimal since = BigDecimal.ZERO;
        BigDecimal notValued = BigDecimal.ZERO;
        for (CapitalizationRow c : caps) {
            if (("ACQUISITION".equals(c.treatment()) || "IMPROVEMENT".equals(c.treatment())) && (valuationDate == null || c.date().isAfter(valuationDate))) {
                notValued = notValued.add(c.amount());
                if ("IMPROVEMENT".equals(c.treatment())) {
                    since = since.add(c.amount());
                }
            }
        }
        String recognition = asset.state() == AssetState.DISPOSED ? DISPOSED : value.recognized() ? RECOGNIZED : NOT_RECOGNIZED;
        return new Computed(value, cost, basis, improvements, AssetValueMath.costBasis(cost, improvements), since, notValued, recognition, value.ownership() == null ? null : value.ownership().percent());
    }

    public AssetView view(long accountId, AssetRow asset, LocalDate asOf) {
        return views(accountId, List.of(asset), asOf).get(0);
    }

    public List<AssetView> views(long accountId, List<AssetRow> assets, LocalDate asOf) {
        Map<Long, List<ValuationRow>> vals = repository.activeValuationsByAsset(accountId);
        Map<Long, List<OwnershipRow>> owns = repository.activeOwnershipByAsset(accountId);
        Map<Long, List<CapitalizationRow>> caps = repository.activeCapitalizationsByAsset(accountId);
        Map<Long, List<LinkedDebtRow>> linkedDebts = repository.activeLinkedDebtsByAsset(accountId);
        Map<Long, DebtRef> debts = repository.debtsByIds(accountId, linkedDebts.values().stream().flatMap(List::stream).map(LinkedDebtRow::id).toList());
        List<AssetView> out = new ArrayList<>();
        for (AssetRow a : assets) {
            List<LinkedDebtRow> rows = linkedDebts.getOrDefault(a.id(), List.of());
            DebtRef first = rows.isEmpty() ? null : attributed(debts.get(rows.getFirst().id()), rows.getFirst().allocationPercent());
            out.add(build(a, compute(a, vals.getOrDefault(a.id(), List.of()), owns.getOrDefault(a.id(), List.of()), caps.getOrDefault(a.id(), List.of()), asOf), first, AssetDebtBalance.pending(rows), asOf));
        }
        return out;
    }

    private static DebtRef attributed(DebtRef debt, BigDecimal allocationPercent) {
        if (debt == null) return null;
        return new DebtRef(debt.id(), debt.name(), debt.state(), AssetDebtBalance.allocated(debt.remaining(), allocationPercent));
    }

    private static AssetView build(AssetRow a, Computed c, DebtRef debt, BigDecimal linkedPending, LocalDate asOf) {
        Value v = c.value();
        CommercialValue commercial = v.valuation() == null ? null : new CommercialValue(v.valuation().amount(), v.valuation().id(), v.valuation().date(), v.valuation().method(), "DECLARED",
                AssetValueMath.ageMonths(v.valuation().date(), asOf), AssetValueMath.stale(v.valuation().date(), asOf));
        LinkedDebt linked = debt == null ? null : new LinkedDebt(debt.id(), debt.name(), debt.remaining());
        BigDecimal attributable = v.attributable();
        BigDecimal equity = attributable != null && !linkedPending.equals(BigDecimal.ZERO) ? attributable.subtract(linkedPending) : attributable != null && debt != null ? attributable : null;
        List<Warning> warnings = new ArrayList<>();
        if (v.valuation() == null) {
            warnings.add(new Warning("ASSET_NOT_YET_RECOGNIZED", "The asset has no declared valuation on or before the date: it is excluded from the net worth (never valued at zero).", Map.of()));
        } else if (commercial.stale() && a.state() != AssetState.DISPOSED) {
            warnings.add(new Warning("STALE_VALUATION", "The last declared valuation is more than 12 months old.", Map.of("valuationDate", v.valuation().date().toString(), "ageMonths", commercial.ageMonths())));
        }
        if (c.investmentNotYetValued().signum() > 0) {
            warnings.add(new Warning("INVESTMENT_NOT_YET_VALUED", "Capitalized acquisitions / improvements after the last valuation are NOT part of the value until a new valuation is declared.",
                    Map.of("investmentNotYetValued", c.investmentNotYetValued())));
        }
        if (equity != null && equity.signum() < 0) {
            warnings.add(new Warning("LINKED_DEBT_EXCEEDS_ATTRIBUTABLE_VALUE", "The linked debt is greater than the attributable value (informative: the debt is already counted once in the financial position).",
                    Map.of("equity", equity)));
        }
        if (a.state() == AssetState.DISPOSED && linkedPending.signum() > 0) {
            warnings.add(new Warning("DISPOSED_ASSET_WITH_ACTIVE_DEBT", "The asset was disposed of but its linked debt still has a balance (informative; the debt payment is separate).", Map.of("remainingAmount", linkedPending)));
        }
        return new AssetView(a.id(), a.accountId(), a.name(), a.kind().name(), a.scope().name(), a.ownerParticipantId(), a.acquisitionDate(), a.acquisitionPrecision(), a.declaredAcquisitionCost(), a.state().name(),
                a.notes(), a.version(), c.percent(), new AcquisitionCost(c.acquisitionCost(), c.acquisitionBasis()), c.improvements(), c.costBasis(), commercial, attributable, c.improvementsSinceValuation(),
                c.investmentNotYetValued(), linked, equity, c.recognition(), warnings);
    }
}
