package com.easyfinance.cards.application.service;

import com.easyfinance.cards.application.port.out.CardRepositoryPort;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.InstallmentDebt;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.MovementRow;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.StatementRow;
import com.easyfinance.cards.application.response.CardViews.AmountValue;
import com.easyfinance.cards.application.response.CardViews.AvailableView;
import com.easyfinance.cards.application.response.CardViews.BillingPeriodView;
import com.easyfinance.cards.application.response.CardViews.BillingPeriodsView;
import com.easyfinance.cards.application.response.CardViews.CardSummaryView;
import com.easyfinance.cards.application.response.CardViews.CarryView;
import com.easyfinance.cards.application.response.CardViews.ComponentComparison;
import com.easyfinance.cards.application.response.CardViews.DateValue;
import com.easyfinance.cards.application.response.CardViews.DeclaredSummary;
import com.easyfinance.cards.application.response.CardViews.DeclaredUsage;
import com.easyfinance.cards.application.response.CardViews.LimitView;
import com.easyfinance.cards.application.response.CardViews.ObligationView;
import com.easyfinance.cards.application.response.CardViews.StatementComparisonView;
import com.easyfinance.cards.application.response.CardViews.UsedComponents;
import com.easyfinance.cards.application.response.CardViews.UsedView;
import com.easyfinance.cards.domain.BillingCalendar;
import com.easyfinance.cards.domain.BillingCalendar.Declared;
import com.easyfinance.cards.domain.BillingCalendar.Period;
import com.easyfinance.cards.domain.BillingCalendar.Terms;
import com.easyfinance.cards.domain.BillingModel;
import com.easyfinance.cards.domain.BillingModel.DeclaredFigures;
import com.easyfinance.cards.domain.BillingModel.Flow;
import com.easyfinance.cards.domain.BillingModel.FlowKind;
import com.easyfinance.cards.domain.BillingModel.PeriodFigures;
import com.easyfinance.cards.domain.CardRules;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.application.service.CardLiabilityReader;
import com.easyfinance.liquidity.application.service.CompletenessService;
import com.easyfinance.liquidity.domain.BalanceMath;
import com.easyfinance.liquidity.domain.ReconciliationRules.MovementKey;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Calculated side of the cards: billing periods, payments applied (ESTIMATED_FIFO), cupo, obligations and the comparison with a declared statement. Pure reads. The card liability always comes from
 * {@link CardLiabilityReader}; this class never re-interprets a movement. Calculated and declared figures are kept apart (basis) and never corrected against each other.
 */
@Service
public class CardBillingService {

    public static final String PAYMENT_APPLICATION = BillingModel.PAYMENT_APPLICATION;
    private static final LocalDate EPOCH = LocalDate.of(1900, 1, 1);
    static final java.util.Set<String> CHARGE_TYPES = java.util.Set.of("EXPENSE_CHARGE", "DEBT_PAYMENT_CHARGE", "RECEIVABLE_DISBURSEMENT_CHARGE", "CARD_MOVEMENT_CHARGE");
    static final java.util.Set<String> CREDIT_TYPES = java.util.Set.of("CARD_MOVEMENT_CREDIT", "LOAN_DISBURSEMENT_PAYMENT", "RECEIVABLE_COLLECTION_PAYMENT");

    private final LiquidityRepositoryPort liquidity;
    private final CardRepositoryPort cards;
    private final CardLiabilityReader reader;
    private final CompletenessService completeness;

    public CardBillingService(LiquidityRepositoryPort liquidity, CardRepositoryPort cards, CardLiabilityReader reader, CompletenessService completeness) {
        this.liquidity = liquidity;
        this.cards = cards;
        this.reader = reader;
        this.completeness = completeness;
    }

    // ------------------------------------------------------------------------------------------------ model
    /** Everything computed for a card at a date. revolving = card liability (null without an opening). */
    public record Model(FaRow card, OpeningRow opening, List<Terms> terms, List<StatementRow> statements, List<Period> periods, BillingModel.Result result, BigDecimal revolving) {
        public List<PeriodFigures> figures() {
            return result.periods();
        }
    }

    static List<Flow> flows(List<MovementKey> keys) {
        List<Flow> out = new ArrayList<>();
        for (MovementKey k : keys) {
            String t = k.sourceType();
            if (CHARGE_TYPES.contains(t)) {
                out.add(new Flow(k.date(), FlowKind.CHARGE, k.signedAmount()));
            } else if (CREDIT_TYPES.contains(t)) {
                out.add(new Flow(k.date(), FlowKind.CREDIT, k.signedAmount().negate()));
            } else if ("CARD_PAYMENT".equals(t)) {
                out.add(new Flow(k.date(), FlowKind.PAYMENT, k.signedAmount().negate()));
            } else {
                throw new IllegalStateException("Unknown source_type '" + t + "' in " + BalanceMath.CARD_LIABILITY_VIEW + ": the card billing must handle every type of the liability view.");
            }
        }
        return out;
    }

    static List<Terms> terms(List<CardRepositoryPort.TermsRow> rows) {
        return rows.stream().map(r -> new Terms(r.id(), r.effectiveFrom(), r.effectiveTo(), r.creditLimit(), BillingCalendar.CutRule.valueOf(r.cutRule()), r.cutDay(),
                BillingCalendar.DueRule.valueOf(r.dueRule()), r.dueDays(), r.dueDay())).toList();
    }

    public Model model(long accountId, FaRow card, LocalDate asOf) {
        OpeningRow opening = liquidity.activeOpening(accountId, card.id()).orElse(null);
        if (opening != null && asOf.isBefore(opening.balanceDate())) {
            throw new com.easyfinance.shared.domain.BusinessRuleViolationException("ASOF_BEFORE_OPENING", "asOf (" + asOf + ") precedes the opening balance date (" + opening.balanceDate() + ").");
        }
        LocalDate after = opening == null ? EPOCH : opening.balanceDate();
        List<MovementKey> keys = liquidity.movementKeys(accountId, card.id(), "CARD", after, asOf);
        List<Terms> terms = terms(cards.listTerms(accountId, card.id(), false));
        List<StatementRow> statements = cards.listStatements(accountId, card.id(), "ACTIVE");
        LocalDate anchor = opening != null ? opening.balanceDate().plusDays(1) : keys.stream().map(MovementKey::date).min(LocalDate::compareTo).orElse(asOf);
        LocalDate first = null;
        for (Terms t : terms) {
            first = first == null || t.from().isBefore(first) ? t.from() : first;
        }
        for (StatementRow s : statements) {
            first = first == null || s.periodStart().isBefore(first) ? s.periodStart() : first;
        }
        List<Period> periods = List.of();
        if (first != null) {
            LocalDate genStart = first.isAfter(anchor) ? first : anchor;
            List<Declared> declared = statements.stream().map(s -> new Declared(s.id(), s.periodStart(), s.cutDate(), s.dueDate())).toList();
            periods = BillingCalendar.build(terms, declared, genStart, asOf);
        }
        Map<Long, DeclaredFigures> figures = new LinkedHashMap<>();
        statements.forEach(s -> figures.put(s.id(), new DeclaredFigures(s.paymentTotal(), s.minimumPayment())));
        BigDecimal openingRevolving = opening == null ? BigDecimal.ZERO : opening.amount();
        BillingModel.Result result = BillingModel.compute(periods, figures, openingRevolving, flows(keys), asOf);
        BigDecimal revolving = opening == null ? null : reader.breakdown(accountId, card.id(), opening, asOf).computed();
        return new Model(card, opening, terms, statements, periods, result, revolving);
    }

    // ------------------------------------------------------------------------------------------------ views
    private static DateValue cut(Period p) {
        return new DateValue(p.cut(), p.cutBasis());
    }

    private static DateValue due(Period p) {
        return new DateValue(p.due(), p.dueBasis());
    }

    private BillingPeriodView view(PeriodFigures f, Map<Long, StatementRow> statements) {
        Period p = f.period();
        StatementRow s = p.statementId() == null ? null : statements.get(p.statementId());
        DeclaredSummary declared = s == null ? null : new DeclaredSummary(s.id(), s.statementTotal(), s.paymentTotal(), s.minimumPayment(), s.minimumPayment() != null);
        return new BillingPeriodView(p.index(), p.start(), cut(p), due(p), f.status().name(), f.overdueKind() == null ? null : f.overdueKind().name(), f.minimumKnown(), f.minimumPayment(),
                f.minimumKnown() ? "DECLARED" : null, f.previousUnpaid(), f.charges(), f.credits(), f.paymentsInPeriod(), f.totalDue(), f.totalDueBasis(), f.paymentsApplied(), f.pending(), f.cumulativePending(),
                "ESTIMATED", PAYMENT_APPLICATION, declared, p.flags());
    }

    public List<Warning> limitations(long accountId, Model m, LocalDate asOf) {
        List<Warning> out = new ArrayList<>(completeness.forFinancialAccount(accountId, m.card(), m.opening(), asOf).limitations());
        if (m.terms().isEmpty()) {
            out.add(new Warning("CARD_TERMS_MISSING", "No billing terms are declared: cut and due dates cannot be estimated (only declared statements are shown).", Map.of()));
        }
        if (m.opening() != null) {
            var comp = cards.activeComposition(accountId, m.card().id()).orElse(null);
            for (String code : CardRules.openingStatus(comp == null ? BigDecimal.ZERO : comp.revolvingBalance(), m.opening().amount(), comp != null, true)) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("openingAmount", m.opening().amount());
                if (comp != null) {
                    d.put("revolvingBalance", comp.revolvingBalance());
                    d.put("difference", m.opening().amount().subtract(comp.revolvingBalance()));
                }
                if (!"INSTALLMENT_CAPITAL_EXCEEDS_DECLARED_TOTAL".equals(code)) {
                    out.add(new Warning(code, code.equals("CARD_OPENING_MISMATCH")
                            ? "The EF-08 opening of the card is not the revolving balance of its opening composition."
                            : "The opening composition (declared total, installment capital, revolving balance) is not registered, so the capital of installment purchases may be counted twice.", d));
                }
            }
        }
        return out;
    }

    public List<Warning> dataWarnings(long accountId, Model m) {
        List<Warning> out = new ArrayList<>();
        if (m.opening() != null) {
            var comp = cards.activeComposition(accountId, m.card().id()).orElse(null);
            if (comp != null && comp.revolvingBalance().signum() < 0) {
                out.add(new Warning("INSTALLMENT_CAPITAL_EXCEEDS_DECLARED_TOTAL", "The installment capital linked to the card exceeds the declared total of the opening: review the linked debts / payment method.",
                        Map.of("declaredTotal", comp.declaredTotal(), "installmentCapital", comp.installmentCapital())));
            }
        }
        if (!"ACTIVE".equals(m.card().status()) && m.revolving() != null && m.revolving().signum() > 0) {
            out.add(new Warning("INACTIVE_CARD_WITH_BALANCE", "The card is inactive but keeps a residual liability that still counts in the liability, the position and the obligations.",
                    Map.of("financialAccountId", m.card().id(), "inactive", true, "balance", m.revolving())));
        }
        for (PeriodFigures f : m.figures()) {
            for (String flag : f.period().flags()) {
                if (flag.equals("TRANSITION_BILLING_PERIOD") || flag.equals("SHORT_BILLING_PERIOD") || flag.equals("LONG_BILLING_PERIOD") || flag.equals("CUT_DATE_DIFFERS_FROM_RULE")) {
                    out.add(new Warning(flag, "Billing period " + f.period().start() + ".." + f.period().cut() + ": " + flag + ".", Map.of("periodIndex", f.period().index(), "periodStart", f.period().start().toString())));
                }
            }
        }
        for (StatementRow s : m.statements()) {
            BigDecimal diff = CardRules.componentsDifference(s.previousBalance(), s.purchases(), s.installments(), s.interest(), s.fees(), s.otherCharges(), s.credits(), s.payments(), s.statementTotal());
            if (diff != null && diff.signum() != 0) {
                out.add(new Warning("STATEMENT_COMPONENTS_INCONSISTENT", "The declared components of statement " + s.id() + " do not add up to its declared total (the bank commands: nothing is rejected).",
                        Map.of("statementId", s.id(), "difference", diff)));
            }
        }
        return out;
    }

    public BillingPeriodsView periods(long accountId, FaRow card, LocalDate asOf, LocalDate from, LocalDate to) {
        Model m = model(accountId, card, asOf);
        Map<Long, StatementRow> byId = new LinkedHashMap<>();
        m.statements().forEach(s -> byId.put(s.id(), s));
        List<BillingPeriodView> views = m.figures().stream()
                .filter(f -> (from == null || f.period().cut() == null || !f.period().cut().isBefore(from)) && (to == null || !f.period().start().isAfter(to)))
                .map(f -> view(f, byId)).toList();
        List<Warning> limitations = limitations(accountId, m, asOf);
        return new BillingPeriodsView(card.id(), asOf, new CarryView(m.result().carry().opening(), m.result().carry().applied(), m.result().carry().remaining(), "ESTIMATED"), views, PAYMENT_APPLICATION,
                BalanceMath.CARD_LIABILITY_BASIS, limitations.isEmpty() ? "COMPLETE" : "PARTIAL", limitations, dataWarnings(accountId, m));
    }

    private ObligationView obligation(FaRow card, PeriodFigures f) {
        Period p = f.period();
        return new ObligationView(card.id(), card.name(), !"ACTIVE".equals(card.status()), p.index(), p.statementId(), cut(p), due(p), f.status().name(), f.overdueKind() == null ? null : f.overdueKind().name(),
                f.totalDue(), f.totalDueBasis(), f.minimumPayment(), f.minimumKnown(), f.minimumKnown() ? "DECLARED" : null, f.pending(), f.paymentsApplied(), PAYMENT_APPLICATION);
    }

    /** Unpaid obligations of a card: closed periods with pending > 0 and the provisional open period with a due date. */
    public List<ObligationView> obligations(Model m, LocalDate asOf) {
        List<ObligationView> out = new ArrayList<>();
        var carry = m.result().carry();
        if (carry.remaining().signum() > 0 && !m.figures().isEmpty()) {
            // what the bank already billed before the first modelled period (opening balance not yet paid, FIFO): no declared due date, never invented
            out.add(new ObligationView(m.card().id(), m.card().name(), !"ACTIVE".equals(m.card().status()), -1, null, new DateValue(null, BillingCalendar.NOT_ESTIMABLE),
                    new DateValue(null, BillingCalendar.NOT_ESTIMABLE), "BILLED", null, carry.opening(), "ESTIMATED", null, false, null, carry.remaining(), carry.applied(), PAYMENT_APPLICATION));
        }
        for (PeriodFigures f : m.figures()) {
            boolean billedUnpaid = f.period().closedAt(asOf) && f.pending().signum() > 0;
            boolean openWithDue = f.status() == BillingModel.Status.OPEN && f.period().due() != null && f.pending().signum() > 0;
            if (billedUnpaid || openWithDue) {
                out.add(obligation(m.card(), f));
            }
        }
        return out;
    }

    public CardSummaryView summary(long accountId, FaRow card, LocalDate asOf) {
        Model m = model(accountId, card, asOf);
        boolean inactive = !"ACTIVE".equals(card.status());
        Terms terms = BillingCalendar.versionAt(m.terms(), asOf).orElse(null);
        LimitView limit = terms == null || terms.creditLimit() == null ? new LimitView(null, "NOT_DECLARED", terms == null ? null : terms.id(), terms == null ? null : terms.from())
                : new LimitView(terms.creditLimit(), "DECLARED", terms.id(), terms.from());
        List<InstallmentDebt> debts = m.opening() == null ? List.of() : cards.installmentDebtsAt(accountId, card.id(), asOf);
        BigDecimal capital = debts.stream().map(InstallmentDebt::principal).reduce(BigDecimal.ZERO, BigDecimal::add);
        UsedView used = m.revolving() == null ? new UsedView(null, "NOT_COMPUTABLE", new UsedComponents(null, capital, debts.stream().map(InstallmentDebt::debtId).toList()))
                : new UsedView(m.revolving().add(capital), "ESTIMATED", new UsedComponents(m.revolving(), capital, debts.stream().map(InstallmentDebt::debtId).toList()));
        AvailableView available;
        if (used.amount() == null || limit.amount() == null) {
            available = new AvailableView(null, limit.amount() == null ? "NOT_COMPUTABLE" : "NOT_COMPUTABLE", false);
        } else {
            BigDecimal av = limit.amount().subtract(used.amount());
            available = new AvailableView(av, "ESTIMATED", av.signum() < 0);
        }
        StatementRow last = m.statements().stream().filter(s -> !s.cutDate().isAfter(asOf)).max(Comparator.comparing(StatementRow::cutDate)).orElse(null);
        DeclaredUsage declared = last == null ? null : new DeclaredUsage(last.id(), last.cutDate(), last.declaredCreditLimit(), last.declaredUsed(), last.declaredAvailable(), "DECLARED");
        List<PeriodFigures> figs = m.figures();
        PeriodFigures open = figs.isEmpty() ? null : figs.get(figs.size() - 1).status() == BillingModel.Status.OPEN ? figs.get(figs.size() - 1) : null;
        List<PeriodFigures> closed = figs.stream().filter(f -> f.status() != BillingModel.Status.OPEN).toList();
        BigDecimal billed = m.result().carry().remaining().add(closed.stream().map(PeriodFigures::pending).reduce(BigDecimal.ZERO, BigDecimal::add));
        BigDecimal unbilled = open == null ? BigDecimal.ZERO : open.pending();
        DateValue nextCut = open == null ? new DateValue(null, BillingCalendar.NOT_ESTIMABLE) : cut(open.period());
        PeriodFigures nextDuePeriod = closed.stream().filter(f -> f.pending().signum() > 0 && f.period().due() != null).min(Comparator.comparing(f -> f.period().due())).orElse(null);
        DateValue nextDue = nextDuePeriod != null ? due(nextDuePeriod.period()) : open != null ? due(open.period()) : new DateValue(null, BillingCalendar.NOT_ESTIMABLE);
        PeriodFigures obligationSource = nextDuePeriod != null ? nextDuePeriod : closed.stream().filter(f -> f.pending().signum() > 0).findFirst().orElse(null);
        String status = figs.isEmpty() ? "NO_PERIODS" : closed.stream().anyMatch(f -> f.status() == BillingModel.Status.OVERDUE) ? "OVERDUE"
                : closed.stream().anyMatch(f -> f.status() == BillingModel.Status.PARTIALLY_PAID) ? "PARTIALLY_PAID" : closed.stream().anyMatch(f -> f.status() == BillingModel.Status.BILLED) ? "BILLED"
                : closed.isEmpty() ? "OPEN" : "PAID";
        String overdueKind = closed.stream().filter(f -> f.status() == BillingModel.Status.OVERDUE).map(f -> f.overdueKind().name()).findFirst().orElse(null);
        List<Warning> limitations = limitations(accountId, m, asOf);
        List<Warning> data = new ArrayList<>(dataWarnings(accountId, m));
        if (available.overLimit()) {
            data.add(new Warning("OVER_LIMIT", "The estimated used amount exceeds the declared credit limit.", Map.of("limit", limit.amount(), "used", used.amount())));
        }
        String openingStatus = m.opening() == null ? "NOT_INITIALIZED" : limitations.stream().map(Warning::code).filter(c -> c.startsWith("CARD_OPENING")).findFirst().orElse("OK");
        return new CardSummaryView(card.id(), card.name(), card.status(), inactive, card.ownerParticipantId(), asOf, limit, used, available, declared, nextCut, nextDue,
                new AmountValue(billed, "ESTIMATED"), new AmountValue(unbilled, "ESTIMATED"), new AmountValue(used.amount(), used.amount() == null ? "NOT_COMPUTABLE" : "ESTIMATED"), status, overdueKind,
                obligationSource == null ? null : obligation(card, obligationSource), PAYMENT_APPLICATION, BalanceMath.CARD_LIABILITY_BASIS, openingStatus, limitations.isEmpty() ? "COMPLETE" : "PARTIAL", limitations, data);
    }

    // ------------------------------------------------------------------------------------------------ comparison with a declared statement
    private static BigDecimal diff(BigDecimal declared, BigDecimal calculated) {
        return declared == null || calculated == null ? null : declared.subtract(calculated);
    }

    private static ComponentComparison component(String name, BigDecimal declared, BigDecimal calculated) {
        return new ComponentComparison(name, declared, calculated, diff(declared, calculated), declared == null ? "NOT_DECLARED" : "DECLARED", calculated == null ? "NOT_COMPUTABLE" : "ESTIMATED");
    }

    public record Comparison(StatementComparisonView view, boolean reconcilable) {
    }

    /** Calculated figures of the period of the statement vs what the bank declared, component by component. Writes nothing. */
    public Comparison comparison(long accountId, FaRow card, StatementRow s) {
        OpeningRow opening = liquidity.activeOpening(accountId, card.id()).orElse(null);
        boolean reconcilable = opening != null && "ACTIVE".equals(s.status()) && s.periodStart().isAfter(opening.balanceDate());
        List<Warning> limitations = new ArrayList<>();
        if (opening == null) {
            limitations.add(new Warning("ACCOUNT_NOT_INITIALIZED", "The card has no opening balance: nothing can be calculated.", Map.of()));
        } else if (!s.periodStart().isAfter(opening.balanceDate())) {
            limitations.add(new Warning("STATEMENT_BEFORE_OPENING", "The statement starts on or before the opening of the card: it is a read-only declared statement, it cannot be reconciled.",
                    Map.of("openingDate", opening.balanceDate().toString(), "periodStart", s.periodStart().toString())));
        }
        if ("CANCELLED".equals(s.status())) {
            limitations.add(new Warning("STATEMENT_CANCELLED", "The statement is cancelled.", Map.of()));
        }
        BigDecimal purchases = null;
        BigDecimal installments = null;
        BigDecimal interest = null;
        BigDecimal fees = null;
        BigDecimal other = null;
        BigDecimal credits = null;
        BigDecimal payments = null;
        BigDecimal previous = null;
        BigDecimal total = null;
        String hash;
        if (opening != null) {
            List<MovementKey> inPeriod = liquidity.movementKeys(accountId, card.id(), "CARD", s.periodStart().minusDays(1), s.cutDate());
            List<MovementRow> moves = cards.activeMovements(accountId, card.id(), s.periodStart(), s.cutDate());
            if (reconcilable) {
                BigDecimal charges = BigDecimal.ZERO;
                credits = BigDecimal.ZERO;
                payments = BigDecimal.ZERO;
                for (MovementKey k : inPeriod) {
                    if (CHARGE_TYPES.contains(k.sourceType()) && !"CARD_MOVEMENT_CHARGE".equals(k.sourceType())) {
                        charges = charges.add(k.signedAmount());
                    } else if (CREDIT_TYPES.contains(k.sourceType())) {
                        credits = credits.add(k.signedAmount().negate());
                    } else if ("CARD_PAYMENT".equals(k.sourceType())) {
                        payments = payments.add(k.signedAmount().negate());
                    } else if (!CHARGE_TYPES.contains(k.sourceType())) {
                        throw new IllegalStateException("Unknown source_type '" + k.sourceType() + "'");
                    }
                }
                interest = BigDecimal.ZERO;
                fees = BigDecimal.ZERO;
                other = BigDecimal.ZERO;
                for (MovementRow mv : moves) {
                    if ("CREDIT".equals(mv.direction())) {
                        continue;
                    }
                    String comp = CardRules.component(mv.kind(), null);
                    switch (comp) {
                        case "INTEREST" -> interest = interest.add(mv.amount());
                        case "FEES" -> fees = fees.add(mv.amount());
                        default -> other = other.add(mv.amount());
                    }
                    if ("CLASSIFY_EXISTING_EXPENSE".equals(mv.recordingMode())) {
                        charges = charges.subtract(mv.amount());
                    }
                }
                purchases = charges;
                installments = cards.installmentPayments(accountId, card.id(), s.periodStart(), s.cutDate()).stream().map(CardRepositoryPort.InstallmentPayment::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
                LocalDate beforeStart = s.periodStart().minusDays(1);
                BigDecimal capitalBefore = cards.installmentDebtsAt(accountId, card.id(), beforeStart).stream().map(InstallmentDebt::principal).reduce(BigDecimal.ZERO, BigDecimal::add);
                BigDecimal capitalCut = cards.installmentDebtsAt(accountId, card.id(), s.cutDate()).stream().map(InstallmentDebt::principal).reduce(BigDecimal.ZERO, BigDecimal::add);
                previous = reader.breakdown(accountId, card.id(), opening, beforeStart).computed().add(capitalBefore);
                total = reader.breakdown(accountId, card.id(), opening, s.cutDate()).computed().add(capitalCut);
            }
            hash = hash(accountId, card, s, opening);
        } else {
            hash = CardRules.sha256("noopening|" + s.id() + '|' + s.status());
        }
        List<ComponentComparison> components = List.of(component("PREVIOUS_BALANCE", s.previousBalance(), previous), component("PURCHASES", s.purchases(), purchases), component("INSTALLMENTS", s.installments(), installments),
                component("INTEREST", s.interest(), interest), component("FEES", s.fees(), fees), component("OTHER_CHARGES", s.otherCharges(), other), component("CREDITS", s.credits(), credits),
                component("PAYMENTS", s.payments(), payments), component("STATEMENT_TOTAL", s.statementTotal(), total));
        BigDecimal totalDifference = diff(s.statementTotal(), total);
        List<Warning> data = new ArrayList<>();
        BigDecimal incoherence = CardRules.componentsDifference(s.previousBalance(), s.purchases(), s.installments(), s.interest(), s.fees(), s.otherCharges(), s.credits(), s.payments(), s.statementTotal());
        if (incoherence != null && incoherence.signum() != 0) {
            data.add(new Warning("STATEMENT_COMPONENTS_INCONSISTENT", "The declared components do not add up to the declared total.", Map.of("difference", incoherence)));
        }
        if (reconcilable) {
            limitations.addAll(completeness.forFinancialAccount(accountId, card, opening, s.cutDate()).limitations());
        }
        return new Comparison(new StatementComparisonView(s.id(), card.id(), s.periodStart(), s.cutDate(), s.status(), components, totalDifference, hash, reconcilable && limitations.isEmpty() ? "COMPLETE" : "PARTIAL",
                reconcilable, limitations, data), reconcilable);
    }

    /** Hash of everything the calculated side of the comparison depends on (see the V48 comment): changes when a relevant movement is created, cancelled, replaced or edited. */
    public String hash(long accountId, FaRow card, StatementRow s, OpeningRow opening) {
        StringBuilder sb = new StringBuilder("card|").append(card.id()).append("|stmt:").append(s.id()).append(':').append(s.status()).append(':').append(s.periodStart()).append(':').append(s.cutDate()).append(':')
                .append(s.statementTotal().stripTrailingZeros().toPlainString());
        sb.append("|opening:").append(opening.id()).append(':').append(opening.balanceDate()).append(':').append(opening.amount().stripTrailingZeros().toPlainString());
        cards.listTerms(accountId, card.id(), false).forEach(t -> sb.append("|terms:").append(t.id()).append(':').append(t.effectiveFrom()).append(':').append(t.effectiveTo()));
        liquidity.movementKeys(accountId, card.id(), "CARD", opening.balanceDate(), s.cutDate())
                .forEach(k -> sb.append('|').append(k.date()).append(':').append(k.sourceType()).append(':').append(k.sourceId()).append(':').append(k.signedAmount().stripTrailingZeros().toPlainString()));
        cards.activeMovements(accountId, card.id(), opening.balanceDate().plusDays(1), s.cutDate())
                .forEach(mv -> sb.append("|cm:").append(mv.id()).append(':').append(mv.kind()).append(':').append(mv.recordingMode()).append(':').append(mv.amount().stripTrailingZeros().toPlainString()));
        cards.installmentPayments(accountId, card.id(), s.periodStart(), s.cutDate()).forEach(p -> sb.append("|ip:").append(p.id()).append(':').append(p.amount().stripTrailingZeros().toPlainString()));
        for (LocalDate d : List.of(s.periodStart().minusDays(1), s.cutDate())) {
            cards.installmentDebtsAt(accountId, card.id(), d).forEach(x -> sb.append("|id:").append(d).append(':').append(x.debtId()).append(':').append(x.principal().stripTrailingZeros().toPlainString()));
        }
        return CardRules.sha256(sb.toString());
    }
}
