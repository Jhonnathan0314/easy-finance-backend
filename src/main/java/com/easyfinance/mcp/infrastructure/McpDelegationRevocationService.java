package com.easyfinance.mcp.infrastructure;

import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Short-lived revocations; persistent/provider revocation remains the OAuth issuer's responsibility. */
@Service
public class McpDelegationRevocationService {
    private final Map<String, Instant> revoked = new ConcurrentHashMap<>();
    private final Clock clock;

    public McpDelegationRevocationService() { this(Clock.systemUTC()); }
    McpDelegationRevocationService(Clock clock) { this.clock = clock; }

    public void revoke(String jti, Instant expiresAt) {
        if (jti != null && expiresAt != null && expiresAt.isAfter(Instant.now(clock))) revoked.put(jti, expiresAt);
    }

    public boolean isRevoked(String jti) {
        if (jti == null) return false;
        Instant expiry = revoked.get(jti);
        if (expiry == null) return false;
        if (!expiry.isAfter(Instant.now(clock))) { revoked.remove(jti, expiry); return false; }
        return true;
    }
}
