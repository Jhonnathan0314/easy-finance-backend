package com.easyfinance.assets.application.service;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort.LinkedDebtRow;

import java.math.BigDecimal;
import java.util.Collection;

/** One definition of the pending principal of all debts linked to an asset. */
public final class AssetDebtBalance {
    private AssetDebtBalance() {
    }

    public static BigDecimal pending(Collection<LinkedDebtRow> debts) {
        return debts.stream()
                .map(debt -> "PAID".equals(debt.state()) ? BigDecimal.ZERO : debt.remaining())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
