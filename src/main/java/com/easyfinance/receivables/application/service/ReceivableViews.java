package com.easyfinance.receivables.application.service;

import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.ReceivableRepositoryPort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.TermsRepositoryPort;
import com.easyfinance.receivables.application.response.ReceivableResponses.AmountsView;
import com.easyfinance.receivables.application.response.ReceivableResponses.CounterpartyView;
import com.easyfinance.receivables.application.response.ReceivableResponses.MovementView;
import com.easyfinance.receivables.application.response.ReceivableResponses.PartialDateView;
import com.easyfinance.receivables.application.response.ReceivableResponses.PriorRecoveryView;
import com.easyfinance.receivables.application.response.ReceivableResponses.ReceivableView;
import com.easyfinance.receivables.application.response.ReceivableResponses.TermsView;
import com.easyfinance.receivables.domain.CounterpartyRecord;
import com.easyfinance.receivables.domain.MovementRecord;
import com.easyfinance.receivables.domain.PartialDate;
import com.easyfinance.receivables.domain.PriorRecoveryEvidence;
import com.easyfinance.receivables.domain.ReceivableRecord;
import com.easyfinance.receivables.domain.TermsRecord;
import com.easyfinance.receivables.domain.TermsScope;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Builds the response views. The prior-recovery difference is informational and never feeds any balance. */
@Component
public class ReceivableViews {

    private final ReceivableRepositoryPort receivables;
    private final TermsRepositoryPort terms;
    private final ReceivablesClock clock;

    public ReceivableViews(ReceivableRepositoryPort receivables, TermsRepositoryPort terms, ReceivablesClock clock) {
        this.receivables = receivables;
        this.terms = terms;
        this.clock = clock;
    }

    public ReceivableView detail(ReceivableRecord r) {
        List<TermsRecord> all = terms.findAll(r.accountId(), r.id());
        Optional<TermsRecord> original = all.stream().filter(t -> t.isActive() && t.scope() == TermsScope.ORIGINAL).findFirst();
        Optional<TermsRecord> current = currentTerms(all);
        return build(r, receivables.counterpartyName(r.accountId(), r.counterpartyId()), original.map(ReceivableViews::terms).orElse(null),
                current.map(ReceivableViews::terms).orElse(null));
    }

    /** List item: no terms (avoids one query per row). */
    public ReceivableView listItem(ReceivableRecord r, String counterpartyName) {
        return build(r, counterpartyName, null, null);
    }

    /** CURRENT terms = the ACTIVE version with the highest logical position (the ORIGINAL when there is no amendment). */
    public static Optional<TermsRecord> currentTerms(List<TermsRecord> all) {
        return all.stream().filter(TermsRecord::isActive).max(Comparator.comparingInt(TermsRecord::logicalPosition));
    }

    private ReceivableView build(ReceivableRecord r, String counterpartyName, TermsView original, TermsView current) {
        AmountsView amounts = new AmountsView(r.reportedOriginalPrincipal(), r.openingPrincipal(), r.disbursedPrincipalRegistered(),
                r.recoveredPrincipalRegistered(), r.interestCollectedRegistered(), r.principalOutstanding(), priorRecovery(r));
        return new ReceivableView(r.id(), r.counterpartyId(), counterpartyName, r.ownerParticipantId(), r.name(), r.description(), r.notes(), r.state(),
                amounts, date(r.originated()), r.ledgerRevision(), r.cancelledAt(), r.cancelReason(), original, current, r.createdAt(), r.updatedAt(), clock.now());
    }

    /** reported original - opening, only when the user declared evidence and no disbursement was registered (which would void the subtraction). */
    static PriorRecoveryView priorRecovery(ReceivableRecord r) {
        if (r.priorRecoveryEvidence() == PriorRecoveryEvidence.NONE || r.reportedOriginalPrincipal() == null
                || r.openingPrincipal().signum() <= 0 || r.disbursedPrincipalRegistered().signum() != 0
                || r.reportedOriginalPrincipal().compareTo(r.openingPrincipal()) < 0) {
            return null;
        }
        BigDecimal difference = r.reportedOriginalPrincipal().subtract(r.openingPrincipal());
        if (difference.signum() == 0) {
            return null;                       // nothing was recovered before the opening balance: nothing to show
        }
        String label = r.priorRecoveryEvidence() == PriorRecoveryEvidence.INFERRED
                ? "Historical difference inferred (not confirmed, informational only)"
                : "Prior recovery documented (informational only)";
        return new PriorRecoveryView(difference, r.priorRecoveryEvidence(), true, label);
    }

    public static PartialDateView date(PartialDate d) {
        return new PartialDateView(d.date(), d.precision());
    }

    public static MovementView movement(MovementRecord m) {
        return new MovementView(m.id(), m.receivableId(), m.type(), m.capitalAmount(), m.interestAmount(), date(m.when()), m.cashEffect(),
                m.cashNoneReason(), m.paymentMethodId(), m.participantId(), m.status(), m.cancelKind(), m.cancelledAt(), m.cancelReason(),
                m.replacesMovementId(), m.notes(), false, m.createdAt(),
                m.reference() == null ? null : m.reference().kind(), m.reference() == null ? null : m.reference().recordId(),
                m.reference() == null ? null : m.reference().text());
    }

    public static TermsView terms(TermsRecord t) {
        return new TermsView(t.id(), t.receivableId(), t.versionNumber(), t.logicalPosition(), t.scope(), t.scheduleKind(), t.agreedInstallmentCount(),
                t.installmentAmount(), t.periodicity(), t.interestPolicy(), t.statedPeriodicRate(), date(t.effective()), t.reason(), t.notes(),
                t.status(), t.voidedAt(), t.voidReason(), t.replacesVersionId(), t.createdAt());
    }

    public static CounterpartyView counterparty(CounterpartyRecord c) {
        return new CounterpartyView(c.id(), c.name(), c.relationship(), c.notes(), c.status(), c.createdAt(), c.updatedAt());
    }
}
