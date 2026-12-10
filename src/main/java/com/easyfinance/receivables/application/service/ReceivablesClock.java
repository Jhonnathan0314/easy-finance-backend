package com.easyfinance.receivables.application.service;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;

/** "Today" of the receivables module: always America/Bogota (future dates are rejected against this calendar day). */
@Component
public class ReceivablesClock {

    public static final ZoneId ZONE = ZoneId.of("America/Bogota");

    private final Clock clock;

    public ReceivablesClock() {
        this(Clock.system(ZONE));
    }

    protected ReceivablesClock(Clock clock) {
        this.clock = clock;
    }

    public LocalDate today() {
        return LocalDate.now(clock);
    }

    public java.time.Instant now() {
        return clock.instant();
    }
}
