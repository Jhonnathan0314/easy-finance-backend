package com.easyfinance.imports.infrastructure.persistence;

import com.easyfinance.imports.application.port.out.ImportBatchRepositoryPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;

/**
 * Limpieza de lotes: los PREVIEW caducados (por defecto 24 h, {@code easy-finance.imports.batch-ttl}) pasan a EXPIRED y pierden archivo y filas;
 * los EXPIRED se borran tras el periodo de retención. Los CONFIRMED se conservan siempre (metadatos, hash y resultado; sin archivo).
 */
@Component
public class ImportBatchCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(ImportBatchCleanupJob.class);

    private final ImportBatchRepositoryPort repository;
    private final Duration expiredRetention;

    public ImportBatchCleanupJob(ImportBatchRepositoryPort repository,
                                 @Value("${easy-finance.imports.expired-retention:P7D}") Duration expiredRetention) {
        this.repository = repository;
        this.expiredRetention = expiredRetention;
    }

    @Scheduled(fixedDelayString = "${easy-finance.imports.cleanup-interval-ms:3600000}", initialDelayString = "${easy-finance.imports.cleanup-initial-delay-ms:120000}")
    @Transactional
    public void cleanup() {
        cleanup(Instant.now());
    }

    @Transactional
    public void cleanup(Instant now) {
        int expired = repository.expirePreviews(now);
        int deleted = repository.deleteExpiredBefore(now.minus(expiredRetention));
        if (expired > 0 || deleted > 0) {
            log.info("Import batches cleanup: {} previews expired, {} expired batches deleted", expired, deleted);
        }
    }
}
