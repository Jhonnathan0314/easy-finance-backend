package com.easyfinance.automation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.automation.AutomationProperties;
import com.easyfinance.automation.application.AutomationReviewUseCase.Action;
import com.easyfinance.automation.application.AutomationReviewUseCase.ResolveCommand;
import com.easyfinance.automation.application.McpReviewPort.Resolution;
import com.easyfinance.automation.application.McpReviewPort.Snapshot;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionTemplate;

class AutomationReviewUseCaseTest {

    private final CurrentUserProvider users = mock(CurrentUserProvider.class);
    private final AccountAuthorizationService authorization = mock(AccountAuthorizationService.class);
    private final McpReviewPort mcp = mock(McpReviewPort.class);
    private final AuditEventPort audit = mock(AuditEventPort.class);
    private final TransactionTemplate tx = new TransactionTemplate() {
        @Override
        public void executeWithoutResult(java.util.function.Consumer<org.springframework.transaction.TransactionStatus> action) {
            action.accept(null);
        }
    };
    private AutomationReviewUseCase useCase(String url, String token) {
        return new AutomationReviewUseCase(users, authorization, new AutomationProperties(url, token, Duration.ofSeconds(1), Duration.ofSeconds(1)), mcp, audit, tx);
    }

    private AutomationReviewUseCase configured;

    @BeforeEach
    void setUp() {
        when(users.currentUser()).thenReturn(Optional.of(new CurrentUser(7L, 70L, "a@x.com", Set.of(), true)));
        configured = useCase("http://mcp:8310", "token");
    }

    private static final ResolveCommand REGISTER = new ResolveCommand(Action.REGISTER, " Tienda ", "COMIDA", true);

    @Test
    void onlyActiveAccountAdminsCanListOrResolve() {
        when(authorization.requireActiveAdminForActiveAccount(1L, 70L)).thenThrow(new ForbiddenOperationException("ACCOUNT_ADMIN_REQUIRED", "no"));

        assertThatThrownBy(() -> configured.pending(1L)).isInstanceOf(ForbiddenOperationException.class);
        assertThatThrownBy(() -> configured.resolve(1L, "m1", REGISTER)).isInstanceOf(ForbiddenOperationException.class);
        verify(mcp, never()).fetch(anyLong());
        verify(mcp, never()).resolve(anyLong(), anyString(), anyString(), anyString(), anyString(), anyBoolean(), anyString());
    }

    @Test
    void withoutUrlOrCredentialTheFeatureIsDisabledAndTheMcpIsNeverCalled() {
        var response = useCase("", "").pending(1L);

        assertThat(response.status()).isEqualTo("DISABLED");
        assertThat(response.items()).isEmpty();
        verify(mcp, never()).fetch(anyLong());
        assertThatThrownBy(() -> useCase("http://mcp", "").resolve(1L, "m1", REGISTER)).isInstanceOf(ConflictException.class);
    }

    @Test
    void unavailableAndDisabledStatesCarryNoItems() {
        when(mcp.fetch(1L)).thenReturn(Snapshot.of(Snapshot.Status.UNAVAILABLE));
        assertThat(configured.pending(1L)).extracting("status", "pendingCount").containsExactly("UNAVAILABLE", 0);
        when(mcp.fetch(2L)).thenReturn(Snapshot.of(Snapshot.Status.DISABLED));
        assertThat(configured.pending(2L).status()).isEqualTo("DISABLED");
    }

    @Test
    void activeSnapshotExposesCountAndFlags() {
        var item = new McpReviewPort.Item("m1", "EXPENSE", null, null, "Tienda", null, List.of("COMIDA"), 1L, 6L, null, "NEW_MERCHANT_OR_PAYEE", true);
        when(mcp.fetch(1L)).thenReturn(new Snapshot(Snapshot.Status.ACTIVE, true, false, List.of(item)));

        var response = configured.pending(1L);

        assertThat(response).extracting("status", "writeAuthorized", "halted", "pendingCount").containsExactly("ACTIVE", true, false, 1);
    }

    @Test
    void registeredResultIsAuditedWithTheActorAndTheTrimmedDescriptionIsSent() {
        when(mcp.resolve(1L, "m1", "register", "Tienda", "COMIDA", true, "user:7")).thenReturn(new Resolution(Resolution.Kind.DONE, "REGISTERED", ""));

        var response = configured.resolve(1L, "m1", REGISTER);

        assertThat(response.outcome()).isEqualTo("REGISTERED");
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).record(event.capture());
        assertThat(event.getValue().actorUserId()).isEqualTo(7L);
        assertThat(event.getValue().accountId()).isEqualTo(1L);
        assertThat(event.getValue().metadata()).containsEntry("outcome", "REGISTERED").containsEntry("action", "REGISTER");
    }

    @Test
    void stateMappingNeverReportsUnverifiedWritesAsSuccess() {
        assertThat(AutomationReviewUseCase.outcome("QUEUED")).isEqualTo("STILL_PENDING");
        assertThat(AutomationReviewUseCase.outcome("WOULD_REGISTER")).isEqualTo("NOT_REGISTERED");
        assertThat(AutomationReviewUseCase.outcome("DUPLICATE")).isEqualTo("DUPLICATE");
        assertThat(AutomationReviewUseCase.outcome("REGISTERED_UNVERIFIED")).isEqualTo("UNCERTAIN");
        assertThat(AutomationReviewUseCase.outcome("UNCERTAIN")).isEqualTo("UNCERTAIN");
        assertThat(AutomationReviewUseCase.outcome(null)).isEqualTo("UNCERTAIN");
    }

    @Test
    void anUncertainResultIsReportedOnceAndNotRetried() {
        when(mcp.resolve(anyLong(), anyString(), anyString(), anyString(), anyString(), anyBoolean(), anyString()))
                .thenReturn(new Resolution(Resolution.Kind.UNCERTAIN, null, "TIMEOUT_OR_UNREADABLE"));

        var response = configured.resolve(1L, "m1", REGISTER);

        assertThat(response.outcome()).isEqualTo("UNCERTAIN");
        verify(mcp, org.mockito.Mockito.times(1)).resolve(anyLong(), anyString(), anyString(), anyString(), anyString(), anyBoolean(), anyString());
    }

    @Test
    void errorsFromTheMcpMapToDomainErrorsAndAreNotAudited() {
        when(mcp.resolve(anyLong(), anyString(), anyString(), anyString(), anyString(), anyBoolean(), anyString()))
                .thenReturn(new Resolution(Resolution.Kind.NOT_FOUND, null, null))
                .thenReturn(new Resolution(Resolution.Kind.REJECTED, null, "CATEGORY_NOT_ALLOWED"))
                .thenReturn(new Resolution(Resolution.Kind.UNAVAILABLE, null, null));

        assertThatThrownBy(() -> configured.resolve(1L, "m1", REGISTER)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> configured.resolve(1L, "m1", REGISTER)).isInstanceOf(BusinessRuleViolationException.class).hasMessageContaining("CATEGORY_NOT_ALLOWED");
        assertThatThrownBy(() -> configured.resolve(1L, "m1", REGISTER)).isInstanceOf(ConflictException.class);
        verify(audit, never()).record(any());
    }

    @Test
    void registeringRequiresDescriptionAndCategoryButDismissingDoesNot() {
        assertThatThrownBy(() -> configured.resolve(1L, "m1", new ResolveCommand(Action.REGISTER, " ", "COMIDA", false)))
                .isInstanceOf(BusinessRuleViolationException.class);
        when(mcp.resolve(1L, "m1", "dismiss", "", "", false, "user:7")).thenReturn(new Resolution(Resolution.Kind.DONE, "DISMISSED", null));

        assertThat(configured.resolve(1L, "m1", new ResolveCommand(Action.DISMISS, null, null, false)).outcome()).isEqualTo("DISMISSED");
    }
}
