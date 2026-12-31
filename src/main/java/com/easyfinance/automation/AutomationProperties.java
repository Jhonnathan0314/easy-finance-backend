package com.easyfinance.automation;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Conexión interna con el MCP ({@code easy-finance.automation.*}). Sin URL o sin credencial la función queda deshabilitada. */
@ConfigurationProperties(prefix = "easy-finance.automation")
public record AutomationProperties(
        @DefaultValue("") String url,
        @DefaultValue("") String reviewToken,
        @DefaultValue("PT3S") Duration connectTimeout,
        @DefaultValue("PT30S") Duration resolveTimeout
) {
    public boolean configured() {
        return !url.isBlank() && !reviewToken.isBlank();
    }
}
