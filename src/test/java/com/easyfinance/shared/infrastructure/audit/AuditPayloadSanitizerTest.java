package com.easyfinance.shared.infrastructure.audit;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;

class AuditPayloadSanitizerTest {
    @Test
    void redactsCredentialsRecursivelyButKeepsFinancialSnapshot() {
        Map<String, Object> safe = AuditPayloadSanitizer.sanitize(Map.of(
                "amount", 1200, "password", "secret", "nested", Map.of("authorization", "Bearer token", "status", "ACTIVE")));
        assertThat(safe).containsEntry("amount", 1200).containsEntry("password", "[REDACTED]");
        assertThat(safe.get("nested").toString()).contains("REDACTED").contains("ACTIVE");
    }
}
