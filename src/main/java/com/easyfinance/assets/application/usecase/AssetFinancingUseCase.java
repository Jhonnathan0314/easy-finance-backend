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
import com.easyfinance.assets.application.service.AssetDebtBalance;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.AssetRow;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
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
            BigDecimal capitalPaid = allocated(sum(debtPayments, DebtPaymentRef::capital), debt.allocationPercent());
            BigDecimal interestPaid = allocated(sum(debtPayments, DebtPaymentRef::interest), debt.allocationPercent());
            BigDecimal totalPaid = allocated(sum(debtPayments, DebtPaymentRef::amount), debt.allocationPercent());
            List<FinancingPayment> paymentViews = debtPayments.stream().map(payment -> payment(payment, expenses.getOrDefault(payment.id(), List.of()), debt.allocationPercent())).toList();
            return new LinkedDebtFinance(debt.id(), debt.name(), debt.state(), allocated(debt.total(), debt.allocationPercent()), capitalPaid, interestPaid, totalPaid,
                    allocated(debt.remaining(), debt.allocationPercent()), paymentViews);
        }).toList();

        BigDecimal financed = linked.stream().map(debt -> allocated(debt.total(), debt.allocationPercent())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal pending = AssetDebtBalance.pending(linked);
        BigDecimal capitalPaid = sum(debtViews, LinkedDebtFinance::capitalAmortized);
        BigDecimal interestPaid = sum(debtViews, LinkedDebtFinance::interestPaid);
        BigDecimal totalPaid = sum(debtViews, LinkedDebtFinance::totalPaid);
        BigDecimal excessPaid = linked.stream().map(debt -> paymentsByDebt.getOrDefault(debt.id(), List.of()).stream()
                .map(p -> allocated(sum(expenses.getOrDefault(p.id(), List.of()), PaymentExpenseRef::excessAmount), debt.allocationPercent()))
                .reduce(BigDecimal.ZERO, BigDecimal::add)).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal attributable = assetView.attributableValue();
        BigDecimal netWorth = attributable == null ? null : attributable.subtract(pending);
        List<String> limitations = new ArrayList<>();
        linked.stream().filter(debt -> !capitalHistoryReconciles(debt, paymentsByDebt.getOrDefault(debt.id(), List.of())))
                .forEach(debt -> limitations.add("Deuda " + debt.name() + ": los movimientos de capital no permiten reconciliar completamente el capital financiado, amortizado y pendiente."));
        return new AssetFinancingView(assetId, new FinancingSummary(financed, capitalPaid, interestPaid, totalPaid, pending, excessPaid, attributable, netWorth), debtViews,
                limitations.isEmpty(), List.copyOf(limitations));
    }

    private static FinancingPayment payment(DebtPaymentRef payment, List<PaymentExpenseRef> source, BigDecimal allocationPercent) {
        List<FinancingExpense> mapped = source.stream().map(e -> new FinancingExpense(e.expenseId(), e.description(), e.technical(), e.reconciled(), e.excessAmount())).toList();
        BigDecimal excess = sum(source, PaymentExpenseRef::excessAmount);
        Long visible = source.stream().filter(PaymentExpenseRef::reconciled).map(PaymentExpenseRef::expenseId).findFirst()
                .orElseGet(() -> source.stream().map(PaymentExpenseRef::expenseId).findFirst().orElse(null));
        return new FinancingPayment(payment.id(), payment.date(), payment.status(), allocated(payment.amount(), allocationPercent), allocated(payment.capital(), allocationPercent),
                allocated(payment.interest(), allocationPercent), allocated(excess, allocationPercent), mapped, visible);
    }

    private static BigDecimal allocated(BigDecimal value, BigDecimal percent) {
        return AssetDebtBalance.allocated(value, percent);
    }

    /**
     * Historical standard debts may predate debt_capital_movements. Their origin is
     * undocumented, but the financing history is still complete when the persisted
     * capital, paid capital and pending capital reconcile arithmetically. When
     * movements exist, they remain the stronger source for the reconciliation.
     */
    private static boolean capitalHistoryReconciles(LinkedDebtRow debt, List<DebtPaymentRef> payments) {
        BigDecimal capitalPaid = sum(payments, DebtPaymentRef::capital);
        BigDecimal financedBasis = debt.capitalMovementCount() == 0 ? debt.total() : debt.capitalMovementPrincipal();
        return financedBasis.subtract(capitalPaid).compareTo(debt.remaining()) == 0
                || debt.total().subtract(capitalPaid).compareTo(debt.remaining()) == 0;
    }

    private static <T> BigDecimal sum(List<T> values, Function<T, BigDecimal> getter) {
        return values.stream().map(getter).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
