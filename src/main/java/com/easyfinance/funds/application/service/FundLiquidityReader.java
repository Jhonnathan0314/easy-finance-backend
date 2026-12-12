package com.easyfinance.funds.application.service;

import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.domain.BalanceMath;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Read-only per-account balances of the usable LIQUID financial accounts, computed with exactly the same views and {@link BalanceMath} as /liquidity (nothing is changed or persisted). */
@Service
public class FundLiquidityReader {

    public record AccountBalance(long id, String name, String kind, Long ownerParticipantId, BigDecimal balance) {
    }

    private final LiquidityRepositoryPort repository;

    public FundLiquidityReader(LiquidityRepositoryPort repository) {
        this.repository = repository;
    }

    /** ACTIVE liquid accounts with an opening balance on or before asOf. Accounts without opening (or opened later) are not usable and are NOT listed. */
    public List<AccountBalance> usableLiquid(long accountId, LocalDate asOf) {
        List<FaRow> accounts = repository.listFinancialAccounts(accountId, "ACTIVE", null);
        Map<Long, OpeningRow> openings = repository.activeOpenings(accountId);
        Map<Long, Map<String, BigDecimal>> liquid = repository.totalsPerAccount(accountId, "LIQUIDITY", asOf);
        List<AccountBalance> out = new ArrayList<>();
        for (FaRow fa : accounts) {
            OpeningRow opening = openings.get(fa.id());
            if (!fa.kind().isLiquid() || opening == null || asOf.isBefore(opening.balanceDate())) {
                continue;
            }
            out.add(new AccountBalance(fa.id(), fa.name(), fa.kind().name(), fa.ownerParticipantId(), BalanceMath.liquid(opening.amount(), liquid.getOrDefault(fa.id(), Map.of())).computed()));
        }
        return out;
    }
}
