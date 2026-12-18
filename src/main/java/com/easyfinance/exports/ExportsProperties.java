package com.easyfinance.exports;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Límites de concurrencia del informe financiero ({@code easy-finance.exports.*}). */
@ConfigurationProperties(prefix = "easy-finance.exports")
public record ExportsProperties(
        @DefaultValue("2") int maxConcurrent,
        @DefaultValue("1") int maxConcurrentPerAccount
) {
    public ExportsProperties {
        if (maxConcurrent < 1) maxConcurrent = 1;
        if (maxConcurrentPerAccount < 1) maxConcurrentPerAccount = 1;
    }
}
