package com.easyfinance.cards.application.service;

import com.easyfinance.cards.application.response.CardViews.ObligationView;
import com.easyfinance.cards.application.response.CardViews.ObligationsView;
import com.easyfinance.cards.application.usecase.CardQueryUseCase;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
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

    private final CardQueryUseCase queries;
    private final LiquidityRepositoryPort liquidity;

    public CardObligationsAdapter(CardQueryUseCase queries, LiquidityRepositoryPort liquidity) {
        this.queries = queries;
        this.liquidity = liquidity;
    }

    @Override
    public Obligations obligations(Long accountId, LocalDate asOf, Long ownerParticipantId) {
        ObligationsView view = queries.obligations(accountId, asOf, asOf, asOf.plusDays(30));
        Map<Long, BigDecimal> due = new LinkedHashMap<>();
        Map<Long, Boolean> known = new LinkedHashMap<>();
        Map<Long, String> overdue = new LinkedHashMap<>();
        BigDecimal minimum = BigDecimal.ZERO;
        boolean allKnown = true;
        LocalDate first = null;
        BigDecimal total = BigDecimal.ZERO;
        for (ObligationView o : view.obligations()) {
            if (ownerParticipantId != null) {
                var fa = liquidity.findFinancialAccount(accountId, o.financialAccountId()).orElse(null);
                if (fa == null || !Objects.equals(fa.ownerParticipantId(), ownerParticipantId)) {
                    continue;
                }
            }
            total = total.add(o.pending());
            due.merge(o.financialAccountId(), o.pending(), BigDecimal::add);
            known.merge(o.financialAccountId(), o.minimumKnown(), Boolean::logicalAnd);
            if (o.overdueKind() != null) {
                overdue.putIfAbsent(o.financialAccountId(), o.overdueKind());
            }
            if (o.minimumKnown()) {
                minimum = minimum.add(o.minimumPayment().min(o.pending()));
            } else {
                allKnown = false;
            }
            if (o.due().date() != null && (first == null || o.due().date().isBefore(first))) {
                first = o.due().date();
            }
        }
        List<Card> cards = new ArrayList<>();
        due.forEach((id, d) -> cards.add(new Card(id, d, known.get(id), overdue.get(id))));
        boolean any = !cards.isEmpty();
        return new Obligations(total, any && allKnown ? minimum : null, "ESTIMATED", first, first == null ? "NOT_ESTIMABLE" : "ESTIMATED", cards);
    }
}
