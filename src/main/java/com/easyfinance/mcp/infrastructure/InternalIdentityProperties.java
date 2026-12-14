package com.easyfinance.mcp.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "easy-finance.security.internal-identity")
public class InternalIdentityProperties {
    private boolean enabled;
    private boolean mtlsRequired = true;
    private String allowedClientSubjectDn;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isMtlsRequired() { return mtlsRequired; }
    public void setMtlsRequired(boolean mtlsRequired) { this.mtlsRequired = mtlsRequired; }
    public String getAllowedClientSubjectDn() { return allowedClientSubjectDn; }
    public void setAllowedClientSubjectDn(String allowedClientSubjectDn) { this.allowedClientSubjectDn = allowedClientSubjectDn; }
}
