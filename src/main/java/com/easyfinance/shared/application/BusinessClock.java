package com.easyfinance.shared.application;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * "Today" of the business: always the America/Bogota calendar day (business dates are zone-less {@code DATE}s).
 * Shared by receivables (future-date rule) and by the financial periods module (EF-07). Tests inject a fixed {@link Clock}.
 */
@Component
public class BusinessClock {

    public static final ZoneId ZONE = ZoneId.of("America/Bogota");

    private final Clock clock;

    public BusinessClock() {
        this(Clock.system(ZONE));
    }

    public BusinessClock(Clock clock) {
        this.clock = clock.withZone(ZONE);
    }

    public LocalDate today() {
        return LocalDate.now(clock);
    }

    public Instant now() {
        return clock.instant();
    }
}
