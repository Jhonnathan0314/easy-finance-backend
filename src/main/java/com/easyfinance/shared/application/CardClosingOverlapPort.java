package com.easyfinance.shared.application;

import java.time.LocalDate;
import java.util.List;

/** EF-11: the legacy credit-card closing keeps its behaviour; it only learns whether its range overlaps a declared statement of the card (warning code CLOSING_OVERLAPS_STATEMENT). */
public interface CardClosingOverlapPort {

    String OVERLAP_WARNING = "CLOSING_OVERLAPS_STATEMENT";

    /** Warning codes for a closing of the payment method between from and to (empty = no overlap, or not linked to a card). */
    List<String> warnings(Long accountId, Long paymentMethodId, LocalDate from, LocalDate to);
}
