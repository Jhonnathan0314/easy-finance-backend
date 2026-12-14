package com.easyfinance.mcp.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "easy-finance.security.mcp-delegation")
public class McpDelegationProperties {
    private boolean enabled;
    private String issuer;
    private String audience = "easy-finance-backend";
    private String jwksUri;
    private String allowedClientSubjectDn;
    private boolean mtlsRequired = true;
    private Duration maxTtl = Duration.ofSeconds(60);
    private String readPath = "/api/v1/accounts/{accountId}/reports/financial";

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getIssuer() { return issuer; }
    public void setIssuer(String issuer) { this.issuer = issuer; }
    public String getAudience() { return audience; }
    public void setAudience(String audience) { this.audience = audience; }
    public String getJwksUri() { return jwksUri; }
    public void setJwksUri(String jwksUri) { this.jwksUri = jwksUri; }
    public String getAllowedClientSubjectDn() { return allowedClientSubjectDn; }
    public void setAllowedClientSubjectDn(String allowedClientSubjectDn) { this.allowedClientSubjectDn = allowedClientSubjectDn; }
    public boolean isMtlsRequired() { return mtlsRequired; }
    public void setMtlsRequired(boolean mtlsRequired) { this.mtlsRequired = mtlsRequired; }
    public Duration getMaxTtl() { return maxTtl; }
    public void setMaxTtl(Duration maxTtl) { this.maxTtl = maxTtl; }
    public String getReadPath() { return readPath; }
    public void setReadPath(String readPath) { this.readPath = readPath; }
}
