package com.easyfinance.receivables.application.service;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Component;

/** Authentication and per-account authorization of the receivables module (same rules as debts: active member; writes need an active account). */
@Component
public class ReceivableAccess {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService authorization;

    public ReceivableAccess(CurrentUserProvider currentUserProvider, AccountAuthorizationService authorization) {
        this.currentUserProvider = currentUserProvider;
        this.authorization = authorization;
    }

    public CurrentUser writer(Long accountId) {
        CurrentUser user = currentUser();
        authorization.requireActiveMemberForActiveAccount(accountId, user.participantId());
        return user;
    }

    public CurrentUser reader(Long accountId) {
        CurrentUser user = currentUser();
        authorization.requireActiveMember(accountId, user.participantId());
        return user;
    }

    private CurrentUser currentUser() {
        return currentUserProvider.currentUser().filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }
}
