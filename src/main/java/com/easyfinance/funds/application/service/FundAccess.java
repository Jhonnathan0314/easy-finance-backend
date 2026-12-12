package com.easyfinance.funds.application.service;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.funds.application.port.out.FundRepositoryPort;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.FundRow;
import com.easyfinance.funds.domain.FundRules;
import com.easyfinance.funds.domain.ReservationMath.Viewer;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;

/** Authorization and visibility of the funds (R10): roles of the account + privacy of the individual funds. A fund the caller may not see is reported as not found. */
@Service
public class FundAccess {

    public static final String OPERATION_NOT_ALLOWED = "FUND_OPERATION_NOT_ALLOWED";
    public static final String FINANCIAL_ACCOUNT_NOT_ALLOWED = "FUND_FINANCIAL_ACCOUNT_NOT_ALLOWED";

    public record Actor(long participantId, long userId, boolean admin) {
        public Viewer viewer() {
            return new Viewer(participantId, admin);
        }
    }

    private final LiquidityContext ctx;
    private final FundRepositoryPort repository;

    public FundAccess(LiquidityContext ctx, FundRepositoryPort repository) {
        this.ctx = ctx;
        this.repository = repository;
    }

    public Actor reader(long accountId) {
        return actor(ctx.reader(accountId));
    }

    public Actor writer(long accountId) {
        return actor(ctx.writer(accountId));
    }

    private Actor actor(AccountAccess access) {
        return new Actor(access.membership().participantId(), ctx.user().userId(), access.membership().role() == AccountParticipantRole.ACCOUNT_ADMIN);
    }

    public static NotFoundException fundNotFound() {
        return new NotFoundException("FUND_NOT_FOUND", "Fund was not found.");
    }

    public FundRow visible(long accountId, long fundId, Actor actor) {
        FundRow f = repository.findFund(accountId, fundId).orElseThrow(FundAccess::fundNotFound);
        return requireVisible(f, actor);
    }

    /** Locks the fund FOR UPDATE (after the account / idempotency locks) and checks visibility. */
    public FundRow visibleLocked(long accountId, long fundId, Actor actor) {
        FundRow f = repository.lockFund(accountId, fundId).orElseThrow(FundAccess::fundNotFound);
        return requireVisible(f, actor);
    }

    private static FundRow requireVisible(FundRow f, Actor actor) {
        if (!FundRules.canSee(actor.admin(), actor.participantId(), f.scope(), f.ownerParticipantId())) {
            throw fundNotFound();
        }
        return f;
    }

    public static void requireManage(Actor actor, FundRow f) {
        if (!FundRules.canManage(actor.admin(), actor.participantId(), f.scope(), f.ownerParticipantId())) {
            throw new ForbiddenOperationException(OPERATION_NOT_ALLOWED, "Only an administrator, or the owner of an individual fund, can manage this fund.");
        }
    }
}
