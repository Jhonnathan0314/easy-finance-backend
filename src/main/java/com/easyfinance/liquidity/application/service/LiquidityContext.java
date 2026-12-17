package com.easyfinance.liquidity.application.service;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.shared.application.BusinessClock;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import com.easyfinance.shared.infrastructure.lock.AccountWriteLock;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/** Authorization, clock, account write lock and audit shared by the liquidity use cases. Lock order of every writer: account row FOR SHARE -> idempotency key -> financial account rows by id. */
@Component
public class LiquidityContext {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService authorization;
    private final AccountWriteLock accountLock;
    private final BusinessClock clock;
    private final AuditEventPort audit;

    public LiquidityContext(CurrentUserProvider currentUserProvider, AccountAuthorizationService authorization, AccountWriteLock accountLock, BusinessClock clock, AuditEventPort audit) {
        this.currentUserProvider = currentUserProvider;
        this.authorization = authorization;
        this.accountLock = accountLock;
        this.clock = clock;
        this.audit = audit;
    }

    public CurrentUser user() {
        return currentUserProvider.currentUser().filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }

    /** Read access: any active member (the account may be archived, as in the other read endpoints). */
    public AccountAccess reader(Long accountId) {
        return authorization.requireActiveMember(accountId, user().participantId());
    }

    public AccountAccess admin(Long accountId) {
        return authorization.requireActiveAdminForActiveAccount(accountId, user().participantId());
    }

    public AccountAccess writer(Long accountId) {
        return authorization.requireActiveMemberForActiveAccount(accountId, user().participantId());
    }

    public void lockAccountShared(Long accountId) {
        accountLock.lockShared(accountId);
    }

    public void lockAccountExclusive(Long accountId) {
        accountLock.lockWrite(accountId);
    }

    public LocalDate today() {
        return clock.today();
    }

    public void audit(String type, String aggregateType, Long aggregateId, Long accountId, Map<String, Object> metadata, Map<String, Object> previous, Map<String, Object> next) {
        CurrentUser user = user();
        audit.record(new AuditEvent(type, aggregateType, aggregateId, accountId, user.userId(), user.participantId(), metadata, previous, next));
    }

    public static Map<String, Object> map(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            Object v = keyValues[i + 1];
            map.put((String) keyValues[i], v instanceof LocalDate || v instanceof BigDecimal ? v.toString() : v);
        }
        return map;
    }

    public static String requireKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 100) {
            throw new BusinessRuleViolationException("IDEMPOTENCY_KEY_INVALID", "idempotencyKey must have between 8 and 100 characters.");
        }
        return key;
    }

    public static BigDecimal scale2(BigDecimal value, String code, String message) {
        if (value == null || value.stripTrailingZeros().scale() > 2) {
            throw new BusinessRuleViolationException(code, message);
        }
        return value.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }
}
