package com.easyfinance.receivables.application.service;

import com.easyfinance.receivables.application.command.ReceivableCommands.MovementSpec;
import com.easyfinance.receivables.application.command.ReceivableCommands.TermsSpec;
import com.easyfinance.receivables.domain.PartialDate;
import com.easyfinance.receivables.domain.ReceivableRecord;
import org.springframework.stereotype.Component;

/**
 * Hash of a previewed ledger operation. It binds the account, the receivable, its ledger revision, state and balance, the kind of
 * operation, the target movement and every field of the request that determines validity or the financial result (including notes and
 * the reason). A stale hash means "the world changed since you looked": it never authorizes anything and the business rules are
 * re-evaluated on confirmation even when it matches.
 */
@Component
public class PreviewHasher {

    public String hash(ReceivableRecord rec, String operation, Long targetMovementId, MovementSpec spec, String reason) {
        CanonicalRequest request = CanonicalRequest.of("PREVIEW_" + operation)
                .put("accountId", rec.accountId())
                .put("receivableId", rec.id())
                .put("ledgerRevision", rec.ledgerRevision())
                .put("state", rec.state())
                .money("outstandingPrincipal", rec.principalOutstanding())
                .put("targetMovementId", targetMovementId)
                .put("reason", reason);
        specInto(request, spec);
        return request.sha256();
    }

    /** The movement fields in canonical form (dates normalized through {@link PartialDate}). */
    public static void specInto(CanonicalRequest request, MovementSpec s) {
        PartialDate when = PartialDate.of(s.date(), s.datePrecision());
        request.put("type", s.type())
                .money("capitalAmount", s.capitalAmount())
                .money("interestAmount", s.interestAmount())
                .put("date", when.date())
                .put("datePrecision", when.precision())
                .put("cashEffect", s.cashEffect())
                .put("cashNoneReason", s.cashNoneReason())
                .put("paymentMethodId", s.paymentMethodId())
                .put("participantId", s.participantId())
                .put("notes", s.notes())
                .put("cashReferenceKind", s.cashReferenceKind())
                .put("cashReferenceId", s.cashReferenceId())
                .put("cashReferenceText", s.cashReferenceText());
    }

    /** The terms fields in canonical form (effective date normalized through {@link PartialDate}). */
    public static void termsInto(CanonicalRequest request, TermsSpec t) {
        PartialDate effective = PartialDate.of(t.effectiveDate(), t.effectivePrecision());
        request.put("scope", t.scope())
                .put("scheduleKind", t.scheduleKind())
                .put("agreedInstallmentCount", t.agreedInstallmentCount())
                .money("installmentAmount", t.installmentAmount())
                .put("periodicity", t.periodicity())
                .put("interestPolicy", t.interestPolicy())
                .rate("statedPeriodicRate", t.statedPeriodicRate())
                .put("effectiveDate", effective.date())
                .put("effectivePrecision", effective.precision())
                .put("reason", t.reason())
                .put("notes", t.notes())
                .put("replacesVersionId", t.replacesVersionId());
    }
}
