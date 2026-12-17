package com.easyfinance.assets.application.usecase;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DebtPaymentRef;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.LinkedDebtRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.PaymentExpenseRef;
import com.easyfinance.assets.application.response.AssetViews.AssetFinancingView;
import com.easyfinance.assets.application.response.AssetViews.FinancingExpense;
import com.easyfinance.assets.application.response.AssetViews.FinancingPayment;
import com.easyfinance.assets.application.response.AssetViews.FinancingSummary;
import com.easyfinance.assets.application.response.AssetViews.LinkedDebtFinance;
import com.easyfinance.assets.application.service.AssetAccess;
import com.easyfinance.assets.application.service.AssetAssembler;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.AssetRow;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Read-only consolidation of existing asset/debt/payment/expense relations. It never creates a financial record. */
@Service
public class AssetFinancingUseCase {
    private final LiquidityContext context;
    private final AssetAccess access;
    private final AssetRepositoryPort repository;
    private final AssetAssembler assembler;

    public AssetFinancingUseCase(LiquidityContext context, AssetAccess access, AssetRepositoryPort repository, AssetAssembler assembler) {
        this.context = context;
        this.access = access;
        this.repository = repository;
        this.assembler = assembler;
    }

    @Transactional(readOnly = true)
    public AssetFinancingView get(Long accountId, Long assetId) {
        access.reader(accountId);
        AssetRow asset = access.visible(accountId, assetId);
        LocalDate asOf = context.today();
        var assetView = assembler.view(accountId, asset, asOf);
        List<LinkedDebtRow> linked = repository.activeLinkedDebts(accountId, assetId);
        List<Long> debtIds = linked.stream().map(LinkedDebtRow::id).toList();
        List<DebtPaymentRef> payments = repository.activeDebtPayments(accountId, debtIds);
        Map<Long, List<PaymentExpenseRef>> expenses = repository.paymentExpenses(accountId, payments.stream().map(DebtPaymentRef::id).toList()).stream()
                .collect(Collectors.groupingBy(PaymentExpenseRef::paymentId));
        Map<Long, List<DebtPaymentRef>> paymentsByDebt = payments.stream().collect(Collectors.groupingBy(DebtPaymentRef::debtId));

        List<LinkedDebtFinance> debtViews = linked.stream().map(debt -> {
            List<DebtPaymentRef> debtPayments = paymentsByDebt.getOrDefault(debt.id(), List.of());
            BigDecimal capitalPaid = sum(debtPayments, DebtPaymentRef::capital);
            BigDecimal interestPaid = sum(debtPayments, DebtPaymentRef::interest);
            BigDecimal totalPaid = sum(debtPayments, DebtPaymentRef::amount);
            List<FinancingPayment> paymentViews = debtPayments.stream().map(payment -> payment(payment, expenses.getOrDefault(payment.id(), List.of()))).toList();
            return new LinkedDebtFinance(debt.id(), debt.name(), debt.state(), debt.total(), capitalPaid, interestPaid, totalPaid, debt.remaining(), paymentViews);
        }).toList();

        BigDecimal financed = sum(linked, LinkedDebtRow::total);
        BigDecimal pending = sum(linked, LinkedDebtRow::remaining);
        BigDecimal capitalPaid = sum(debtViews, LinkedDebtFinance::capitalAmortized);
        BigDecimal interestPaid = sum(debtViews, LinkedDebtFinance::interestPaid);
        BigDecimal totalPaid = sum(debtViews, LinkedDebtFinance::totalPaid);
        BigDecimal attributable = assetView.attributableValue();
        BigDecimal netWorth = attributable == null ? null : attributable.subtract(pending);
        return new AssetFinancingView(assetId, new FinancingSummary(financed, capitalPaid, interestPaid, totalPaid, pending, attributable, netWorth), debtViews, true);
    }

    private static FinancingPayment payment(DebtPaymentRef payment, List<PaymentExpenseRef> source) {
        List<FinancingExpense> mapped = source.stream().map(e -> new FinancingExpense(e.expenseId(), e.description(), e.technical(), e.reconciled())).toList();
        Long visible = source.stream().filter(PaymentExpenseRef::reconciled).map(PaymentExpenseRef::expenseId).findFirst()
                .orElseGet(() -> source.stream().map(PaymentExpenseRef::expenseId).findFirst().orElse(null));
        return new FinancingPayment(payment.id(), payment.date(), payment.status(), payment.amount(), payment.capital(), payment.interest(), mapped, visible);
    }

    private static <T> BigDecimal sum(List<T> values, Function<T, BigDecimal> getter) {
        return values.stream().map(getter).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
