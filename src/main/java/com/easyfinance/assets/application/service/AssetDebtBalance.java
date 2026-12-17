package com.easyfinance.assets.application.service;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort.LinkedDebtRow;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Map;

/** One definition of the pending principal of all debts linked to an asset. */
public final class AssetDebtBalance {
    private AssetDebtBalance() {
    }

    public static BigDecimal pending(Collection<LinkedDebtRow> debts) {
        return debts.stream()
                .map(debt -> "PAID".equals(debt.state()) ? BigDecimal.ZERO : debt.remaining())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Historical balance: use the balance reconstructed for the requested date, not today's debt state. */
    public static BigDecimal pendingAt(Collection<LinkedDebtRow> debts, Map<Long, BigDecimal> balancesAtDate) {
        return debts.stream()
                .map(debt -> balancesAtDate.getOrDefault(debt.id(), debt.remaining()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
