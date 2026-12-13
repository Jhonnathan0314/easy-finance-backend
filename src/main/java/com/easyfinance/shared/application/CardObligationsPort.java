package com.easyfinance.shared.application;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** EF-11 read contract for EF-10: the unpaid obligations of the credit cards (ESTIMATED_FIFO, same canonical source as the cards module). Pure read, nothing is persisted. */
public interface CardObligationsPort {

    /** minimum is null unless EVERY obligation declares one; dueDate null (basis NOT_ESTIMABLE) when no obligation has a date. ownerParticipantId filter null = all cards. */
    record Obligations(BigDecimal dueTotal, BigDecimal minimum, String basis, LocalDate dueDate, String dueDateBasis, List<Card> cards) {
    }

    record Card(Long cardFinancialAccountId, BigDecimal dueTotal, boolean minimumKnown, String overdueKind) {
    }

    Obligations obligations(Long accountId, LocalDate asOf, Long ownerParticipantId);
}
