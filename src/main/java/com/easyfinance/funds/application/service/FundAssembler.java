package com.easyfinance.funds.application.service;

import com.easyfinance.funds.application.port.out.FundRepositoryPort;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.FundRow;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.HistoryRow;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.MovementRow;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.ReferenceIssue;
import com.easyfinance.funds.application.response.FundViews.FundView;
import com.easyfinance.funds.application.response.FundViews.FundHeld;
import com.easyfinance.funds.application.response.FundViews.FundMovementView;
import com.easyfinance.funds.application.response.FundViews.FundReconciliation;
import com.easyfinance.funds.application.response.FundViews.FundSuggestedContribution;
import com.easyfinance.funds.application.response.FundViews.FundTarget;
import com.easyfinance.funds.application.response.FundViews.FundTargetHistoryView;
import com.easyfinance.funds.application.service.FundLiquidityReader.AccountBalance;
import com.easyfinance.funds.domain.FundMath;
import com.easyfinance.funds.domain.FundMath.Suggestion;
import com.easyfinance.funds.domain.FundRules;
import com.easyfinance.funds.domain.FundState;
import com.easyfinance.funds.domain.ReservationMath.Viewer;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** Builds the read models of a fund (balance, shortfall, coverage, suggested contribution, held-account reconciliation, data warnings) from the movements. Pure reads. */
@Service
public class FundAssembler {

    /**
     * Cycle mode of the suggestions (EF-07). Default (no override): the account's operative cycles (FINANCIAL_CYCLE resolver: stored validities with their transition, calendar months before the first one).
     * Explicit periodType / cycleStartDay are an override (CALENDAR_MONTH, FINANCIAL_CYCLE = operative, RETROSPECTIVE_CYCLE + cycleStartDay).
     */
    public record CycleMode(PeriodType type, Integer cycleStartDay, boolean override) {
        public static CycleMode account() {
            return new CycleMode(PeriodType.FINANCIAL_CYCLE, null, false);
        }
    }

    /** Per-request cache: balances, all funds, liquid balances and reference issues are read at most once. */
    public final class Ctx {
        private final long accountId;
        private final LocalDate today;
        private final PeriodResolver resolver;
        private final CycleMode mode;
        private Map<Long, BigDecimal> balances;
        private List<FundRow> funds;
        private List<AccountBalance> liquid;
        private Map<Long, List<ReferenceIssue>> issues;

        private Ctx(long accountId, LocalDate today, CycleMode mode) {
            this.accountId = accountId;
            this.today = today;
            this.mode = mode;
            this.resolver = periods.resolver(accountId, mode.type(), mode.cycleStartDay());
        }

        public PeriodResolver resolver() {
            return resolver;
        }

        public CycleMode mode() {
            return mode;
        }

        public LocalDate today() {
            return today;
        }

        public ResolvedPeriod currentCycle() {
            return resolver.resolveDate(today);
        }

        /** Type reported: the requested one on an override; the type actually resolved for the current cycle (CALENDAR_MONTH or FINANCIAL_CYCLE) on the account's own cycles. */
        public String periodType() {
            return mode.override() ? mode.type().name() : currentCycle().type().name();
        }

        /** Start day in force for the current label (1 = calendar month). */
        public int cycleStartDay() {
            return resolver.startDay(currentCycle().label());
        }

        public String cycleSource() {
            return mode.override() ? "OVERRIDE" : "ACCOUNT_CONFIG";
        }

        public BigDecimal balance(long fundId) {
            if (balances == null) {
                balances = repository.balancesAt(accountId, today);
            }
            return balances.getOrDefault(fundId, BigDecimal.ZERO);
        }

        public void balanceOverride(long fundId, BigDecimal value) {
            balance(fundId);
            balances.put(fundId, value);
        }

        List<FundRow> funds() {
            if (funds == null) {
                funds = repository.listFunds(accountId, null, null, null);
            }
            return funds;
        }

        List<AccountBalance> liquid() {
            if (liquid == null) {
                liquid = liquidity.usableLiquid(accountId, today);
            }
            return liquid;
        }

        List<ReferenceIssue> issues(long fundId) {
            if (issues == null) {
                issues = repository.referenceIssues(accountId, funds().stream().map(FundRow::id).toList()).stream().collect(Collectors.groupingBy(ReferenceIssue::fundId));
            }
            return issues.getOrDefault(fundId, List.of());
        }
    }

    private final FundRepositoryPort repository;
    private final FundLiquidityReader liquidity;
    private final PeriodResolutionService periods;
    private com.easyfinance.shared.application.CardObligationsPort cardObligations;

    /** EF-11: informative payment reserve of the funds linked to a card. Absent in plain unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCardObligations(com.easyfinance.shared.application.CardObligationsPort cardObligations) {
        this.cardObligations = cardObligations;
    }

    private com.easyfinance.funds.application.response.FundViews.CardPaymentReserve cardReserve(Ctx ctx, FundRow f) {
        if (f.cardFinancialAccountId() == null || cardObligations == null) {
            return null;
        }
        var o = cardObligations.obligations(f.accountId(), ctx.today(), null);
        BigDecimal due = o.cards().stream().filter(c -> c.cardFinancialAccountId().equals(f.cardFinancialAccountId())).map(com.easyfinance.shared.application.CardObligationsPort.Card::dueTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal balance = ctx.funds().stream().filter(x -> f.cardFinancialAccountId().equals(x.cardFinancialAccountId()) && x.state() == com.easyfinance.funds.domain.FundState.ACTIVE)
                .map(x -> ctx.balance(x.id())).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new com.easyfinance.funds.application.response.FundViews.CardPaymentReserve(due, balance, due.subtract(balance).max(BigDecimal.ZERO), "ESTIMATED");
    }

    public FundAssembler(FundRepositoryPort repository, FundLiquidityReader liquidity, PeriodResolutionService periods) {
        this.repository = repository;
        this.liquidity = liquidity;
        this.periods = periods;
    }

    public Ctx context(long accountId, LocalDate today, CycleMode mode) {
        return new Ctx(accountId, today, mode == null ? CycleMode.account() : mode);
    }

    public static CycleMode cycleMode(String periodType, Integer cycleStartDay) {
        if (periodType == null && cycleStartDay == null) {
            return CycleMode.account();
        }
        PeriodType type;
        try {
            type = periodType == null ? PeriodType.CALENDAR_MONTH : PeriodType.valueOf(periodType);
        } catch (IllegalArgumentException ex) {
            throw new BusinessRuleViolationException("PERIOD_TYPE_INVALID", "periodType is not valid.");
        }
        return new CycleMode(type, cycleStartDay, true);
    }

    public static FundTarget target(FundRow f) {
        return new FundTarget(f.targetAmount(), f.targetDate(), f.precision().name(), f.expectedAmount(), f.recurrenceMonths());
    }

    public FundSuggestedContribution suggestion(Ctx ctx, FundRow f, BigDecimal balance) {
        ResolvedPeriod cycle = ctx.currentCycle();
        Suggestion s = FundMath.suggest(f.targetAmount(), balance, f.targetDate(), f.precision(), ctx.today(), ctx.resolver()::labelOf);
        return new FundSuggestedContribution(s.status(), s.shortfall(), s.perCycle(), s.remainingCycles(), s.remainingCyclesMax(), s.approximate(), s.rangeMin(), s.rangeMax(), ctx.periodType(),
                cycle.label().toString(), cycle.start(), cycle.end(), ctx.cycleStartDay(), ctx.cycleSource(), cycle.transition());
    }

    public FundView view(Ctx ctx, FundRow f, Viewer viewer, boolean replayed) {
        BigDecimal balance = ctx.balance(f.id());
        BigDecimal opening = repository.activeOpening(f.accountId(), f.id()).map(MovementRow::amount).orElse(null);
        BigDecimal shortfall = FundMath.shortfall(f.targetAmount(), balance);
        BigDecimal coverage = FundMath.coverage(f.targetAmount(), balance);
        FundHeld held = f.heldFinancialAccountId() == null ? null : held(ctx, f, balance, viewer);
        List<Warning> warnings = new ArrayList<>();
        for (ReferenceIssue i : ctx.issues(f.id())) {
            warnings.add(issueWarning(i));
        }
        return new FundView(f.id(), f.name(), f.kind().name(), f.scope().name(), f.ownerParticipantId(), f.state().name(), f.notes(), f.version(), f.renewalCount(), f.heldFinancialAccountId(), target(f), balance,
                opening, shortfall, coverage, coverage != null && coverage.compareTo(BigDecimal.ONE) > 0, suggestion(ctx, f, balance), held, warnings, ctx.today(), f.createdAt(), f.updatedAt(), replayed, f.cardFinancialAccountId(), cardReserve(ctx, f));
    }

    public static Warning issueWarning(ReferenceIssue i) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("fundId", i.fundId());
        d.put("movementId", i.movementId());
        d.put("recordKind", i.kind());
        d.put("recordId", i.recordId());
        d.put("referenced", i.referenced());
        d.put("recordAmount", i.recordAmount());
        return new Warning(i.code(), "EXPENSE".equals(i.kind())
                ? (i.code().equals("FUND_REFERENCE_EXCEEDS_RECORD") ? "The utilizations that reference the expense add up to more than its effective amount." : "A utilization references an expense that is no longer active.")
                : (i.code().equals("FUND_REFERENCE_EXCEEDS_RECORD") ? "The contributions that reference the transfer add up to more than its amount." : "A contribution references a transfer that is no longer active."), d);
    }

    private FundHeld held(Ctx ctx, FundRow f, BigDecimal balance, Viewer viewer) {
        Optional<FundRepositoryPort.FaRow> fa = repository.findFinancialAccount(f.accountId(), f.heldFinancialAccountId());
        if (fa.isEmpty()) {
            return new FundHeld(f.heldFinancialAccountId(), null, null, null, null, null);
        }
        FundRepositoryPort.FaRow a = fa.get();
        FundReconciliation reconciliation = null;
        boolean mayCompare = viewer.admin() || (a.ownerParticipantId() != null && a.ownerParticipantId() == viewer.participantId());
        if (mayCompare) {
            Optional<AccountBalance> account = ctx.liquid().stream().filter(x -> x.id() == a.id()).findFirst();
            if (account.isEmpty()) {
                reconciliation = new FundReconciliation(null, null, null, "NOT_AVAILABLE", "The held financial account has no computable balance at this date.");
            } else {
                BigDecimal others = BigDecimal.ZERO;
                for (FundRow o : ctx.funds()) {
                    if (o.id() != f.id() && o.state() == FundState.ACTIVE && java.util.Objects.equals(o.heldFinancialAccountId(), a.id())) {
                        others = others.add(ctx.balance(o.id()));
                    }
                }
                BigDecimal share = account.get().balance().subtract(others);
                BigDecimal diff = balance.subtract(share);
                reconciliation = new FundReconciliation(account.get().balance(), share, diff, diff.signum() == 0 ? "MATCHED" : "DIFFERENCE",
                        "Informational: the fund balance is derived from its movements and is never adjusted to the account balance.");
            }
        }
        return new FundHeld(a.id(), a.name(), a.kind(), a.ownerParticipantId(), a.status(), reconciliation);
    }

    public static FundMovementView movement(MovementRow m) {
        return new FundMovementView(m.id(), m.fundId(), m.type().name(), m.amount(), m.date(), m.mode().name(), m.transferId(), m.expenseId(), m.participantId(), m.reason(), m.status(), m.cancelReason(),
                m.replacesMovementId(), m.createdAt(), m.cardPaymentTransferId());
    }

    public static FundTargetHistoryView history(HistoryRow h) {
        return new FundTargetHistoryView(h.id(), h.changeType(), h.sequenceNumber(), new FundTarget(h.previousTargetAmount(), h.previousTargetDate(), h.previousPrecision().name(), h.previousExpectedAmount(), h.previousRecurrenceMonths()),
                h.previousState().name(), new FundTarget(h.newTargetAmount(), h.newTargetDate(), h.newPrecision().name(), h.newExpectedAmount(), h.newRecurrenceMonths()), h.balanceAtChange(), h.reason(), h.changedAt(), h.changedBy());
    }

    public Viewer viewer(boolean admin, long participantId) {
        return new Viewer(participantId, admin);
    }

    public boolean visible(Viewer v, FundRow f) {
        return FundRules.canSee(v.admin(), v.participantId(), f.scope(), f.ownerParticipantId());
    }
}
