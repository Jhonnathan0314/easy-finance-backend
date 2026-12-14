package com.easyfinance.mcp.infrastructure;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import jakarta.annotation.PostConstruct;
import java.util.Set;

@Configuration
@EnableConfigurationProperties({McpDelegationProperties.class, InternalIdentityProperties.class})
public class McpSecurityConfiguration {
    private final McpDelegationProperties delegation;
    private final InternalIdentityProperties identity;

    public McpSecurityConfiguration(McpDelegationProperties delegation, InternalIdentityProperties identity) {
        this.delegation = delegation;
        this.identity = identity;
    }

    @PostConstruct
    void validateProductionSecurityPolicy() {
        if (delegation.isEnabled() && !delegation.isMtlsRequired()) {
            throw new IllegalStateException("MCP delegation requires mTLS when enabled.");
        }
        if (identity.isEnabled() && !identity.isMtlsRequired()) {
            throw new IllegalStateException("Keycloak identity bridge requires mTLS when enabled.");
        }
        if (delegation.getAllowedAlgorithms() == null || delegation.getAllowedAlgorithms().isEmpty()
                || !delegation.getAllowedAlgorithms().stream().allMatch(Set.of("RS256", "ES256")::contains)) {
            throw new IllegalStateException("MCP delegation algorithms must be a non-empty subset of RS256/ES256.");
        }
        if (delegation.getMaxTtl() == null || delegation.getMaxTtl().isNegative()
                || delegation.getMaxTtl().isZero() || delegation.getMaxTtl().compareTo(McpDelegationProperties.ABSOLUTE_MAX_TTL) > 0) {
            throw new IllegalStateException("MCP delegation TTL must be positive and no greater than 60 seconds.");
        }
    }

    @Bean
    @ConditionalOnProperty(prefix = "easy-finance.security.mcp-delegation", name = "enabled", havingValue = "true")
    JwtDecoder mcpDelegationJwtDecoder(McpDelegationProperties properties) {
        if (properties.getJwksUri() == null || properties.getJwksUri().isBlank() || properties.getIssuer() == null || properties.getIssuer().isBlank()) throw new IllegalStateException("MCP delegation issuer and jwksUri are required when enabled.");
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.getJwksUri())
                .jwsAlgorithms(algorithms -> properties.getAllowedAlgorithms().stream()
                        .map(SignatureAlgorithm::from)
                        .forEach(algorithms::add))
                .build();
        OAuth2TokenValidator<Jwt> issuer = JwtValidators.createDefaultWithIssuer(properties.getIssuer());
        decoder.setJwtValidator(token -> issuer.validate(token));
        return decoder;
    }
}
