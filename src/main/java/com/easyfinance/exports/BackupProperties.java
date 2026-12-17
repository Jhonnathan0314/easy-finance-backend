package com.easyfinance.exports;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Configuración del respaldo completo ({@code easy-finance.backup.*}). Deshabilitado por defecto: hasta que un operador lo active
 * ({@code EASYFINANCE_BACKUP_ENABLED=true}) el sistema se comporta exactamente igual que antes.
 */
@ConfigurationProperties(prefix = "easy-finance.backup")
public record BackupProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("pg_dump") String pgDumpPath,
        @DefaultValue("PT15M") Duration timeout,
        String tempDir
) {
    public BackupProperties {
        if (pgDumpPath == null || pgDumpPath.isBlank()) pgDumpPath = "pg_dump";
        if (timeout == null || timeout.isNegative() || timeout.isZero()) timeout = Duration.ofMinutes(15);
        if (tempDir == null || tempDir.isBlank()) tempDir = System.getProperty("java.io.tmpdir");
    }
}
