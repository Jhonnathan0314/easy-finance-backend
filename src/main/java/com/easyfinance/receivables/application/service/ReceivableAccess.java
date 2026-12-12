package com.easyfinance.receivables.application.service;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.receivables.domain.CashEffect;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.FinancialAccountOwnershipPort;
import java.time.LocalDate;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Component;

/** Authentication and per-account authorization of the receivables module (same rules as debts: active member; writes need an active account). */
@Component
public class ReceivableAccess {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService authorization;
    private final FinancialAccountOwnershipPort ownership;

    public static final String FORBIDDEN_CODE = "RECEIVABLE_FINANCIAL_ACCOUNT_NOT_ALLOWED";

    public ReceivableAccess(CurrentUserProvider currentUserProvider, AccountAuthorizationService authorization, FinancialAccountOwnershipPort ownership) {
        this.currentUserProvider = currentUserProvider;
        this.authorization = authorization;
        this.ownership = ownership;
    }

    /**
     * EF-08 rule (same as incomes): a MEMBER cannot register, replace or cancel a movement with a real cash effect whose payment method resolves (link in force on the
     * movement date) to a financial account of another participant. NONE movements, administrators and methods without a linked account are unaffected.
     */
    public void requireOwnFinancialAccount(Long accountId, CurrentUser user, CashEffect effect, Long paymentMethodId, LocalDate date) {
        if (effect == null || effect == CashEffect.NONE || paymentMethodId == null || date == null) {
            return;
        }
        var access = authorization.requireActiveMember(accountId, user.participantId());
        if (access.membership().role() == AccountParticipantRole.ACCOUNT_ADMIN) {
            return;
        }
        ownership.requireOwnedByMember(accountId, paymentMethodId, date, access.membership().participantId(), FORBIDDEN_CODE);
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
