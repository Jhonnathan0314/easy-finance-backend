package com.easyfinance.liquidity.application.service;

import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FinancingGaps;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.UnassignedGroup;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The ONE definition of completeness (EF-09, R16): balances, liquidity, financial position, financial flows and reconciliations are COMPLETE only when NOTHING limits
 * their coverage; otherwise PARTIAL with the concrete limitation codes (never silent). Pure reads.
 * <ul>
 *   <li>ACCOUNT_NOT_INITIALIZED: no financial account has an opening balance, or an ACTIVE account has none.</li>
 *   <li>COVERAGE_BEFORE_OPENING: the date (or the start of the period) precedes the opening of an account: balances start at the opening, nothing is reconstructed.</li>
 *   <li>UNASSIGNED_MOVEMENTS: movements after the cutoff that no financial account owns (incomes without destination, payment methods without link, payments without account).</li>
 *   <li>UNDATED_FINANCING_MOVEMENTS: loans received without a declared cash effect that may belong after the cutoff, or without any date.</li>
 *   <li>UNRESOLVED_CASH_REFERENCE: a movement says its cash was recorded elsewhere but the referenced expense / income does not exist.</li>
 * </ul>
 */
@Service
public class CompletenessService {

    public static final String COMPLETE = "COMPLETE";
    public static final String PARTIAL = "PARTIAL";

    public static final String ACCOUNT_NOT_INITIALIZED = "ACCOUNT_NOT_INITIALIZED";
    public static final String COVERAGE_BEFORE_OPENING = "COVERAGE_BEFORE_OPENING";
    public static final String UNASSIGNED_MOVEMENTS = "UNASSIGNED_MOVEMENTS";
    public static final String UNDATED_FINANCING_MOVEMENTS = "UNDATED_FINANCING_MOVEMENTS";
    public static final String UNRESOLVED_CASH_REFERENCE = "UNRESOLVED_CASH_REFERENCE";

    public record Completeness(String status, List<Warning> limitations) {
        public boolean complete() {
            return COMPLETE.equals(status);
        }

        public static Completeness of(List<Warning> limitations) {
            return new Completeness(limitations.isEmpty() ? COMPLETE : PARTIAL, List.copyOf(limitations));
        }
    }

    private final LiquidityRepositoryPort repository;

    public CompletenessService(LiquidityRepositoryPort repository) {
        this.repository = repository;
    }

    /** Whole account (liquidity, position, flows): every ACTIVE financial account, movements of both domains after the earliest opening up to {@code asOf}. */
    public Completeness forAccount(long accountId, LocalDate asOf, LocalDate coverageFrom) {
        List<FaRow> active = repository.listFinancialAccounts(accountId, "ACTIVE", null);
        Map<Long, OpeningRow> openings = repository.activeOpenings(accountId);
        List<Warning> limitations = new ArrayList<>();
        List<Long> missing = active.stream().filter(fa -> !openings.containsKey(fa.id())).map(FaRow::id).toList();
        long initialized = active.stream().filter(fa -> openings.containsKey(fa.id())).count();
        if (initialized == 0 || !missing.isEmpty()) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("activeAccounts", active.size());
            d.put("initializedAccounts", initialized);
            d.put("uninitializedAccountIds", missing);
            limitations.add(new Warning(ACCOUNT_NOT_INITIALIZED, initialized == 0
                    ? "No financial account has an opening balance: balances and cash flows cannot be computed."
                    : missing.size() + " active financial account(s) have no opening balance and are excluded.", d));
        }
        LocalDate cutoff = active.stream().map(fa -> openings.get(fa.id())).filter(java.util.Objects::nonNull).map(OpeningRow::balanceDate).min(LocalDate::compareTo).orElse(null);
        if (cutoff != null) {
            LocalDate probe = coverageFrom == null ? asOf : coverageFrom;
            List<Long> notYet = active.stream().filter(fa -> openings.containsKey(fa.id()) && probe.isBefore(openings.get(fa.id()).balanceDate())).map(FaRow::id).toList();
            if (!notYet.isEmpty()) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("date", probe);
                d.put("earliestOpening", cutoff);
                d.put("accountIds", notYet);
                limitations.add(new Warning(COVERAGE_BEFORE_OPENING, "The date precedes the opening balance of " + notYet.size() + " account(s); nothing is reconstructed before an opening.", d));
            }
            if (!asOf.isBefore(cutoff)) {
                movementLimitations(accountId, List.of("LIQUIDITY", "CARD"), cutoff, asOf, limitations);
            }
        }
        return Completeness.of(limitations);
    }

    /** One financial account: its opening must exist; unassigned movements of ITS domain after the opening and financing gaps after it. */
    public Completeness forFinancialAccount(long accountId, FaRow fa, OpeningRow opening, LocalDate asOf) {
        List<Warning> limitations = new ArrayList<>();
        if (opening == null) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("financialAccountId", fa.id());
            limitations.add(new Warning(ACCOUNT_NOT_INITIALIZED, "The financial account has no opening balance.", d));
            return Completeness.of(limitations);
        }
        if (!asOf.isBefore(opening.balanceDate())) {
            movementLimitations(accountId, List.of(BalanceService.domain(fa.kind())), opening.balanceDate(), asOf, limitations);
        }
        return Completeness.of(limitations);
    }

    private void movementLimitations(long accountId, List<String> domains, LocalDate cutoff, LocalDate asOf, List<Warning> limitations) {
        long count = 0;
        BigDecimal net = BigDecimal.ZERO;
        Map<String, Object> bySource = new LinkedHashMap<>();
        for (String domain : domains) {
            for (UnassignedGroup g : repository.unassignedBySource(accountId, domain, cutoff, asOf)) {
                count += g.count();
                net = net.add(g.net());
                bySource.merge(g.sourceType(), g.count(), (a, b) -> (Long) a + (Long) b);
            }
        }
        if (count > 0) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("count", count);
            d.put("net", net);
            d.put("bySourceType", bySource);
            limitations.add(new Warning(UNASSIGNED_MOVEMENTS, count + " movement(s) without a financial account (incomes without destination, payment methods without a link, payments without an account) are excluded from the balances.", d));
        }
        FinancingGaps gaps = repository.financingGaps(accountId, cutoff, asOf);
        if (gaps.undatedCount() > 0) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("count", gaps.undatedCount());
            d.put("amount", gaps.undatedAmount());
            limitations.add(new Warning(UNDATED_FINANCING_MOVEMENTS, gaps.undatedCount() + " loan movement(s) without cash effect nor declared reason may belong after the cutoff: register them with a cash effect or declare why there is none.", d));
        }
        if (gaps.unresolvedReferenceCount() > 0) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("count", gaps.unresolvedReferenceCount());
            d.put("amount", gaps.unresolvedReferenceAmount());
            limitations.add(new Warning(UNRESOLVED_CASH_REFERENCE, gaps.unresolvedReferenceCount() + " movement(s) say their cash was recorded elsewhere but the referenced expense / income does not exist.", d));
        }
    }
}
