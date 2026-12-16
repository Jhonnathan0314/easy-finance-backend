package com.easyfinance.cards.application.service;

import com.easyfinance.cards.application.response.SimpleCardViews.CardView;
import com.easyfinance.cards.application.usecase.SimpleCardQueryUseCase;
import com.easyfinance.shared.application.CardObligationsPort;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Feeds EF-10 with the obligations of the cards (next 30 days + overdue + undated), read from the same model as GET /cards/obligations. */
@Component
public class CardObligationsAdapter implements CardObligationsPort {

    private final SimpleCardQueryUseCase queries;

    public CardObligationsAdapter(SimpleCardQueryUseCase queries) {
        this.queries = queries;
    }

    @Override
    public Obligations obligations(Long accountId, LocalDate asOf, Long ownerParticipantId) {
        List<CardView> view = queries.overview(accountId, asOf).cards();
        Map<Long, BigDecimal> due = new LinkedHashMap<>();
        Map<Long, Boolean> known = new LinkedHashMap<>();
        Map<Long, String> overdue = new LinkedHashMap<>();
        BigDecimal minimum = BigDecimal.ZERO;
        boolean allKnown = false;
        LocalDate first = null;
        BigDecimal total = BigDecimal.ZERO;
        for (CardView o : view) {
            if (ownerParticipantId != null) {
                if (!Objects.equals(o.ownerParticipantId(), ownerParticipantId)) {
                    continue;
                }
            }
            if (o.nextPayment() == null || o.nextPayment().signum() <= 0) {
                continue;
            }
            total = total.add(o.nextPayment());
            Long key = o.financialAccountId();
            if (key != null) due.merge(key, o.nextPayment(), BigDecimal::add);
            if (o.nextPaymentDate() != null && (first == null || o.nextPaymentDate().isBefore(first))) {
                first = o.nextPaymentDate();
            }
        }
        List<Card> cards = new ArrayList<>();
        due.forEach((id, d) -> cards.add(new Card(id, d, false, null)));
        boolean any = !cards.isEmpty();
        return new Obligations(total, null, "ESTIMATED", first, first == null ? "NOT_ESTIMABLE" : "ESTIMATED", cards);
    }
}
