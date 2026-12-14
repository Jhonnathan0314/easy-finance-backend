package com.easyfinance.mcp.infrastructure;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.identity.application.port.out.ParticipantRepositoryPort;
import com.easyfinance.identity.application.port.out.UserRepositoryPort;
import com.easyfinance.identity.domain.model.GlobalRoleName;
import com.easyfinance.identity.domain.model.Participant;
import com.easyfinance.identity.domain.model.ParticipantStatus;
import com.easyfinance.identity.domain.model.User;
import com.easyfinance.identity.domain.model.UserStatus;
import com.easyfinance.shared.infrastructure.security.JwtAccessDeniedException;
import com.easyfinance.shared.infrastructure.security.JwtAuthenticationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class McpDelegationValidatorTest {
    private final JwtDecoder decoder = mock(JwtDecoder.class);
    private final McpDelegationRevocationService revocations = new McpDelegationRevocationService();
    private final UserRepositoryPort users = mock(UserRepositoryPort.class);
    private final ParticipantRepositoryPort participants = mock(ParticipantRepositoryPort.class);
    private final AccountAuthorizationService accounts = mock(AccountAuthorizationService.class);
    private final McpDelegationProperties properties = new McpDelegationProperties();
    private McpDelegationValidator validator;

    @BeforeEach
    void setUp() {
        properties.setEnabled(true); properties.setIssuer("https://mcp.test"); properties.setAudience("easy-finance-backend");
        properties.setMaxTtl(java.time.Duration.ofSeconds(60));
        validator = new McpDelegationValidator(new ObjectProvider<>() {
            @Override public JwtDecoder getObject() { return decoder; }
            @Override public JwtDecoder getIfAvailable() { return decoder; }
            @Override public JwtDecoder getIfUnique() { return decoder; }
        }, properties, revocations, users, participants, accounts);
        when(users.findById(7L)).thenReturn(Optional.of(User.restore(7L, "user@example.com", "hash", "User", UserStatus.ACTIVE, Set.of(GlobalRoleName.USER))));
        when(participants.findByUserId(7L)).thenReturn(Optional.of(Participant.restore(70L, 7L, "User", ParticipantStatus.ACTIVE)));
    }

    @Test
    void acceptsReadDelegationAndReauthorizesAccount() {
        var token = jwt(Instant.now().minusSeconds(1), Instant.now().plusSeconds(30), "jti-1", "finance:read");
        assertEquals("https://mcp.test", token.getIssuer().toString());
        when(decoder.decode("valid")).thenReturn(token);
        var identity = validator.validate("valid", 1L);
        assertEquals(7L, identity.userId());
        assertEquals(70L, identity.participantId());
        verify(accounts).requireActiveMemberForActiveAccount(1L, 70L);
    }

    @Test
    void rejectsInvalidScopeAndAccountMismatch() {
        when(decoder.decode("bad-scope")).thenReturn(jwt(Instant.now().minusSeconds(1), Instant.now().plusSeconds(30), "jti-2", "profile"));
        assertThrows(JwtAccessDeniedException.class, () -> validator.validate("bad-scope", 1L));
        when(decoder.decode("wrong-account")).thenReturn(jwt(Instant.now().minusSeconds(1), Instant.now().plusSeconds(30), "jti-3", "finance:read", 2L));
        assertThrows(JwtAuthenticationException.class, () -> validator.validate("wrong-account", 1L));
    }

    @Test
    void rejectsExpiredOverTtlAndRevokedDelegations() {
        when(decoder.decode("expired")).thenReturn(jwt(Instant.now().minusSeconds(100), Instant.now().minusSeconds(1), "jti-4", "finance:read"));
        assertThrows(JwtAuthenticationException.class, () -> validator.validate("expired", 1L));
        when(decoder.decode("long")).thenReturn(jwt(Instant.now().minusSeconds(1), Instant.now().plusSeconds(120), "jti-5", "finance:read"));
        assertThrows(JwtAuthenticationException.class, () -> validator.validate("long", 1L));
        revocations.revoke("jti-6", Instant.now().plusSeconds(30));
        when(decoder.decode("revoked")).thenReturn(jwt(Instant.now().minusSeconds(1), Instant.now().plusSeconds(30), "jti-6", "finance:read"));
        assertThrows(JwtAuthenticationException.class, () -> validator.validate("revoked", 1L));
    }

    @Test
    void rejectsMissingCorrelationIdNotBeforeAndFutureIssuedAt() {
        var missing = Jwt.withTokenValue("token").header("alg", "RS256").issuer("https://mcp.test").subject("7")
                .audience(java.util.List.of("easy-finance-backend")).issuedAt(Instant.now().minusSeconds(1)).expiresAt(Instant.now().plusSeconds(30))
                .claim("jti", "missing-correlation").claim("account_id", 1L).claim("participant_id", "70")
                .claim("scope", "finance:read").build();
        when(decoder.decode("missing")).thenReturn(missing);
        assertThrows(JwtAuthenticationException.class, () -> validator.validate("missing", 1L));

        var future = jwt(Instant.now().plusSeconds(30), Instant.now().plusSeconds(50), "future", "finance:read");
        when(decoder.decode("future")).thenReturn(future);
        assertThrows(JwtAuthenticationException.class, () -> validator.validate("future", 1L));
    }

    private static Jwt jwt(Instant issuedAt, Instant expiresAt, String jti, String scope) { return jwt(issuedAt, expiresAt, jti, scope, 1L); }
    private static Jwt jwt(Instant issuedAt, Instant expiresAt, String jti, String scope, Long accountId) {
        return Jwt.withTokenValue("token").header("alg", "RS256").header("kid", "mcp-1")
                .issuer("https://mcp.test").subject("7").audience(java.util.List.of("easy-finance-backend"))
                .issuedAt(issuedAt).notBefore(issuedAt).expiresAt(expiresAt)
                .claim("jti", jti).claim("correlation_id", "corr-1").claim("account_id", accountId).claim("participant_id", "70").claim("scope", scope).build();
    }
}
