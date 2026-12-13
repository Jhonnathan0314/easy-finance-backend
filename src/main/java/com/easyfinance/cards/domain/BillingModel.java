package com.easyfinance.cards.domain;

import com.easyfinance.cards.domain.BillingCalendar.Period;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Calculated figures of the billing periods of a card, with the payments applied FIFO (oldest unpaid first). Pure and unit-tested.
 * <p>
 * The FIFO application is an ESTIMATE of how the payments are applied, NOT a confirmed rule of the bank: every derived figure is {@code basis=ESTIMATED} and {@link #PAYMENT_APPLICATION}
 * is "ESTIMATED_FIFO". Interest and late interest are NEVER computed: only the charges the user registered exist. Four different magnitudes are kept apart:
 * <ol>
 *   <li>saldo total (total balance owed to the bank) - not here, see the summary (revolving liability + installment capital);</li>
 *   <li>pago minimo - ONLY declared (null = unknown, never calculated);</li>
 *   <li>pago total facturado ({@link PeriodFigures#totalDue}) - the unpaid balance carried + the net charges of the period (- what was paid inside it); it EXCLUDES the capital of installments not
 *       billed yet; a declared {@code payment_total} replaces it;</li>
 *   <li>saldo pendiente ({@link PeriodFigures#pending}) - what is still unpaid of THIS period after the payments applied to it.</li>
 * </ol>
 * A payment dated inside the period (before its cut) pays the older unpaid balances first and then reduces the period as a credit; a payment after the cut pays the oldest unpaid period. A declared
 * statement with payment_total is authoritative: it replaces the older buckets (the bank already netted the payments it knew about) and only later payments apply to it.
 */
public final class BillingModel {

    public static final String PAYMENT_APPLICATION = "ESTIMATED_FIFO";

    public enum FlowKind { CHARGE, CREDIT, PAYMENT }

    /** amount is always positive. */
    public record Flow(LocalDate date, FlowKind kind, BigDecimal amount) {
    }

    /** Declared figures of a statement that the model uses. paymentTotal / minimum null = unknown. */
    public record DeclaredFigures(BigDecimal paymentTotal, BigDecimal minimum) {
    }

    public enum Status { OPEN, BILLED, PARTIALLY_PAID, PAID, OVERDUE }

    public enum OverdueKind { BELOW_MINIMUM, ABOVE_MINIMUM_BELOW_TOTAL, MINIMUM_UNKNOWN }

    /**
     * previousUnpaid: unpaid balance carried into the period; charges / credits / paymentsInPeriod: the flows dated inside it; totalDue (pago total facturado, ESTIMATED unless declared);
     * paymentsApplied: applied to THIS period (FIFO); pending: still unpaid of THIS period; cumulativePending: this + older ones. For the open period totalDue / pending are provisional.
     */
    public record PeriodFigures(Period period, Status status, OverdueKind overdueKind, boolean minimumKnown, BigDecimal minimumPayment, BigDecimal previousUnpaid, BigDecimal charges,
                                BigDecimal credits, BigDecimal paymentsInPeriod, BigDecimal totalDue, String totalDueBasis, BigDecimal paymentsApplied, BigDecimal pending, BigDecimal cumulativePending) {
    }

    /** carry: the opening balance (+ everything dated before the first period), its payments applied and what is still unpaid. */
    public record Carry(BigDecimal opening, BigDecimal applied, BigDecimal remaining) {
    }

    public record Result(Carry carry, List<PeriodFigures> periods, BigDecimal unappliedPayments) {
    }

    private static final class Bucket {
        BigDecimal remaining;
        BigDecimal applied = BigDecimal.ZERO;

        Bucket(BigDecimal remaining) {
            this.remaining = remaining;
        }
    }

    private BillingModel() {
    }

    private static BigDecimal sum(List<Flow> flows, FlowKind kind, LocalDate from, LocalDate to) {
        BigDecimal total = BigDecimal.ZERO;
        for (Flow f : flows) {
            if (f.kind() == kind && (from == null || !f.date().isBefore(from)) && (to == null || !f.date().isAfter(to))) {
                total = total.add(f.amount());
            }
        }
        return total;
    }

    /** Applies {@code amount} to the buckets oldest first; returns what is left over (surplus). */
    private static BigDecimal apply(List<Bucket> buckets, BigDecimal amount) {
        BigDecimal left = amount;
        for (Bucket b : buckets) {
            if (left.signum() <= 0) {
                break;
            }
            if (b.remaining.signum() <= 0) {
                continue;
            }
            BigDecimal use = left.min(b.remaining);
            b.remaining = b.remaining.subtract(use);
            b.applied = b.applied.add(use);
            left = left.subtract(use);
        }
        return left;
    }

    /**
     * @param openingRevolving revolving liability of the opening balance (0 when the card has no opening)
     * @param carryFrom        first date the carry covers (opening day + 1); flows dated before the first period belong to the carry
     * @param declared         declared figures by statement id
     */
    public static Result compute(List<Period> periods, Map<Long, DeclaredFigures> declared, BigDecimal openingRevolving, List<Flow> flows, LocalDate asOf) {
        List<Bucket> buckets = new ArrayList<>();
        Bucket carry = new Bucket(openingRevolving.max(BigDecimal.ZERO));
        buckets.add(carry);
        BigDecimal surplus = openingRevolving.signum() < 0 ? openingRevolving.negate() : BigDecimal.ZERO;
        LocalDate firstStart = periods.isEmpty() ? null : periods.get(0).start();
        // everything dated before the first period (or everything, without periods) belongs to the carry: charges add to it, credits / payments pay it
        LocalDate carryTo = firstStart == null ? asOf : firstStart.minusDays(1);
        BigDecimal carryNet = sum(flows, FlowKind.CHARGE, null, carryTo).subtract(sum(flows, FlowKind.CREDIT, null, carryTo));
        carry.remaining = carry.remaining.add(carryNet.max(BigDecimal.ZERO));
        BigDecimal pre = sum(flows, FlowKind.PAYMENT, null, carryTo).add(carryNet.signum() < 0 ? carryNet.negate() : BigDecimal.ZERO).add(surplus);
        surplus = apply(buckets, pre);
        BigDecimal carryOpening = openingRevolving.max(BigDecimal.ZERO).add(carryNet.max(BigDecimal.ZERO));

        List<PeriodFigures> out = new ArrayList<>();
        List<Bucket> periodBuckets = new ArrayList<>();
        for (Period p : periods) {
            LocalDate to = p.cut() == null || p.cut().isAfter(asOf) ? asOf : p.cut();
            BigDecimal charges = sum(flows, FlowKind.CHARGE, p.start(), to);
            BigDecimal credits = sum(flows, FlowKind.CREDIT, p.start(), to);
            BigDecimal payments = sum(flows, FlowKind.PAYMENT, p.start(), to);
            BigDecimal unpaidBefore = buckets.stream().map(b -> b.remaining).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal net = charges.subtract(credits);
            Bucket own = new Bucket(net.max(BigDecimal.ZERO));
            buckets.add(own);
            // surplus from earlier (overpayments / credits) and this period's own credit excess + payments, FIFO
            BigDecimal pool = surplus.add(net.signum() < 0 ? net.negate() : BigDecimal.ZERO).add(payments);
            surplus = apply(buckets, pool);
            DeclaredFigures d = p.statementId() == null ? null : declared.get(p.statementId());
            boolean auth = d != null && d.paymentTotal() != null && p.closedAt(asOf);
            if (auth) {
                for (Bucket b : buckets) {
                    b.remaining = BigDecimal.ZERO;
                }
                own.remaining = d.paymentTotal();
                own.applied = BigDecimal.ZERO;
                surplus = BigDecimal.ZERO;
            }
            BigDecimal totalDue = auth ? d.paymentTotal() : buckets.stream().map(b -> b.remaining).reduce(BigDecimal.ZERO, BigDecimal::add);
            periodBuckets.add(own);
            out.add(new PeriodFigures(p, Status.OPEN, null, d != null && d.minimum() != null, d == null ? null : d.minimum(), unpaidBefore, charges, credits, payments, totalDue,
                    auth ? "DECLARED" : "ESTIMATED", BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));
        }
        // final figures after ALL payments up to asOf were applied
        List<PeriodFigures> result = new ArrayList<>();
        BigDecimal cumulative = carry.remaining;
        for (int i = 0; i < out.size(); i++) {
            PeriodFigures f = out.get(i);
            Bucket b = periodBuckets.get(i);
            cumulative = cumulative.add(b.remaining);
            Period p = f.period();
            boolean closed = p.closedAt(asOf);
            Status status;
            OverdueKind kind = null;
            if (!closed) {
                status = Status.OPEN;
            } else if (b.remaining.signum() == 0) {
                status = Status.PAID;
            } else if (p.due() != null && p.due().isBefore(asOf)) {
                status = Status.OVERDUE;
                kind = f.minimumKnown() ? (b.applied.compareTo(f.minimumPayment()) < 0 ? OverdueKind.BELOW_MINIMUM : OverdueKind.ABOVE_MINIMUM_BELOW_TOTAL) : OverdueKind.MINIMUM_UNKNOWN;
            } else {
                status = b.applied.signum() > 0 ? Status.PARTIALLY_PAID : Status.BILLED;
            }
            result.add(new PeriodFigures(p, status, kind, f.minimumKnown(), f.minimumPayment(), f.previousUnpaid(), f.charges(), f.credits(), f.paymentsInPeriod(), f.totalDue(), f.totalDueBasis(),
                    b.applied, b.remaining, cumulative));
        }
        return new Result(new Carry(carryOpening, carry.applied, carry.remaining), result, surplus);
    }
}
