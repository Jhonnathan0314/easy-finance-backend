package com.easyfinance.cards.application.usecase;

import com.easyfinance.cards.application.response.CardViews.BillingPeriodsView;
import com.easyfinance.cards.application.response.CardViews.CardSummaryView;
import com.easyfinance.cards.application.response.CardViews.CardsOverviewView;
import com.easyfinance.cards.application.response.CardViews.ObligationView;
import com.easyfinance.cards.application.response.CardViews.ObligationsView;
import com.easyfinance.cards.application.service.CardAccess;
import com.easyfinance.cards.application.service.CardBillingService;
import com.easyfinance.cards.application.service.CardBillingService.Model;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.liquidity.domain.BalanceMath;
import com.easyfinance.liquidity.domain.FinancialAccountKind;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Read side of the cards: summary, overview of all the cards, billing periods and obligations. Pure reads (REPEATABLE-like consistency is not needed: every call recomputes from the views). */
@Service
public class CardQueryUseCase {

    private final LiquidityContext ctx;
    private final CardAccess access;
    private final CardBillingService billing;
    private final LiquidityRepositoryPort liquidity;

    public CardQueryUseCase(LiquidityContext ctx, CardAccess access, CardBillingService billing, LiquidityRepositoryPort liquidity) {
        this.ctx = ctx;
        this.access = access;
        this.billing = billing;
        this.liquidity = liquidity;
    }

    private LocalDate asOf(LocalDate v) {
        LocalDate today = ctx.today();
        if (v != null && v.isAfter(today)) {
            throw new BusinessRuleViolationException("ASOF_IN_FUTURE", "asOf cannot be after today (" + today + ").");
        }
        return v == null ? today : v;
    }

    @Transactional(readOnly = true)
    public CardSummaryView summary(Long accountId, Long financialAccountId, LocalDate asOf) {
        access.reader(accountId);
        return billing.summary(accountId, access.card(accountId, financialAccountId), asOf(asOf));
    }

    @Transactional(readOnly = true)
    public BillingPeriodsView periods(Long accountId, Long financialAccountId, LocalDate asOf, LocalDate from, LocalDate to) {
        access.reader(accountId);
        if (from != null && to != null && from.isAfter(to)) {
            throw new BusinessRuleViolationException("DATE_RANGE_INVALID", "from cannot be after to.");
        }
        return billing.periods(accountId, access.card(accountId, financialAccountId), asOf(asOf), from, to);
    }

    /** All the cards of the account, inactive ones only when they keep a liability. */
    @Transactional(readOnly = true)
    public CardsOverviewView overview(Long accountId, LocalDate asOfParam) {
        access.reader(accountId);
        LocalDate asOf = asOf(asOfParam);
        List<CardSummaryView> cards = new ArrayList<>();
        BigDecimal liability = BigDecimal.ZERO;
        BigDecimal used = BigDecimal.ZERO;
        List<Warning> data = new ArrayList<>();
        for (FaRow fa : liquidity.listFinancialAccounts(accountId, null, FinancialAccountKind.CREDIT_CARD)) {
            if (liquidity.activeOpening(accountId, fa.id()).isPresent() && asOf.isBefore(liquidity.activeOpening(accountId, fa.id()).get().balanceDate())) {
                continue;
            }
            CardSummaryView s = billing.summary(accountId, fa, asOf);
            boolean hasBalance = s.used().amount() != null && s.used().amount().signum() > 0;
            if (!"ACTIVE".equals(fa.status()) && !hasBalance) {
                continue;
            }
            cards.add(s);
            if (s.used().components().revolvingLiability() != null) {
                liability = liability.add(s.used().components().revolvingLiability());
            }
            if (s.used().amount() != null) {
                used = used.add(s.used().amount());
            }
            data.addAll(s.dataWarnings().stream().filter(w -> w.code().equals("INACTIVE_CARD_WITH_BALANCE")).toList());
        }
        return new CardsOverviewView(asOf, cards, liability, used, BalanceMath.CARD_LIABILITY_BASIS, CardBillingService.PAYMENT_APPLICATION, data);
    }

    /** Unpaid obligations of every card between from and to (due date); no due date = never invented, listed with a NOT_ESTIMABLE date. */
    @Transactional(readOnly = true)
    public ObligationsView obligations(Long accountId, LocalDate asOfParam, LocalDate from, LocalDate to) {
        access.reader(accountId);
        LocalDate asOf = asOf(asOfParam);
        LocalDate f = from == null ? asOf : from;
        LocalDate t = to == null ? asOf.plusDays(30) : to;
        if (f.isAfter(t)) {
            throw new BusinessRuleViolationException("DATE_RANGE_INVALID", "from cannot be after to.");
        }
        List<ObligationView> out = new ArrayList<>();
        List<Warning> data = new ArrayList<>();
        for (FaRow fa : liquidity.listFinancialAccounts(accountId, null, FinancialAccountKind.CREDIT_CARD)) {
            var opening = liquidity.activeOpening(accountId, fa.id());
            if (opening.isEmpty() || asOf.isBefore(opening.get().balanceDate())) {
                continue;
            }
            Model m = billing.model(accountId, fa, asOf);
            for (ObligationView o : billing.obligations(m, asOf)) {
                LocalDate due = o.due().date();
                boolean overdue = "OVERDUE".equals(o.status());
                if (due == null || overdue || (!due.isBefore(f) && !due.isAfter(t))) {
                    out.add(o);
                }
            }
            data.addAll(billing.dataWarnings(accountId, m).stream().filter(w -> w.code().equals("INACTIVE_CARD_WITH_BALANCE")).toList());
        }
        out.sort(java.util.Comparator.comparing((ObligationView o) -> o.due().date() == null ? LocalDate.MAX : o.due().date()).thenComparing(ObligationView::financialAccountId));
        BigDecimal dueTotal = out.stream().map(ObligationView::pending).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal minimum = out.stream().filter(ObligationView::minimumKnown).map(o -> o.minimumPayment().min(o.pending())).reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean allKnown = out.stream().allMatch(ObligationView::minimumKnown);
        return new ObligationsView(f, t, asOf, out, dueTotal, minimum, allKnown, "ESTIMATED", CardBillingService.PAYMENT_APPLICATION, data);
    }
}
