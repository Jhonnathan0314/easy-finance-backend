package com.easyfinance.funds.application.usecase;

import com.easyfinance.funds.application.port.out.FundRepositoryPort;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.CoverageLine;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.ExpenseRef;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.FundRow;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.ReferenceIssue;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.TransferCandidate;
import com.easyfinance.funds.application.response.FundViews.FundEligibleTransfer;
import com.easyfinance.funds.application.response.FundViews.FundEligibleTransfersView;
import com.easyfinance.shared.infrastructure.cashreference.CashReferenceMath;
import com.easyfinance.funds.application.response.FundViews;
import com.easyfinance.funds.application.response.FundViews.FundAccountAvailability;
import com.easyfinance.funds.application.response.FundViews.FundAvailabilityView;
import com.easyfinance.funds.application.response.FundViews.FundExpenseCoverageLine;
import com.easyfinance.funds.application.response.FundViews.FundExpenseCoverageView;
import com.easyfinance.funds.application.response.FundViews.FundView;
import com.easyfinance.funds.application.response.FundViews.FundSuggestedContribution;
import com.easyfinance.funds.application.response.FundViews.FundSummaryLine;
import com.easyfinance.funds.application.response.FundViews.FundSummaryView;
import com.easyfinance.funds.application.service.FundAccess;
import com.easyfinance.funds.application.service.FundAccess.Actor;
import com.easyfinance.funds.application.service.FundAssembler;
import com.easyfinance.funds.application.service.FundAssembler.Ctx;
import com.easyfinance.funds.application.service.FundLiquidityReader;
import com.easyfinance.funds.application.service.FundLiquidityReader.AccountBalance;
import com.easyfinance.funds.domain.FundKind;
import com.easyfinance.funds.domain.FundMath;
import com.easyfinance.funds.domain.FundRules;
import com.easyfinance.funds.domain.FundScope;
import com.easyfinance.funds.domain.FundState;
import com.easyfinance.funds.domain.ReservationMath;
import com.easyfinance.funds.domain.ReservationMath.Reservation;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.application.service.CompletenessService;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read side of the funds: list, detail, suggestions per cycle, liquidity availability (total / reserved / free) and the coverage of an expense. Pure reads, nothing is persisted or adjusted. */
@Service
public class FundQueryUseCase {

    public static final String RESERVED_LABEL = "Reserva: no es dinero disponible";

    private final LiquidityContext ctx;
    private final FundAccess access;
    private final FundRepositoryPort repository;
    private final FundAssembler assembler;
    private final FundLiquidityReader liquidity;
    private final CompletenessService completeness;
    private final PeriodResolutionService periods;
    private com.easyfinance.shared.application.CardObligationsPort cardObligations;

    /** EF-11: informative card obligations in the availability. Absent in plain unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCardObligations(com.easyfinance.shared.application.CardObligationsPort cardObligations) {
        this.cardObligations = cardObligations;
    }

    public FundQueryUseCase(LiquidityContext ctx, FundAccess access, FundRepositoryPort repository, FundAssembler assembler, FundLiquidityReader liquidity, CompletenessService completeness, PeriodResolutionService periods) {
        this.ctx = ctx;
        this.access = access;
        this.repository = repository;
        this.assembler = assembler;
        this.liquidity = liquidity;
        this.completeness = completeness;
        this.periods = periods;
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

    @Transactional(readOnly = true)
    public List<FundView> list(Long accountId, FundKind kind, FundScope scope, FundState state, String periodType, Integer cycleStartDay) {
        Actor actor = access.reader(accountId);
        Ctx c = assembler.context(accountId, ctx.today(), FundAssembler.cycleMode(periodType, cycleStartDay));
        return repository.listFunds(accountId, kind, scope, state).stream().filter(f -> assembler.visible(actor.viewer(), f)).map(f -> assembler.view(c, f, actor.viewer(), false)).toList();
    }

    @Transactional(readOnly = true)
    public FundView get(Long accountId, Long fundId, String periodType, Integer cycleStartDay) {
        Actor actor = access.reader(accountId);
        FundRow f = access.visible(accountId, fundId, actor);
        return assembler.view(assembler.context(accountId, ctx.today(), FundAssembler.cycleMode(periodType, cycleStartDay)), f, actor.viewer(), false);
    }

    @Transactional(readOnly = true)
    public FundSummaryView summary(Long accountId, String periodType, Integer cycleStartDay) {
        Actor actor = access.reader(accountId);
        Ctx c = assembler.context(accountId, ctx.today(), FundAssembler.cycleMode(periodType, cycleStartDay));
        ResolvedPeriod cycle = c.currentCycle();
        List<FundSummaryLine> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal min = BigDecimal.ZERO;
        BigDecimal max = BigDecimal.ZERO;
        int without = 0;
        for (FundRow f : repository.listFunds(accountId, null, null, FundState.ACTIVE)) {
            if (!assembler.visible(actor.viewer(), f)) {
                continue;
            }
            BigDecimal balance = c.balance(f.id());
            FundSuggestedContribution s = assembler.suggestion(c, f, balance);
            lines.add(new FundSummaryLine(f.id(), f.name(), f.kind().name(), f.scope().name(), f.ownerParticipantId(), balance, FundAssembler.target(f), s.shortfall(), s));
            if (s.perCycle() == null) {
                without++;
            } else {
                total = total.add(s.perCycle());
                min = min.add(s.rangeMin() != null ? s.rangeMin() : s.perCycle());
                max = max.add(s.rangeMax() != null ? s.rangeMax() : s.perCycle());
            }
        }
        return new FundSummaryView(c.today(), c.periodType(), cycle.label().toString(), cycle.start(), cycle.end(), lines, total, min, max, without, c.cycleStartDay(), c.cycleSource(), cycle.transition());
    }

    /**
     * Liquidity total / reserved / free. participantId null: household view (total = whole liquidity, reserved = every ACTIVE fund once). participantId = T: individual view of T (total = liquid accounts owned by T,
     * reserved = T's individual funds); only ADMIN or T itself. No liquidity computable: availability NOT_AVAILABLE (total / free / availableToSpend null, reserved still informed). Never degrades completeness.
     */
    @Transactional(readOnly = true)
    public FundAvailabilityView availability(Long accountId, LocalDate asOfParam, Long participantId) {
        return availability(accountId, asOfParam, participantId, null, null, null, null);
    }

    @Transactional(readOnly = true)
    public FundAvailabilityView availability(Long accountId, LocalDate asOfParam, Long participantId, String periodType, Integer year, Integer month, Integer cycleStartDay) {
        Actor actor = access.reader(accountId);
        LocalDate asOf;
        if (periodType != null || year != null || month != null || cycleStartDay != null) {
            if (asOfParam != null) throw new BusinessRuleViolationException("ASOF_AND_PERIOD_EXCLUSIVE", "Send asOf or a period, not both.");
            if (year == null || month == null) throw new BusinessRuleViolationException("PERIOD_YEAR_MONTH_REQUIRED", "A period requires year and month.");
            PeriodType type = periodType == null ? PeriodType.CALENDAR_MONTH : PeriodType.valueOf(periodType.toUpperCase());
            ResolvedPeriod period = periods.resolve(accountId, type, cycleStartDay, java.time.YearMonth.of(year, month));
            asOf = requireAsOf(period.end().isAfter(ctx.today()) ? ctx.today() : period.end());
        } else {
            asOf = requireAsOf(asOfParam);
        }
        if (participantId != null) {
            if (!actor.admin() && participantId != actor.participantId()) {
                throw new ForbiddenOperationException(FundAccess.OPERATION_NOT_ALLOWED, "Only an administrator can read the availability of another participant.");
            }
            if (!repository.isActiveMember(accountId, participantId)) {
                throw new BusinessRuleViolationException("FUND_PARTICIPANT_INVALID", "participantId must be an active participant of the account.");
            }
        }
        Map<Long, BigDecimal> balances = repository.balancesAt(accountId, asOf);
        List<FundRow> funds = repository.listFunds(accountId, null, null, FundState.ACTIVE);
        List<ReservationMath.Fund> reservable = funds.stream().map(f -> new ReservationMath.Fund(f.id(), f.scope(), f.ownerParticipantId(), f.heldFinancialAccountId(), balances.getOrDefault(f.id(), BigDecimal.ZERO))).toList();
        Reservation r = ReservationMath.reserve(reservable, actor.viewer(), participantId);

        List<AccountBalance> accounts = liquidity.usableLiquid(accountId, asOf).stream().filter(a -> participantId == null || participantId.equals(a.ownerParticipantId())).toList();
        boolean available = !accounts.isEmpty();
        var done = completeness.forAccount(accountId, asOf, null);
        List<Warning> data = new ArrayList<>();
        BigDecimal total = null;
        BigDecimal free = null;
        BigDecimal spend = null;
        List<FundAccountAvailability> byAccount = new ArrayList<>();
        if (available) {
            total = accounts.stream().map(AccountBalance::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
            free = ReservationMath.free(total, r.reserved());
            spend = ReservationMath.availableToSpend(free);
            for (AccountBalance a : accounts) {
                BigDecimal held = r.heldByAccount().getOrDefault(a.id(), BigDecimal.ZERO);
                BigDecimal accountFree = a.balance().subtract(held);
                byAccount.add(new FundAccountAvailability(a.id(), a.name(), a.kind(), a.ownerParticipantId(), a.balance(), held, accountFree, ReservationMath.availableToSpend(accountFree)));
                if (accountFree.signum() < 0) {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("scope", "ACCOUNT");
                    d.put("financialAccountId", a.id());
                    d.put("balance", a.balance());
                    d.put("reservedHeld", held);
                    d.put("free", accountFree);
                    data.add(new Warning("OVER_RESERVED", "The funds held in '" + a.name() + "' exceed its balance.", d));
                }
            }
            if (free.signum() < 0) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("scope", "TOTAL");
                d.put("total", total);
                d.put("reserved", r.reserved());
                d.put("free", free);
                data.add(0, new Warning("OVER_RESERVED", "The reserved money exceeds the liquidity: free is negative. It is a warning, nothing is blocked or adjusted.", d));
            }
        }
        Map<Long, FundRow> visibleFunds = new LinkedHashMap<>();
        funds.stream().filter(f -> assembler.visible(actor.viewer(), f) && (participantId == null || (f.scope() == FundScope.INDIVIDUAL && participantId.equals(f.ownerParticipantId())))).forEach(f -> visibleFunds.put(f.id(), f));
        for (ReferenceIssue i : repository.referenceIssues(accountId, visibleFunds.keySet())) {
            data.add(FundAssembler.issueWarning(i));
        }
        // informative: a CLOSED fund that still holds a balance does not reserve it (the close was confirmed explicitly); reopening it restores the reserve
        repository.listFunds(accountId, null, null, FundState.CLOSED).stream()
                .filter(f -> assembler.visible(actor.viewer(), f) && (participantId == null || (f.scope() == FundScope.INDIVIDUAL && participantId.equals(f.ownerParticipantId()))) && balances.getOrDefault(f.id(), BigDecimal.ZERO).signum() > 0)
                .forEach(f -> data.add(new Warning("RESERVE_RELEASED_BY_CLOSE", "The closed fund '" + f.name() + "' still holds a balance that is no longer reserved; reopen it to reserve it again.",
                        Map.of("fundId", f.id(), "fundName", f.name(), "balance", balances.get(f.id())))));
        FundViews.CardObligationsView cards = null;
        BigDecimal afterDue = null;
        if (cardObligations != null) {
            var o = cardObligations.obligations(accountId, asOf, participantId);
            cards = new FundViews.CardObligationsView(o.dueTotal(), o.minimum(), o.basis(), new FundViews.DateValue(o.dueDate(), o.dueDateBasis()),
                    o.cards().stream().map(c -> new FundViews.CardObligationLine(c.cardFinancialAccountId(), c.dueTotal(), c.minimumKnown(), c.overdueKind())).toList());
            afterDue = spend == null ? null : spend.subtract(o.dueTotal());          // informative: never subtracted from free / reserved
        }
        return new FundAvailabilityView(asOf, participantId == null ? "FAMILY" : "INDIVIDUAL", participantId, available ? "AVAILABLE" : "NOT_AVAILABLE", total, r.reserved(), RESERVED_LABEL, free, spend, r.family(),
                r.individualVisible(), r.individualOthersAggregate(), byAccount, done.status(), done.limitations(), data, cards, afterDue);
    }

    /**
     * Read-only (EF-11): the ACTIVE LIABILITY_PAYMENTs INTO the credit card the fund is linked to, with the remaining amount a WITHDRAWAL can still reference. referenced sums the ACTIVE withdrawals of ALL the funds
     * (repository.cardPaymentReferenced, the same query as the accumulated guard + CashReferenceMath.fits). Same visibility as the fund; fund without a card: empty list.
     */
    @Transactional(readOnly = true)
    public FundViews.FundEligibleCardPaymentsView eligibleCardPayments(Long accountId, Long fundId, Long replacingMovementId) {
        Actor actor = access.reader(accountId);
        FundRow fund = access.visible(accountId, fundId, actor);
        Long excluded = null;
        if (replacingMovementId != null) {
            excluded = repository.findMovement(accountId, fundId, replacingMovementId).orElseThrow(() -> new NotFoundException("FUND_MOVEMENT_NOT_FOUND", "Fund movement was not found.")).id();
        }
        List<FundViews.FundEligibleCardPayment> out = new ArrayList<>();
        if (fund.cardFinancialAccountId() != null) {
            for (TransferCandidate t : repository.activeLiabilityPaymentsInto(accountId, fund.cardFinancialAccountId())) {
                BigDecimal referenced = repository.cardPaymentReferenced(accountId, t.id(), excluded);
                BigDecimal remaining = t.amount().subtract(referenced);
                if (remaining.signum() > 0 && CashReferenceMath.fits(t.amount(), referenced, remaining)) {
                    out.add(new FundViews.FundEligibleCardPayment(t.id(), t.date(), t.amount(), referenced, remaining, t.fromId(), t.fromName(), t.description()));
                }
            }
        }
        return new FundViews.FundEligibleCardPaymentsView(fundId, fund.cardFinancialAccountId(), excluded, out);
    }

    /**
     * Read-only: the ACTIVE ASSET_TRANSFERs INTO the held account of the fund that still have remaining amount to reference. referenced / remaining use the SAME definitions as the accumulated guard of the contribution
     * (repository.transferReferenced + CashReferenceMath.fits), so a contribution of at most {@code remaining} is accepted. Same visibility as the fund (404 FUND_NOT_FOUND for a foreign individual fund).
     */
    @Transactional(readOnly = true)
    public FundEligibleTransfersView eligibleTransfers(Long accountId, Long fundId, Long replacingMovementId) {
        Actor actor = access.reader(accountId);
        FundRow fund = access.visible(accountId, fundId, actor);
        Long excluded = null;
        if (replacingMovementId != null) {
            excluded = repository.findMovement(accountId, fundId, replacingMovementId).orElseThrow(() -> new NotFoundException("FUND_MOVEMENT_NOT_FOUND", "Fund movement was not found.")).id();
        }
        List<FundEligibleTransfer> out = new ArrayList<>();
        if (fund.heldFinancialAccountId() != null) {
            for (TransferCandidate t : repository.activeAssetTransfersInto(accountId, fund.heldFinancialAccountId())) {
                BigDecimal referenced = repository.transferReferenced(accountId, t.id(), excluded);
                BigDecimal remaining = t.amount().subtract(referenced);
                if (remaining.signum() > 0 && CashReferenceMath.fits(t.amount(), referenced, remaining)) {
                    out.add(new FundEligibleTransfer(t.id(), t.date(), t.amount(), referenced, remaining, t.fromId(), t.fromName(), t.description()));
                }
            }
        }
        return new FundEligibleTransfersView(fundId, fund.heldFinancialAccountId(), excluded, out);
    }

    @Transactional(readOnly = true)
    public FundExpenseCoverageView expenseCoverage(Long accountId, Long expenseId) {
        Actor actor = access.reader(accountId);
        ExpenseRef expense = repository.findExpense(accountId, expenseId, false).orElseThrow(() -> new NotFoundException("EXPENSE_NOT_FOUND", "Expense was not found."));
        List<CoverageLine> lines = repository.coverageOfExpense(accountId, expenseId);
        BigDecimal covered = BigDecimal.ZERO;
        BigDecimal hidden = BigDecimal.ZERO;
        List<FundExpenseCoverageLine> visible = new ArrayList<>();
        for (CoverageLine l : lines) {
            covered = covered.add(l.amount());
            if (FundRules.canSee(actor.admin(), actor.participantId(), l.scope(), l.owner())) {
                visible.add(new FundExpenseCoverageLine(l.fundId(), l.fundName(), l.movementId(), l.amount(), l.date()));
            } else {
                hidden = hidden.add(l.amount());
            }
        }
        List<Warning> data = new ArrayList<>();
        if (!lines.isEmpty() && !expense.active()) {
            data.add(new Warning("FUND_REFERENCE_RECORD_UNAVAILABLE", "Utilizations reference an expense that is no longer an active simple expense.", Map.of("expenseId", expenseId, "referenced", covered)));
        } else if (covered.compareTo(expense.effective()) > 0) {
            data.add(new Warning("FUND_REFERENCE_EXCEEDS_RECORD", "The utilizations that reference the expense add up to more than its effective amount.", Map.of("expenseId", expenseId, "referenced", covered, "recordAmount", expense.effective())));
        }
        BigDecimal uncovered = FundMath.shortfall(expense.effective(), covered);
        return new FundExpenseCoverageView(expenseId, expense.effective(), covered, uncovered, hidden, visible, data);
    }
}
