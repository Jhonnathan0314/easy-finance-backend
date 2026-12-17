package com.easyfinance.cards.application.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public final class SimpleCardViews {
    private SimpleCardViews() {}

    public record CardView(Long paymentMethodId, Long financialAccountId, String name, Long ownerParticipantId, String ownerName,
                           BigDecimal creditLimit, BigDecimal debtTotal, BigDecimal reserved,
                           BigDecimal pendingToReserve, BigDecimal nextPayment, LocalDate nextPaymentDate, BigDecimal openCyclePayment, LocalDate nextCut,
                           LocalDate paymentDate, LocalDate cycleStart, LocalDate cycleEnd,
                           Integer cutDay, Integer paymentDay, boolean configured, List<ConsumptionView> consumptions,
                           boolean debtHistoricalExact, List<String> limitations) {}

    public record ConsumptionView(Long expenseId, String description, BigDecimal amount, String paymentState,
                                  boolean installment, BigDecimal capitalPending, BigDecimal nextInstallment,
                                  LocalDate expenseDate) {}

    public record Overview(LocalDate asOf, List<CardView> cards) {}

    public record Configuration(Long paymentMethodId, BigDecimal creditLimit, int cutDay, int paymentDay) {}
}
