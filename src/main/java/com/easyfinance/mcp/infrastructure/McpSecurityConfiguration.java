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

@Configuration
@EnableConfigurationProperties({McpDelegationProperties.class, InternalIdentityProperties.class})
public class McpSecurityConfiguration {
    @Bean
    @ConditionalOnProperty(prefix = "easy-finance.security.mcp-delegation", name = "enabled", havingValue = "true")
    JwtDecoder mcpDelegationJwtDecoder(McpDelegationProperties properties) {
        if (properties.getJwksUri() == null || properties.getIssuer() == null) throw new IllegalStateException("MCP delegation issuer and jwksUri are required when enabled.");
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.getJwksUri()).build();
        OAuth2TokenValidator<Jwt> issuer = JwtValidators.createDefaultWithIssuer(properties.getIssuer());
        decoder.setJwtValidator(token -> issuer.validate(token));
        return decoder;
    }
}
