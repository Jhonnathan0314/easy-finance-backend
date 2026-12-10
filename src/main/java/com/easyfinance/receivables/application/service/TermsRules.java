package com.easyfinance.receivables.application.service;

import com.easyfinance.receivables.application.command.ReceivableCommands.TermsSpec;
import com.easyfinance.receivables.domain.InterestPolicy;
import com.easyfinance.receivables.domain.PartialDate;
import com.easyfinance.receivables.domain.Periodicity;
import com.easyfinance.receivables.domain.ScheduleKind;
import com.easyfinance.receivables.domain.TermsRecord;
import com.easyfinance.receivables.domain.TermsScope;
import com.easyfinance.receivables.domain.TermsStatus;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * Informational terms only: no schedule, accrual or amortization is derived from them. Periodicity is never assumed (UNKNOWN is a valid
 * answer) and a stated rate exists only when the user states it.
 */
@Component
public class TermsRules {

    private final ReceivablesClock clock;

    public TermsRules(ReceivablesClock clock) {
        this.clock = clock;
    }

    /** Builds the terms to insert (ids, version, position and scope-dependent fields are completed by the caller). */
    public TermsRecord draft(Long accountId, Long receivableId, TermsSpec s) {
        if (s == null || s.scheduleKind() == null || s.interestPolicy() == null || s.scope() == null) {
            throw invalid("scope, scheduleKind and interestPolicy are required.");
        }
        Integer count = s.agreedInstallmentCount();
        BigDecimal amount = Amounts.money(s.installmentAmount(), "installmentAmount");
        Periodicity periodicity = s.periodicity();
        switch (s.scheduleKind()) {
            case UNSPECIFIED -> {
                if (count != null || amount != null || periodicity != null) {
                    throw invalid("An UNSPECIFIED schedule carries no installment data.");
                }
            }
            case FIXED_INSTALLMENTS -> {
                if (count == null || count <= 0 || amount == null || amount.signum() <= 0) {
                    throw invalid("FIXED_INSTALLMENTS needs agreedInstallmentCount > 0 and installmentAmount > 0.");
                }
                requirePeriodicity(periodicity);
            }
            case FIXED_AMOUNT -> {
                if (count != null || amount == null || amount.signum() <= 0) {
                    throw invalid("FIXED_AMOUNT needs installmentAmount > 0 and no installment count.");
                }
                requirePeriodicity(periodicity);
            }
        }
        BigDecimal rate = s.statedPeriodicRate();
        if (s.interestPolicy() == InterestPolicy.STATED_RATE) {
            if (rate == null || rate.signum() <= 0 || rate.compareTo(BigDecimal.ONE) > 0 || rate.stripTrailingZeros().scale() > 6) {
                throw invalid("STATED_RATE needs a monthly rate greater than 0 and at most 1 (fraction, up to 6 decimals).");
            }
        } else if (rate != null) {
            throw invalid("Only STATED_RATE carries a rate.");
        }
        PartialDate effective = PartialDate.of(s.effectiveDate(), s.effectivePrecision());
        if (effective.isFuture(clock.today())) {
            throw new BusinessRuleViolationException("TERMS_EFFECTIVE_DATE_FUTURE", "Terms already agreed cannot have a future effective date.");
        }
        String reason = MovementRules.requiredReason(s.reason());
        String notes = MovementRules.notes(s.notes());
        return new TermsRecord(null, accountId, receivableId, 0, 0, s.scope(), s.scheduleKind(), count, amount, periodicity, s.interestPolicy(),
                rate == null ? null : rate.setScale(6, java.math.RoundingMode.HALF_UP), effective, reason, notes, TermsStatus.ACTIVE, null, null,
                s.replacesVersionId(), null);
    }

    public TermsRecord complete(TermsRecord draft, int versionNumber, int logicalPosition, TermsScope scope) {
        return new TermsRecord(null, draft.accountId(), draft.receivableId(), versionNumber, logicalPosition, scope, draft.scheduleKind(),
                draft.agreedInstallmentCount(), draft.installmentAmount(), draft.periodicity(), draft.interestPolicy(), draft.statedPeriodicRate(),
                draft.effective(), draft.reason(), draft.notes(), TermsStatus.ACTIVE, null, null, draft.replacesVersionId(), null);
    }

    private static void requirePeriodicity(Periodicity periodicity) {
        if (periodicity == null) {
            throw new BusinessRuleViolationException("TERMS_PERIODICITY_REQUIRED", "Periodicity is required: use UNKNOWN when it is not known; it is never assumed.");
        }
    }

    private static BusinessRuleViolationException invalid(String message) {
        return new BusinessRuleViolationException("TERMS_INVALID", message);
    }
}
