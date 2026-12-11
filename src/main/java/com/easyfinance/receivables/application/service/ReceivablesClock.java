package com.easyfinance.receivables.application.service;

import com.easyfinance.shared.application.BusinessClock;
import org.springframework.stereotype.Component;

import java.time.ZoneId;

/** "Today" of the receivables module: the shared {@link BusinessClock} (America/Bogota; future dates are rejected against this calendar day). */
@Component
public class ReceivablesClock {

    public static final ZoneId ZONE = BusinessClock.ZONE;

    private final BusinessClock clock;

    public ReceivablesClock(BusinessClock clock) {
        this.clock = clock;
    }

    public java.time.LocalDate today() {
        return clock.today();
    }

    public java.time.Instant now() {
        return clock.now();
    }
}
