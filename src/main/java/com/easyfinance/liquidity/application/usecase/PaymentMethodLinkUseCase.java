package com.easyfinance.liquidity.application.usecase;

import com.easyfinance.liquidity.application.port.in.LiquidityPorts.PaymentMethodLinks;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.LinkRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.PmRow;
import com.easyfinance.liquidity.application.response.LiquidityViews.LinkView;
import com.easyfinance.liquidity.application.response.LiquidityViews.PaymentMethodLinkView;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.liquidity.domain.LinkRules;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Payment method -> financial account link HISTORY. A link is in force from effective_from (default: today); a movement is attributed by ITS date, so re-linking never changes
 * how earlier movements were attributed, and movements before the first link stay unassigned. A date before today is only accepted when sent explicitly, must be after the
 * opening day of the target account, and is audited as backdated.
 */
@Service
public class PaymentMethodLinkUseCase implements PaymentMethodLinks {

    private final LiquidityContext ctx;
    private final LiquidityRepositoryPort repository;
    private com.easyfinance.shared.application.CardLinkGuardPort cardGuard;

    /** EF-11: a link change cannot silently reassign installment debts, liabilities or obligations of a card that already has history. Absent in plain unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCardGuard(com.easyfinance.shared.application.CardLinkGuardPort cardGuard) {
        this.cardGuard = cardGuard;
    }

    public PaymentMethodLinkUseCase(LiquidityContext ctx, LiquidityRepositoryPort repository) {
        this.ctx = ctx;
        this.repository = repository;
    }

    @Override
    @Transactional
    public PaymentMethodLinkView set(Long accountId, Long paymentMethodId, Long financialAccountId, LocalDate explicitFrom) {
        var user = ctx.user();
        ctx.admin(accountId);
        LocalDate today = ctx.today();
        ctx.lockAccountShared(accountId);
        if (financialAccountId != null) {
            repository.lockFinancialAccounts(accountId, List.of(financialAccountId));
        }
        repository.lockPaymentMethod(accountId, paymentMethodId);
        PmRow pm = repository.findPaymentMethod(accountId, paymentMethodId)
                .orElseThrow(() -> new NotFoundException("PAYMENT_METHOD_NOT_FOUND", "Payment method was not found."));
        LinkRow open = repository.openLink(accountId, paymentMethodId).orElse(null);

        if (financialAccountId == null) {
            if (open == null) {
                return new PaymentMethodLinkView(paymentMethodId, "UNCHANGED", null, null);
            }
            if (explicitFrom != null && !explicitFrom.equals(today)) {
                throw new BusinessRuleViolationException("LINK_UNLINK_DATE_NOT_ALLOWED", "A link can only be removed as of today.");
            }
            if (!today.isAfter(open.effectiveFrom())) {
                throw new BusinessRuleViolationException("LINK_EFFECTIVE_FROM_NOT_AFTER_CURRENT", "The link started today or later; it cannot be removed before tomorrow.");
            }
            if (cardGuard != null) {
                cardGuard.requireLinkChangeAllowed(accountId, paymentMethodId, null, today);
            }
            repository.closeLink(accountId, open.id(), LinkRules.closeDate(today), user.userId());
            ctx.audit("PAYMENT_METHOD_ACCOUNT_LINK_REMOVED", "PAYMENT_METHOD", paymentMethodId, accountId, map("effectiveTo", LinkRules.closeDate(today)),
                    linkState(open), null);
            return new PaymentMethodLinkView(paymentMethodId, "REMOVED", null, view(closed(open, LinkRules.closeDate(today))));
        }

        FaRow fa = repository.findFinancialAccount(accountId, financialAccountId).orElseThrow(FinancialAccountUseCase::notFound);
        if (!"ACTIVE".equals(pm.status())) {
            throw new BusinessRuleViolationException("PAYMENT_METHOD_INACTIVE", "The payment method is inactive.");
        }
        if (!"ACTIVE".equals(fa.status())) {
            throw new BusinessRuleViolationException("FINANCIAL_ACCOUNT_INACTIVE", "The financial account is inactive.");
        }
        LinkRules.requireCompatible(pm.type(), fa.kind());
        LocalDate effective = explicitFrom == null ? today : explicitFrom;
        boolean backdated = false;
        if (effective.isAfter(today)) {
            throw new BusinessRuleViolationException("LINK_EFFECTIVE_FROM_IN_FUTURE", "effectiveFrom cannot be after today.");
        }
        if (effective.isBefore(today)) {
            backdated = true;
            OpeningRow opening = repository.activeOpening(accountId, fa.id()).orElse(null);
            if (opening == null || !effective.isAfter(opening.balanceDate())) {
                throw new BusinessRuleViolationException("LINK_EFFECTIVE_FROM_BEFORE_OPENING",
                        "A backdated link must start after the opening balance date of the financial account" + (opening == null ? " (it has none)." : " (" + opening.balanceDate() + ")."));
            }
        }
        LinkRules.Action action = LinkRules.plan(open == null ? null : open.financialAccountId(), open == null ? null : open.effectiveFrom(), fa.id(), explicitFrom, effective);
        if (action == LinkRules.Action.NO_CHANGE) {
            return new PaymentMethodLinkView(paymentMethodId, "UNCHANGED", view(open), null);
        }
        if (cardGuard != null) {
            cardGuard.requireLinkChangeAllowed(accountId, paymentMethodId, fa.id(), effective);
        }
        LinkRow previous = null;
        if (action == LinkRules.Action.RELINK) {
            LocalDate closeDate = LinkRules.closeDate(effective);
            repository.closeLink(accountId, open.id(), closeDate, user.userId());
            previous = closed(open, closeDate);
        }
        LinkRow created = repository.insertLink(accountId, paymentMethodId, fa.id(), effective, backdated, user.userId());
        ctx.audit(action == LinkRules.Action.RELINK ? "PAYMENT_METHOD_ACCOUNT_LINK_CHANGED" : "PAYMENT_METHOD_ACCOUNT_LINK_CREATED", "PAYMENT_METHOD", paymentMethodId, accountId,
                map("effectiveFrom", effective, "backdated", backdated, "financialAccountId", fa.id()), previous == null ? null : linkState(previous), linkState(created));
        return new PaymentMethodLinkView(paymentMethodId, action == LinkRules.Action.RELINK ? "CHANGED" : "CREATED", view(created), previous == null ? null : view(previous));
    }

    @Override
    @Transactional(readOnly = true)
    public List<LinkView> history(Long accountId, Long paymentMethodId) {
        ctx.reader(accountId);
        repository.findPaymentMethod(accountId, paymentMethodId).orElseThrow(() -> new NotFoundException("PAYMENT_METHOD_NOT_FOUND", "Payment method was not found."));
        return repository.linkHistory(accountId, paymentMethodId).stream().map(PaymentMethodLinkUseCase::view).toList();
    }

    private static LinkRow closed(LinkRow r, LocalDate to) {
        return new LinkRow(r.id(), r.paymentMethodId(), r.financialAccountId(), r.effectiveFrom(), to, r.status(), r.backdated(), r.createdAt());
    }

    private static LinkView view(LinkRow r) {
        return new LinkView(r.id(), r.financialAccountId(), r.effectiveFrom(), r.effectiveTo(), r.status(), r.backdated(), r.createdAt());
    }

    private static java.util.Map<String, Object> linkState(LinkRow r) {
        return map("linkId", r.id(), "financialAccountId", r.financialAccountId(), "effectiveFrom", r.effectiveFrom(), "effectiveTo", r.effectiveTo());
    }
}
