package com.easyfinance.cards.application.service;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.liquidity.domain.FinancialAccountKind;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;

/**
 * Authorization of the card endpoints (D12): any ACTIVE member of the account reads every card; writing requires the account to be active and an ACCOUNT_ADMIN or the ACCOUNT_MEMBER that owns THAT card
 * (403 CARD_ACCOUNT_NOT_ALLOWED otherwise). A financial account that is not a credit card is 422 CARD_ACCOUNT_INVALID; one of another account does not exist (404).
 */
@Service
public class CardAccess {

    public static final String NOT_ALLOWED = "CARD_ACCOUNT_NOT_ALLOWED";

    public record Actor(long participantId, long userId, boolean admin) {
    }

    private final LiquidityContext ctx;
    private final LiquidityRepositoryPort liquidity;

    public CardAccess(LiquidityContext ctx, LiquidityRepositoryPort liquidity) {
        this.ctx = ctx;
        this.liquidity = liquidity;
    }

    public AccountAccess reader(long accountId) {
        return ctx.reader(accountId);
    }

    public Actor writer(long accountId) {
        AccountAccess access = ctx.writer(accountId);
        return new Actor(access.membership().participantId(), ctx.user().userId(), access.membership().role() == AccountParticipantRole.ACCOUNT_ADMIN);
    }

    public static NotFoundException notFound() {
        return new NotFoundException("FINANCIAL_ACCOUNT_NOT_FOUND", "Financial account was not found.");
    }

    /** The card (any status) or 404 / 422. No locking. */
    public FaRow card(long accountId, long financialAccountId) {
        FaRow fa = liquidity.findFinancialAccount(accountId, financialAccountId).orElseThrow(CardAccess::notFound);
        if (fa.kind() != FinancialAccountKind.CREDIT_CARD) {
            throw new BusinessRuleViolationException("CARD_ACCOUNT_INVALID", "The financial account is not a credit card.");
        }
        return fa;
    }

    /** Ownership rule of the writers. Call after the account lock. */
    public void requireMayWrite(Actor actor, FaRow card) {
        if (!actor.admin() && !java.util.Objects.equals(card.ownerParticipantId(), actor.participantId())) {
            throw new ForbiddenOperationException(NOT_ALLOWED, "Only an administrator, or the member that owns this card, can change it.");
        }
    }
}
