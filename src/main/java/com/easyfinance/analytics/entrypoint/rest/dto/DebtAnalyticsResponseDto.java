package com.easyfinance.analytics.entrypoint.rest.dto;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
public record DebtAnalyticsResponseDto(Long accountId, String from, String to, String groupBy, String state,
                                       Summary summary, List<Period> periods, List<Debt> debts,
                                       @Schema(description = "Moment the response was generated: reference instant of the current balances and states.") Instant generatedAt) {
    public record Summary(@Schema(description = "Sum of the CURRENT total_amount of the selected debts (includes disbursements registered after the period).") BigDecimal originalAmount,
                          @Schema(description = "CURRENT balance (point-in-time at the moment the response is generated, see generatedAt), NOT the balance at the close of the queried period. It does not change with the queried month/range and is not reconstructed historically. Sum over the selected debts; the from/to range only filters which payments are summed and which cancelled debts are included, not the balance.") BigDecimal remainingAmount, BigDecimal capitalPaid, BigDecimal interestPaid,
                          BigDecimal totalPaid, @Schema(description = "Selected debts whose state is ACTIVE NOW.") Long activeDebtsCount, @Schema(description = "Selected debts whose state is PAID NOW.") Long paidDebtsCount, Long cancelledDebtsCount, Long debtsCount) {}
    public record Period(String period, BigDecimal capitalPaid, BigDecimal interestPaid, BigDecimal totalPaid) {}
    public record Debt(Long debtId, String name, @Schema(description = "CURRENT state of the debt, not the state at the close of the period.") String state, @Schema(description = "CURRENT total_amount of the debt.") BigDecimal originalAmount, BigDecimal capitalPaid, BigDecimal interestPaid,
                       BigDecimal totalPaid, @Schema(description = "CURRENT balance (point-in-time at the moment the response is generated, see generatedAt), NOT the balance at the close of the queried period. It does not change with the queried month/range and is not reconstructed historically.") BigDecimal remainingAmount, BigDecimal paidPercentage, Long paymentsCount) {}
}
