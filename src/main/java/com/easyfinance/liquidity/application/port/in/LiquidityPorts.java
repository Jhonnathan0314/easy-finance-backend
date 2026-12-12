package com.easyfinance.liquidity.application.port.in;

import com.easyfinance.liquidity.application.response.LiquidityViews.*;
import com.easyfinance.liquidity.domain.FinancialAccountKind;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Input ports of the liquidity module (EF-08). */
public final class LiquidityPorts {

    private LiquidityPorts() {
    }

    public record CreateFinancialAccount(String name, FinancialAccountKind kind, Long ownerParticipantId) {
    }

    /** Null fields are left untouched; {@code clearOwner} makes the account shared by the household. */
    public record UpdateFinancialAccount(String name, Long ownerParticipantId, Boolean clearOwner, String status) {
    }

    public record SetOpeningBalance(LocalDate balanceDate, BigDecimal amount, String note, String idempotencyKey) {
    }

    public record CreateTransfer(Long fromFinancialAccountId, Long toFinancialAccountId, BigDecimal amount, LocalDate transferDate, String description, String idempotencyKey) {
    }

    public record ReconciliationInput(LocalDate asOfDate, BigDecimal declaredBalance) {
    }

    public record CreateReconciliation(LocalDate asOfDate, BigDecimal declaredBalance, String idempotencyKey, String planHash) {
    }

    public interface FinancialAccounts {
        FinancialAccountView create(Long accountId, CreateFinancialAccount command);

        List<FinancialAccountView> list(Long accountId, String status, FinancialAccountKind kind);

        FinancialAccountView get(Long accountId, Long id);

        FinancialAccountView update(Long accountId, Long id, UpdateFinancialAccount command);
    }

    public interface OpeningBalances {
        OpeningBalanceView set(Long accountId, Long financialAccountId, SetOpeningBalance command);
    }

    public interface PaymentMethodLinks {
        PaymentMethodLinkView set(Long accountId, Long paymentMethodId, Long financialAccountId, LocalDate effectiveFrom);

        List<LinkView> history(Long accountId, Long paymentMethodId);
    }

    public interface Queries {
        BalanceView balance(Long accountId, Long financialAccountId, LocalDate asOf);

        LedgerPage movements(Long accountId, Long financialAccountId, LocalDate from, LocalDate to, int page, int size);

        LiquidityView liquidity(Long accountId, LocalDate asOf, String view, Long participantId, String periodType, Integer year, Integer month, Integer cycleStartDay);

        DataQualityView dataQuality(Long accountId, LocalDate asOf);
    }

    public interface Transfers {
        /** {@link TransferView#replayed()} tells the controller to answer 200 instead of 201. */
        TransferView create(Long accountId, CreateTransfer command);

        PageView<TransferView> list(Long accountId, LocalDate from, LocalDate to, Long financialAccountId, String kind, String status, int page, int size);

        TransferView cancel(Long accountId, Long transferId, String reason);
    }

    public interface Reconciliations {
        ReconciliationPreviewView preview(Long accountId, Long financialAccountId, ReconciliationInput input);

        ReconciliationView create(Long accountId, Long financialAccountId, CreateReconciliation command);

        List<ReconciliationView> list(Long accountId, Long financialAccountId);

        ReconciliationView explain(Long accountId, Long financialAccountId, Long reconciliationId, String causeCode, String note);

        ReconciliationView cancel(Long accountId, Long financialAccountId, Long reconciliationId, String reason);
    }
}
