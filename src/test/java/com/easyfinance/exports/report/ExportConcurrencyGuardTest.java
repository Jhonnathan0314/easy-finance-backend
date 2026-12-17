package com.easyfinance.exports.report;

import com.easyfinance.exports.ExportsProperties;
import com.easyfinance.exports.shared.ExportBusyException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExportConcurrencyGuardTest {

    @Test
    void defaultsAreTwoGlobalAndOnePerAccount() {
        ExportsProperties p = new ExportsProperties(2, 1);
        ExportConcurrencyGuard guard = new ExportConcurrencyGuard(p);
        Runnable a1 = guard.acquire(1L);
        assertThatThrownBy(() -> guard.acquire(1L)).isInstanceOf(ExportBusyException.class).extracting("code").isEqualTo("EXPORT_ACCOUNT_BUSY");
        Runnable b1 = guard.acquire(2L);
        assertThatThrownBy(() -> guard.acquire(3L)).isInstanceOf(ExportBusyException.class).extracting("code").isEqualTo("EXPORT_BUSY");
        assertThat(guard.availableGlobal()).isZero();
        a1.run();
        a1.run(); // idempotente: no libera dos veces
        assertThat(guard.availableGlobal()).isEqualTo(1);
        Runnable again = guard.acquire(1L);
        again.run();
        b1.run();
        assertThat(guard.availableGlobal()).isEqualTo(2);
    }

    @Test
    void anAccountThatFailsTheGlobalLimitDoesNotStayLocked() {
        ExportConcurrencyGuard guard = new ExportConcurrencyGuard(new ExportsProperties(1, 1));
        Runnable a = guard.acquire(1L);
        assertThatThrownBy(() -> guard.acquire(2L)).isInstanceOf(ExportBusyException.class);
        a.run();
        guard.acquire(2L).run();
    }

    @Test
    void limitsAreConfigurableAndNeverBelowOne() {
        ExportsProperties p = new ExportsProperties(0, -3);
        assertThat(p.maxConcurrent()).isEqualTo(1);
        assertThat(p.maxConcurrentPerAccount()).isEqualTo(1);
        ExportConcurrencyGuard guard = new ExportConcurrencyGuard(new ExportsProperties(4, 2));
        Runnable one = guard.acquire(1L);
        Runnable two = guard.acquire(1L);
        assertThatThrownBy(() -> guard.acquire(1L)).isInstanceOf(ExportBusyException.class);
        one.run();
        two.run();
    }
}
