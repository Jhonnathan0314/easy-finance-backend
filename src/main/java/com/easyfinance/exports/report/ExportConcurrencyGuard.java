package com.easyfinance.exports.report;

import com.easyfinance.exports.ExportsProperties;
import com.easyfinance.exports.shared.ExportBusyException;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/** Límite de generaciones simultáneas: global y por cuenta. Nunca bloquea: si no hay cupo responde 429 de inmediato. */
@Component
public class ExportConcurrencyGuard {

    private final Semaphore global;
    private final int perAccountLimit;
    private final ConcurrentHashMap<Long, AtomicInteger> perAccount = new ConcurrentHashMap<>();

    public ExportConcurrencyGuard(ExportsProperties properties) {
        this.global = new Semaphore(properties.maxConcurrent());
        this.perAccountLimit = properties.maxConcurrentPerAccount();
    }

    /** Reserva un cupo y devuelve la acción que lo libera (idempotente). */
    public Runnable acquire(long accountId) {
        AtomicInteger counter = perAccount.computeIfAbsent(accountId, k -> new AtomicInteger());
        if (counter.incrementAndGet() > perAccountLimit) {
            counter.decrementAndGet();
            throw new ExportBusyException("EXPORT_ACCOUNT_BUSY", "Ya hay un informe de esta cuenta generándose. Espere a que termine e inténtelo de nuevo.", true);
        }
        if (!global.tryAcquire()) {
            counter.decrementAndGet();
            throw new ExportBusyException("EXPORT_BUSY", "El sistema está generando el máximo de informes simultáneos. Inténtelo de nuevo en unos minutos.", true);
        }
        java.util.concurrent.atomic.AtomicBoolean released = new java.util.concurrent.atomic.AtomicBoolean();
        return () -> {
            if (released.compareAndSet(false, true)) {
                global.release();
                counter.decrementAndGet();
            }
        };
    }

    public int availableGlobal() {
        return global.availablePermits();
    }
}
