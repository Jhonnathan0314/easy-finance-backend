package com.easyfinance.liquidity.application.usecase;

import com.easyfinance.liquidity.application.port.in.LiquidityPorts.Queries;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.LedgerSlice;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.response.LiquidityViews.AccountLine;
import com.easyfinance.liquidity.application.response.LiquidityViews.BalanceView;
import com.easyfinance.liquidity.application.response.LiquidityViews.DataQualityView;
import com.easyfinance.liquidity.application.response.LiquidityViews.IncomesWithoutDestination;
import com.easyfinance.liquidity.application.response.LiquidityViews.LedgerEntry;
import com.easyfinance.liquidity.application.response.LiquidityViews.LedgerPage;
import com.easyfinance.liquidity.application.response.LiquidityViews.LiquidityView;
import com.easyfinance.liquidity.application.response.LiquidityViews.OwnerTotal;
import com.easyfinance.liquidity.application.response.LiquidityViews.PeriodInfo;
import com.easyfinance.liquidity.application.response.LiquidityViews.PossibleWithdrawal;
import com.easyfinance.liquidity.application.response.LiquidityViews.UnassignedMovement;
import com.easyfinance.liquidity.application.response.LiquidityViews.UnassignedView;
import com.easyfinance.liquidity.application.response.LiquidityViews.UnlinkedMethod;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.application.service.BalanceService;
import com.easyfinance.liquidity.application.service.CardLiabilityReader;
import com.easyfinance.liquidity.application.service.CompletenessService;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.liquidity.domain.BalanceMath;
import com.easyfinance.liquidity.domain.WithdrawalHeuristic;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read side: balance, ledger, family/individual liquidity (with the card liability apart) and data quality. Pure reads over the EF-08 views. */
@Service
public class LiquidityQueryUseCase implements Queries {

    private static final int MAX_ROWS = 200;

    private final LiquidityContext ctx;
    private final LiquidityRepositoryPort repository;
    private final BalanceService balances;
    private final PeriodResolutionService periods;
    private final CompletenessService completeness;
    private final CardLiabilityReader cardReader;

    public LiquidityQueryUseCase(LiquidityContext ctx, LiquidityRepositoryPort repository, BalanceService balances, PeriodResolutionService periods, CompletenessService completeness,
                                 CardLiabilityReader cardReader) {
        this.cardReader = cardReader;
        this.ctx = ctx;
        this.repository = repository;
        this.balances = balances;
        this.periods = periods;
        this.completeness = completeness;
    }

    private LocalDate requireAsOf(LocalDate asOf) {
        LocalDate today = ctx.today();
        if (asOf == null) {
            return today;
        }
        if (asOf.isAfter(today)) {
            throw new BusinessRuleViolationException("ASOF_IN_FUTURE", "asOf cannot be after today (" + today + ").");
        }
        return asOf;
    }

    @Override
    @Transactional(readOnly = true)
    public BalanceView balance(Long accountId, Long financialAccountId, LocalDate asOf) {
        ctx.reader(accountId);
        FaRow fa = repository.findFinancialAccount(accountId, financialAccountId).orElseThrow(FinancialAccountUseCase::notFound);
        return balances.view(accountId, fa, requireAsOf(asOf));
    }

    @Override
    @Transactional(readOnly = true)
    public LedgerPage movements(Long accountId, Long financialAccountId, LocalDate from, LocalDate to, int page, int size) {
        ctx.reader(accountId);
        FaRow fa = repository.findFinancialAccount(accountId, financialAccountId).orElseThrow(FinancialAccountUseCase::notFound);
        if (page < 0 || size < 1 || size > 200) {
            throw new BusinessRuleViolationException("PAGINATION_INVALID", "page must be >= 0 and size between 1 and 200.");
        }
        OpeningRow opening = repository.activeOpening(accountId, financialAccountId)
                .orElseThrow(() -> new BusinessRuleViolationException("FINANCIAL_ACCOUNT_NOT_INITIALIZED", "The financial account has no opening balance."));
        LocalDate end = requireAsOf(to);
        LocalDate start = from == null ? opening.balanceDate().plusDays(1) : from;
        LedgerSlice slice = repository.ledger(accountId, financialAccountId, BalanceService.domain(fa.kind()), opening.amount(), opening.balanceDate(), start, end, page, size);
        List<LedgerEntry> content = slice.rows().stream().map(r -> new LedgerEntry(r.date(), r.sourceType(), r.sourceId(), r.description(), r.signedAmount(), r.runningBalance(), r.paymentMethodId())).toList();
        int totalPages = (int) Math.ceil(slice.total() / (double) size);
        return new LedgerPage(financialAccountId, opening.balanceDate(), opening.amount(), content, page, size, slice.total(), totalPages);
    }

    @Override
    @Transactional(readOnly = true)
    public LiquidityView liquidity(Long accountId, LocalDate asOfParam, String viewParam, Long participantId, String periodType, Integer year, Integer month, Integer cycleStartDay) {
        var access = ctx.reader(accountId);
        String view = viewParam == null ? "FAMILY" : viewParam.toUpperCase();
        if (!view.equals("FAMILY") && !view.equals("INDIVIDUAL")) {
            throw new BusinessRuleViolationException("LIQUIDITY_VIEW_INVALID", "view must be FAMILY or INDIVIDUAL.");
        }
        Long owner = null;
        if (view.equals("INDIVIDUAL")) {
            owner = participantId == null ? access.membership().participantId() : participantId;
            if (!repository.isActiveMember(accountId, owner)) {
                throw new BusinessRuleViolationException("LIQUIDITY_PARTICIPANT_INVALID", "participantId must be an active participant of the account.");
            }
        }
        LocalDate asOf;
        PeriodInfo periodInfo = null;
        if (periodType != null || year != null || month != null || cycleStartDay != null) {
            if (asOfParam != null) {
                throw new BusinessRuleViolationException("ASOF_AND_PERIOD_EXCLUSIVE", "Send asOf or a period (periodType, year, month), not both.");
            }
            if (year == null || month == null) {
                throw new BusinessRuleViolationException("PERIOD_YEAR_MONTH_REQUIRED", "A period requires year and month.");
            }
            PeriodType type = periodType == null ? PeriodType.CALENDAR_MONTH : parse(periodType);
            ResolvedPeriod period = periods.resolve(accountId, type, cycleStartDay, YearMonth.of(year, month));
            LocalDate today = ctx.today();
            boolean clamped = period.end().isAfter(today);
            asOf = clamped ? today : period.end();
            periodInfo = new PeriodInfo(type.name(), period.start(), period.end(), clamped);
        } else {
            asOf = requireAsOf(asOfParam);
        }

        List<FaRow> accounts = repository.listFinancialAccounts(accountId, "ACTIVE", null);
        Map<Long, OpeningRow> openings = repository.activeOpenings(accountId);
        Map<Long, Map<String, BigDecimal>> liquid = repository.totalsPerAccount(accountId, "LIQUIDITY", asOf);
        Map<Long, CardLiabilityReader.CardBalance> cardBalances = new LinkedHashMap<>();
        for (CardLiabilityReader.CardBalance cb : cardReader.usableCards(accountId, asOf)) {
            cardBalances.put(cb.account().id(), cb);
        }

        List<AccountLine> liquidLines = new ArrayList<>();
        List<AccountLine> householdLines = new ArrayList<>();
        List<AccountLine> cardLines = new ArrayList<>();
        Map<Long, BigDecimal> byOwner = new LinkedHashMap<>();
        BigDecimal liquidTotal = BigDecimal.ZERO;
        BigDecimal householdTotal = BigDecimal.ZERO;
        BigDecimal liabilityTotal = BigDecimal.ZERO;
        for (FaRow fa : accounts) {
            OpeningRow opening = openings.get(fa.id());
            boolean card = !fa.kind().isLiquid();
            boolean usable = card ? cardBalances.containsKey(fa.id()) : opening != null && !asOf.isBefore(opening.balanceDate());
            BigDecimal balance = null;
            String status = card ? (usable ? "OK" : "NO_OPERATIONAL_DEBT") : opening == null ? "NOT_INITIALIZED" : usable ? "OK" : "NOT_YET_OPEN";
            if (usable) {
                balance = fa.kind().isLiquid()
                        ? BalanceMath.liquid(opening.amount(), liquid.getOrDefault(fa.id(), Map.of())).computed()
                        : cardReader.financialLiability(cardBalances.get(fa.id()).operationalCard());
            }
            AccountLine line = new AccountLine(fa.id(), fa.name(), fa.kind().name(), fa.ownerParticipantId(), status, opening == null ? null : opening.balanceDate(), balance);
            boolean mine = owner == null || owner.equals(fa.ownerParticipantId());
            if (fa.kind().isLiquid()) {
                if (fa.ownerParticipantId() == null) {
                    householdLines.add(line);
                    if (balance != null && owner == null) {
                        householdTotal = householdTotal.add(balance);
                        liquidTotal = liquidTotal.add(balance);
                    }
                    if (owner == null) {
                        liquidLines.add(line);
                    } else {
                        // INDIVIDUAL: shared accounts are shown in the household block only and do not count in the person's total
                        if (balance != null) {
                            householdTotal = householdTotal.add(balance);
                        }
                    }
                } else if (mine) {
                    liquidLines.add(line);
                    if (balance != null) {
                        liquidTotal = liquidTotal.add(balance);
                        byOwner.merge(fa.ownerParticipantId(), balance, BigDecimal::add);
                    }
                }
            } else if (mine) {
                cardLines.add(line);
                if (balance != null) {
                    liabilityTotal = liabilityTotal.add(balance);
                }
            }
        }
        for (var card : cardReader.operationalCards(accountId, asOf)) {
            if (card.financialAccountId() == null && (owner == null || owner.equals(card.ownerParticipantId()))) {
                cardLines.add(new AccountLine(null, card.name(), "CREDIT_CARD", card.ownerParticipantId(), card.configured() ? "OK" : "NOT_CONFIGURED", null, card.debtTotal()));
                liabilityTotal = liabilityTotal.add(card.debtTotal());
            }
        }
        // INACTIVE cards that keep a residual liability still count (never disappear for being inactive) and are reported apart
        List<Long> inactiveWithBalance = new ArrayList<>();
        for (CardLiabilityReader.CardBalance cb : cardBalances.values()) {
            if (cb.inactive() && (owner == null || owner.equals(cb.account().ownerParticipantId()))) {
                BigDecimal financialLiability = cardReader.financialLiability(cb.operationalCard());
                cardLines.add(new AccountLine(cb.account().id(), cb.account().name(), cb.account().kind().name(), cb.account().ownerParticipantId(), "OK", cb.opening() == null ? null : cb.opening().balanceDate(), financialLiability));
                liabilityTotal = liabilityTotal.add(financialLiability);
                inactiveWithBalance.add(cb.account().id());
            }
        }
        LocalDate cutoff = openings.values().stream().map(OpeningRow::balanceDate).min(LocalDate::compareTo).orElse(null);
        UnassignedView unassigned = balances.unassigned(accountId, "LIQUIDITY", cutoff, asOf);
        UnassignedView unassignedCard = balances.unassigned(accountId, "CARD", cutoff, asOf);
        var done = completeness.forAccount(accountId, asOf, null);
        List<Warning> data = new ArrayList<>(balances.dataWarnings(unassigned));
        if (!inactiveWithBalance.isEmpty()) {
            data.add(new Warning("INACTIVE_CARD_WITH_BALANCE", inactiveWithBalance.size() + " inactive card(s) keep a residual liability that still counts in the liability total.",
                    Map.of("financialAccountIds", inactiveWithBalance, "inactive", true)));
        }
        List<OwnerTotal> owners = byOwner.entrySet().stream().map(e -> new OwnerTotal(e.getKey(), e.getValue())).toList();
        return new LiquidityView(asOf, periodInfo, view, owner, liquidLines, liquidTotal, owners, householdLines, householdTotal, cardLines, liabilityTotal,
                liquidTotal.subtract(liabilityTotal), unassigned, unassignedCard, done.status(), List.of(), data, done.limitations(), liquidTotal.subtract(liabilityTotal), BalanceMath.CARD_LIABILITY_BASIS);
    }

    private static PeriodType parse(String value) {
        try {
            return PeriodType.valueOf(value);
        } catch (IllegalArgumentException ex) {
            throw new BusinessRuleViolationException("PERIOD_TYPE_INVALID", "periodType is not valid.");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public DataQualityView dataQuality(Long accountId, LocalDate asOfParam) {
        ctx.reader(accountId);
        LocalDate asOf = requireAsOf(asOfParam);
        LocalDate cutoff = repository.activeOpenings(accountId).values().stream().map(OpeningRow::balanceDate).min(LocalDate::compareTo).orElse(null);
        var done = completeness.forAccount(accountId, asOf, null);
        List<UnlinkedMethod> unlinked = repository.unlinkedPaymentMethods(accountId).stream().map(r -> new UnlinkedMethod(r.id(), r.name(), r.type())).toList();
        if (cutoff == null) {
            return new DataQualityView(asOf, null, done.status(), List.of(), new UnassignedView(0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO), List.of(), unlinked,
                    new IncomesWithoutDestination(0, BigDecimal.ZERO), List.of(), done.limitations());
        }
        UnassignedView liquid = balances.unassigned(accountId, "LIQUIDITY", cutoff, asOf);
        UnassignedView card = balances.unassigned(accountId, "CARD", cutoff, asOf);
        UnassignedView all = new UnassignedView(liquid.count() + card.count(), liquid.amount().add(card.amount()), liquid.inflows().add(card.inflows()), liquid.outflows().add(card.outflows()));
        List<UnassignedMovement> rows = repository.unassignedRows(accountId, cutoff, asOf, MAX_ROWS).stream()
                .map(r -> new UnassignedMovement(r.date(), r.domain(), r.sourceType(), r.sourceId(), r.description(), r.signedAmount(), r.paymentMethodId())).toList();
        var incomes = repository.incomesWithoutDestination(accountId, cutoff, asOf);
        List<PossibleWithdrawal> withdrawals = repository.expenseCandidates(accountId, cutoff, asOf).stream()
                .filter(c -> WithdrawalHeuristic.looksLikeWithdrawal(c.description(), c.paymentMethodType()))
                .map(c -> new PossibleWithdrawal(c.expenseId(), c.date(), c.amount(), c.description(), c.paymentMethodId())).limit(MAX_ROWS).toList();
        return new DataQualityView(asOf, cutoff, done.status(), List.of(), all, rows, unlinked, new IncomesWithoutDestination(incomes.count(), incomes.amount()), withdrawals, done.limitations());
    }
}
