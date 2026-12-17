package com.easyfinance.assets.application.service;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort.LinkedDebtRow;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Map;
import java.util.LinkedHashMap;

/** One definition of the pending principal of all debts linked to an asset. */
public final class AssetDebtBalance {
    private AssetDebtBalance() {
    }

    public static BigDecimal pending(Collection<LinkedDebtRow> debts) {
        return debts.stream()
                .map(debt -> allocated("PAID".equals(debt.state()) ? BigDecimal.ZERO : debt.remaining(), debt.allocationPercent()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Historical balance: use the balance reconstructed for the requested date, not today's debt state. */
    public static BigDecimal pendingAt(Collection<LinkedDebtRow> debts, Map<Long, BigDecimal> balancesAtDate) {
        return debts.stream()
                .map(debt -> allocated(balancesAtDate.getOrDefault(debt.id(), debt.remaining()), debt.allocationPercent()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public static BigDecimal allocated(BigDecimal value, BigDecimal percent) {
        return value.max(BigDecimal.ZERO).multiply(percent).divide(BigDecimal.valueOf(100), 2, java.math.RoundingMode.HALF_UP);
    }

    public static Map<Long, BigDecimal> pendingByDebt(Collection<LinkedDebtRow> debts, Map<Long, BigDecimal> balancesAtDate) {
        Map<Long, BigDecimal> result = new LinkedHashMap<>();
        for (LinkedDebtRow debt : debts) {
            BigDecimal value = balancesAtDate.getOrDefault(debt.id(), debt.remaining());
            result.merge(debt.id(), allocated(value, debt.allocationPercent()), BigDecimal::add);
        }
        return result;
    }
}
