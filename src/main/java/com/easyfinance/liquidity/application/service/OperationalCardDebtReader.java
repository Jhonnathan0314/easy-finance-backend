package com.easyfinance.liquidity.application.service;

import com.easyfinance.cards.application.response.SimpleCardViews;
import com.easyfinance.cards.application.usecase.SimpleCardQueryUseCase;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

/** Single bridge to the operational card-debt calculation used by the simplified card module. */
@Service
public class OperationalCardDebtReader {
    private final SimpleCardQueryUseCase cards;

    public OperationalCardDebtReader(SimpleCardQueryUseCase cards) {
        this.cards = cards;
    }

    public List<SimpleCardViews.CardView> activeCards(long accountId, LocalDate asOf) {
        return cards.overviewForSystem(accountId, asOf).cards();
    }
}
