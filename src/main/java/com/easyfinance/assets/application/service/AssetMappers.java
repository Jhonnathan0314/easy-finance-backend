package com.easyfinance.assets.application.service;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort.CapitalizationRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DebtLinkRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DisposalIncomeRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DisposalRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.OwnershipRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.ValuationRow;
import com.easyfinance.assets.application.response.AssetViews.CapitalizationView;
import com.easyfinance.assets.application.response.AssetViews.DebtLinkView;
import com.easyfinance.assets.application.response.AssetViews.DisposalIncomeView;
import com.easyfinance.assets.application.response.AssetViews.DisposalView;
import com.easyfinance.assets.application.response.AssetViews.OwnershipView;
import com.easyfinance.assets.application.response.AssetViews.ValuationView;

import java.util.List;

public final class AssetMappers {

    private AssetMappers() {
    }

    public static OwnershipView ownership(OwnershipRow o) {
        return new OwnershipView(o.id(), o.assetId(), o.effectiveFrom(), o.percent(), o.origin(), o.disposalId(), o.reason(), o.status(), o.cancelReason(), o.replacesVersionId(), o.createdAt());
    }

    public static ValuationView valuation(ValuationRow v) {
        return new ValuationView(v.id(), v.assetId(), v.date(), v.amount(), v.method(), v.sourceNote(), v.status(), v.cancelReason(), v.replacesValuationId(), v.createdAt());
    }

    public static DebtLinkView debtLink(DebtLinkRow l) {
        return new DebtLinkView(l.id(), l.assetId(), l.debtId(), l.allocationPercent(), l.status(), l.cancelReason(), l.createdAt());
    }

    public static CapitalizationView capitalization(CapitalizationRow c) {
        return new CapitalizationView(c.id(), c.assetId(), c.treatment(), c.expenseId(), c.amount(), c.date(), c.reason(), c.status(), c.cancelReason(), c.replacesCapitalizationId(), c.createdAt());
    }

    public static DisposalView disposal(DisposalRow d, List<DisposalIncomeRow> incomes) {
        return new DisposalView(d.id(), d.assetId(), d.date(), d.percentBefore(), d.disposedPercent(), d.valuationId(), d.valuationAmount(), d.carryingValue(), d.proceeds(), d.recoveryOfValue(), d.gainLoss(), d.notes(),
                incomes.stream().filter(i -> i.disposalId() == d.id()).map(i -> new DisposalIncomeView(i.incomeId(), i.amount())).toList(), d.status(), d.cancelReason(), d.createdAt());
    }
}
