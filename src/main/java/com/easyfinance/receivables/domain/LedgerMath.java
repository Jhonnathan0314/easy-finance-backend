package com.easyfinance.receivables.domain;

import java.math.BigDecimal;
import java.util.List;

/**
 * Pure arithmetic of a receivable ledger: aggregates and the chronological check. It only knows ACTIVE movements and never invents a
 * date: a negative balance blocks an operation ONLY when it is demonstrable with the dates that are actually known.
 */
public final class LedgerMath {

    private LedgerMath() {
    }

    public record Entry(Long id, MovementType type, BigDecimal capital, BigDecimal interest, PartialDate when) {
        boolean addsCapital() {
            return type == MovementType.OPENING_BALANCE || type == MovementType.DISBURSEMENT;
        }

        boolean recoversCapital() {
            return type == MovementType.COLLECTION && capital.signum() > 0;
        }
    }

    public record Aggregates(BigDecimal opening, BigDecimal disbursed, BigDecimal recovered, BigDecimal interest, BigDecimal outstanding) {

        public ReceivableState derivedState() {
            return outstanding.signum() > 0 ? ReceivableState.ACTIVE : ReceivableState.PAID;
        }

        public boolean sameAs(Aggregates other) {
            return opening.compareTo(other.opening) == 0 && disbursed.compareTo(other.disbursed) == 0
                    && recovered.compareTo(other.recovered) == 0 && interest.compareTo(other.interest) == 0
                    && outstanding.compareTo(other.outstanding) == 0;
        }
    }

    public static Aggregates aggregates(List<Entry> active) {
        BigDecimal opening = BigDecimal.ZERO, disbursed = BigDecimal.ZERO, recovered = BigDecimal.ZERO, interest = BigDecimal.ZERO;
        for (Entry e : active) {
            switch (e.type()) {
                case OPENING_BALANCE -> opening = opening.add(e.capital());
                case DISBURSEMENT -> disbursed = disbursed.add(e.capital());
                case COLLECTION -> {
                    recovered = recovered.add(e.capital());
                    interest = interest.add(e.interest());
                }
            }
        }
        return new Aggregates(opening, disbursed, recovered, interest, opening.add(disbursed).subtract(recovered));
    }

    public static boolean hasOrigin(List<Entry> active) {
        return active.stream().anyMatch(Entry::addsCapital);
    }

    /**
     * @param provablyNegative the balance is negative at some moment whatever the unknown dates turn out to be (blocks the operation)
     * @param inconclusive     the dates that are known suggest a negative balance but partial or unknown disbursement dates do not allow
     *                         to prove it (a warning only)
     */
    public record Chronology(boolean provablyNegative, boolean inconclusive) {
    }

    /**
     * For every collection with a known date t = latest possible day of that collection:
     * <ul>
     *   <li>collected(t): capital of the collections that surely happened by t (their latest possible day is not after t);</li>
     *   <li>available(t): capital of the movements that MAY have happened by t (earliest possible day not after t; UNKNOWN always may).
     *       Same-day ties: openings and disbursements count before collections, no hours are invented.</li>
     * </ul>
     * collected(t) &gt; available(t) proves a negative balance. With every date EXACT this is the exact running balance.
     * Collections without a known date are covered by the final-balance rule, not by this check.
     */
    public static Chronology chronology(List<Entry> active) {
        boolean provable = false;
        boolean inconclusive = false;
        boolean partialDisbursement = active.stream().anyMatch(e -> e.type() == MovementType.DISBURSEMENT && !e.when().isExact());
        for (Entry c : active) {
            if (!c.recoversCapital() || !c.when().isKnown()) {
                continue;
            }
            var t = c.when().latest();
            BigDecimal collected = BigDecimal.ZERO;
            for (Entry o : active) {
                if (o.recoversCapital() && o.when().isKnown() && !o.when().latest().isAfter(t)) {
                    collected = collected.add(o.capital());
                }
            }
            BigDecimal mayHave = BigDecimal.ZERO;
            BigDecimal naive = BigDecimal.ZERO;
            for (Entry o : active) {
                if (!o.addsCapital()) {
                    continue;
                }
                boolean possible = !o.when().isKnown() || !o.when().earliest().isAfter(t);
                if (possible) {
                    mayHave = mayHave.add(o.capital());
                }
                // an opening balance is a balance that already existed: with a partial date it is available from the start
                boolean naiveAvailable = o.type() == MovementType.OPENING_BALANCE ? (!o.when().isExact() || !o.when().date().isAfter(t))
                        : (o.when().isExact() && !o.when().date().isAfter(t));
                if (naiveAvailable) {
                    naive = naive.add(o.capital());
                }
            }
            if (collected.compareTo(mayHave) > 0) {
                provable = true;
            } else if (partialDisbursement && collected.compareTo(naive) > 0) {
                inconclusive = true;
            }
        }
        return new Chronology(provable, inconclusive);
    }
}
