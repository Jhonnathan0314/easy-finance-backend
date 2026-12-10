package com.easyfinance.debts.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.debts.application.port.in.GetInterestProjectionPort;
import com.easyfinance.debts.application.port.out.DebtRepositoryPort;
import com.easyfinance.debts.application.response.InterestProjectionResponse;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.debts.domain.model.DebtInterestCalculator;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Read-only expected-interest simulation for INTEREST_ONLY debts. Writes nothing. */
@Service
public class DebtInterestProjectionUseCase implements GetInterestProjectionPort {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final DebtRepositoryPort debtRepository;

    public DebtInterestProjectionUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            DebtRepositoryPort debtRepository
    ) {
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.debtRepository = debtRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public InterestProjectionResponse getInterestProjection(Long accountId, Long debtId, BigDecimal extraCapital) {
        CurrentUser user = currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
        accountAuthorizationService.requireActiveMember(accountId, user.participantId());
        Debt debt = debtRepository.findByAccountIdAndId(accountId, debtId)
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
        debt.ensureInterestOnly();
        BigDecimal balance = debt.remainingBalance().amount();
        BigDecimal rate = debt.periodicInterestRate();
        BigDecimal expected = DebtInterestCalculator.expectedInterest(balance, rate);
        if (extraCapital == null) {
            return new InterestProjectionResponse(balance, rate, expected, null, null, null, null);
        }
        BigDecimal extra = extraCapital.setScale(2, RoundingMode.HALF_UP);
        if (extra.signum() <= 0 || extra.compareTo(balance) > 0) {
            throw new BusinessRuleViolationException("INTEREST_PROJECTION_EXTRA_CAPITAL_INVALID", "The extra capital must be greater than zero and not exceed the current balance.");
        }
        BigDecimal balanceAfter = balance.subtract(extra);
        BigDecimal expectedAfter = DebtInterestCalculator.expectedInterest(balanceAfter, rate);
        return new InterestProjectionResponse(balance, rate, expected, extra, balanceAfter, expectedAfter, expected.subtract(expectedAfter));
    }
}
