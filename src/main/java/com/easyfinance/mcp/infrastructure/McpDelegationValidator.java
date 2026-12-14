package com.easyfinance.mcp.infrastructure;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.identity.application.port.out.ParticipantRepositoryPort;
import com.easyfinance.identity.application.port.out.UserRepositoryPort;
import com.easyfinance.identity.domain.model.ParticipantStatus;
import com.easyfinance.identity.domain.model.UserStatus;
import com.easyfinance.shared.infrastructure.security.JwtAccessDeniedException;
import com.easyfinance.shared.infrastructure.security.JwtAuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Service
public class McpDelegationValidator {
    private final ObjectProvider<JwtDecoder> decoderProvider;
    private final McpDelegationProperties properties;
    private final McpDelegationRevocationService revocations;
    private final UserRepositoryPort users;
    private final ParticipantRepositoryPort participants;
    private final AccountAuthorizationService accounts;

    public McpDelegationValidator(ObjectProvider<JwtDecoder> decoderProvider, McpDelegationProperties properties,
                                  McpDelegationRevocationService revocations, UserRepositoryPort users,
                                  ParticipantRepositoryPort participants, AccountAuthorizationService accounts) {
        this.decoderProvider = decoderProvider; this.properties = properties; this.revocations = revocations;
        this.users = users; this.participants = participants; this.accounts = accounts;
    }

    public DelegatedIdentity validate(String token, Long pathAccountId) {
        if (!properties.isEnabled()) throw new JwtAuthenticationException("MCP_DELEGATION_DISABLED", "MCP delegation is disabled.");
        Jwt jwt;
        try { jwt = decoderProvider.getIfAvailable(() -> { throw new IllegalStateException("MCP delegation decoder is not configured."); }).decode(token); } catch (RuntimeException ex) { throw invalid(); }
        Object algorithmHeader = jwt.getHeaders().get("alg");
        if (!(algorithmHeader instanceof String algorithm) || !properties.getAllowedAlgorithms().contains(algorithm)) throw invalid();
        String jti = jwt.getId();
        if (jti == null || jti.isBlank() || revocations.isRevoked(jti)) throw invalid();
        Long accountId = number(jwt, "account_id");
        Long userId = number(jwt, "sub");
        Long participantId = number(jwt, "participant_id");
        if (accountId == null || userId == null || participantId == null || !accountId.equals(pathAccountId)) throw invalid();
        if (!hasScope(jwt, "finance:read")) throw denied("MCP_SCOPE_REQUIRED", "MCP read scope is required.");
        Instant issuedAt = jwt.getIssuedAt(), expiresAt = jwt.getExpiresAt(), notBefore = jwt.getNotBefore();
        Instant now = Instant.now();
        String correlationId = claimText(jwt, "correlation_id");
        if (issuedAt == null || expiresAt == null || notBefore == null || correlationId == null
                || issuedAt.isAfter(now.plusSeconds(5)) || notBefore.isAfter(now.plusSeconds(5))
                || notBefore.isAfter(expiresAt) || !expiresAt.isAfter(now)
                || expiresAt.isAfter(issuedAt.plus(properties.getMaxTtl()))) throw invalid();
        if (!properties.getAudience().equals(jwt.getAudience().stream().findFirst().orElse(null)) || jwt.getAudience().size() != 1) throw invalid();
        if (!properties.getIssuer().equals(String.valueOf(jwt.getIssuer()))) throw invalid();
        var user = users.findById(userId).orElseThrow(McpDelegationValidator::invalid);
        var participant = participants.findByUserId(userId).filter(value -> value.id().equals(participantId)).orElseThrow(McpDelegationValidator::invalid);
        if (user.status() != UserStatus.ACTIVE || participant.status() != ParticipantStatus.ACTIVE) throw denied("MCP_IDENTITY_INACTIVE", "The delegated identity is not active.");
        accounts.requireActiveMemberForActiveAccount(accountId, participantId);
        return new DelegatedIdentity(userId, participantId, user.email(), accountId, jti);
    }

    private static Long number(Jwt jwt, String claim) {
        Object value = jwt.getClaims().get(claim);
        if (value instanceof Number number) return number.longValue();
        if (value instanceof String text) try { return Long.valueOf(text); } catch (NumberFormatException ignored) { }
        return null;
    }

    private static String claimText(Jwt jwt, String claim) {
        Object value = jwt.getClaims().get(claim);
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    private static boolean hasScope(Jwt jwt, String required) {
        Object value = jwt.getClaims().get("scope");
        return value instanceof String text && List.of(text.split(" ")).contains(required);
    }

    private static JwtAuthenticationException invalid() { return new JwtAuthenticationException("INVALID_MCP_DELEGATION", "Invalid MCP delegation."); }
    private static JwtAccessDeniedException denied(String code, String message) { return new JwtAccessDeniedException(code, message); }

    public record DelegatedIdentity(Long userId, Long participantId, String email, Long accountId, String jti) { }
}
