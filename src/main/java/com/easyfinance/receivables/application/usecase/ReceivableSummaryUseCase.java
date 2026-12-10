package com.easyfinance.receivables.application.usecase;

import com.easyfinance.receivables.application.port.in.ReceivablePorts.ReceivableSummaryPort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.SummaryQueryPort;
import com.easyfinance.receivables.application.response.ReceivableResponses.SummaryResponse;
import com.easyfinance.receivables.application.service.ReceivableAccess;
import com.easyfinance.receivables.application.service.ReceivablesClock;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

/** from/to are inclusive calendar days (America/Bogota); default: the last 12 months through today; at most 24 months. */
@Service
public class ReceivableSummaryUseCase implements ReceivableSummaryPort {

    private final ReceivableAccess access;
    private final SummaryQueryPort query;
    private final ReceivablesClock clock;

    public ReceivableSummaryUseCase(ReceivableAccess access, SummaryQueryPort query, ReceivablesClock clock) {
        this.access = access;
        this.query = query;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public SummaryResponse summary(Long accountId, LocalDate from, LocalDate to) {
        access.reader(accountId);
        LocalDate end = to == null ? clock.today() : to;
        LocalDate start = from == null ? end.minusMonths(11).withDayOfMonth(1) : from;
        if (start.isAfter(end)) {
            throw new BusinessRuleViolationException("SUMMARY_RANGE_INVALID", "from cannot be after to.");
        }
        if (start.plusMonths(24).isBefore(end)) {
            throw new BusinessRuleViolationException("SUMMARY_RANGE_TOO_LARGE", "The range cannot exceed 24 months.");
        }
        return query.summary(accountId, start, end, clock.now());
    }
}
