package com.easyfinance.receivables.infrastructure.persistence;

import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.SummaryQueryPort;
import com.easyfinance.receivables.application.response.ReceivableResponses.AmountBucket;
import com.easyfinance.receivables.application.response.ReceivableResponses.CashEffectAmounts;
import com.easyfinance.receivables.application.response.ReceivableResponses.CounterpartyTotals;
import com.easyfinance.receivables.application.response.ReceivableResponses.CountsByState;
import com.easyfinance.receivables.application.response.ReceivableResponses.CurrentBlock;
import com.easyfinance.receivables.application.response.ReceivableResponses.CurrentTotals;
import com.easyfinance.receivables.application.response.ReceivableResponses.MovementAmounts;
import com.easyfinance.receivables.application.response.ReceivableResponses.PeriodBlock;
import com.easyfinance.receivables.application.response.ReceivableResponses.PeriodRow;
import com.easyfinance.receivables.application.response.ReceivableResponses.SummaryResponse;
import com.easyfinance.receivables.domain.CashEffect;
import com.easyfinance.receivables.domain.DatePrecision;
import com.easyfinance.receivables.domain.MovementType;
import com.easyfinance.receivables.domain.PartialDate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Receivables summary. Current block: stored aggregates (CANCELLED receivables are counted but contribute zero to every balance).
 * Period block: ACTIVE disbursements and collections only (an opening balance is neither a disbursement nor a cash movement).
 * EXACT dates in [from, to] and MONTH periods entirely inside the range go to monthly rows; YEAR periods entirely inside go to
 * yearOnlyWithinRange; MONTH/YEAR partially overlapping go to partialOverlapWithRange; UNKNOWN dates stay apart; the rest is outside.
 */
@Repository
public class JdbcSummaryRepository implements SummaryQueryPort {

    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);

    private final JdbcTemplate jdbc;

    public JdbcSummaryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public SummaryResponse summary(Long accountId, LocalDate from, LocalDate to, Instant generatedAt) {
        return new SummaryResponse(current(accountId, generatedAt), period(accountId, from, to));
    }

    private CurrentBlock current(Long accountId, Instant generatedAt) {
        long[] counts = new long[3];
        BigDecimal[] total = zeros(5);
        Map<Long, BigDecimal[]> byCp = new TreeMap<>();
        Map<Long, String> names = new java.util.HashMap<>();
        jdbc.query("""
                SELECT r.counterparty_id, c.name, r.state, r.opening_principal, r.disbursed_principal_registered, r.recovered_principal_registered,
                       r.interest_collected_registered, r.principal_outstanding
                FROM receivables r JOIN counterparties c ON c.account_id = r.account_id AND c.id = r.counterparty_id
                WHERE r.account_id = ? ORDER BY r.counterparty_id, r.id
                """, rs -> {
            String state = rs.getString("state");
            counts[switch (state) { case "ACTIVE" -> 0; case "PAID" -> 1; default -> 2; }]++;
            if (state.equals("CANCELLED")) {
                return;
            }
            Long cp = rs.getLong("counterparty_id");
            names.put(cp, rs.getString("name"));
            BigDecimal[] row = byCp.computeIfAbsent(cp, k -> zeros(5));
            String[] cols = {"opening_principal", "disbursed_principal_registered", "recovered_principal_registered", "interest_collected_registered", "principal_outstanding"};
            for (int i = 0; i < cols.length; i++) {
                BigDecimal v = rs.getBigDecimal(cols[i]);
                row[i] = row[i].add(v);
                total[i] = total[i].add(v);
            }
        }, accountId);
        List<CounterpartyTotals> list = new ArrayList<>();
        byCp.forEach((id, r) -> list.add(new CounterpartyTotals(id, names.get(id), r[0], r[1], r[2], r[3], r[4])));
        return new CurrentBlock(generatedAt, "Registered balances, not liquidity", true,
                new CurrentTotals(total[0], total[1], total[2], total[3], total[4], new CountsByState(counts[0], counts[1], counts[2])), list);
    }

    private static final class Acc {
        BigDecimal disb = ZERO, rec = ZERO, interest = ZERO;
        long count;
        final Map<CashEffect, BigDecimal[]> byCash = new EnumMap<>(CashEffect.class);
        boolean approximate;

        void add(MovementType type, BigDecimal capital, BigDecimal intr, CashEffect effect) {
            BigDecimal[] c = byCash.computeIfAbsent(effect, k -> zeros(3));
            if (type == MovementType.DISBURSEMENT) {
                disb = disb.add(capital);
                c[0] = c[0].add(capital);
            } else {
                rec = rec.add(capital);
                interest = interest.add(intr);
                c[1] = c[1].add(capital);
                c[2] = c[2].add(intr);
            }
            count++;
        }

        MovementAmounts amounts() {
            return new MovementAmounts(disb, rec, interest);
        }
    }

    private PeriodBlock period(Long accountId, LocalDate from, LocalDate to) {
        Map<YearMonth, Acc> months = new TreeMap<>();
        Acc confirmed = new Acc(), year = new Acc(), partial = new Acc(), undated = new Acc();
        jdbc.query("""
                SELECT movement_type, capital_amount, interest_amount, movement_date, date_precision, cash_effect
                FROM receivable_movements
                WHERE account_id = ? AND status = 'ACTIVE' AND movement_type IN ('DISBURSEMENT', 'COLLECTION')
                ORDER BY id
                """, rs -> {
            MovementType type = MovementType.valueOf(rs.getString("movement_type"));
            BigDecimal capital = rs.getBigDecimal("capital_amount");
            BigDecimal intr = rs.getBigDecimal("interest_amount");
            CashEffect effect = CashEffect.valueOf(rs.getString("cash_effect"));
            LocalDate date = rs.getObject("movement_date", LocalDate.class);
            PartialDate when = PartialDate.of(date, DatePrecision.valueOf(rs.getString("date_precision")));
            if (!when.isKnown()) {
                undated.add(type, capital, intr, effect);
                return;
            }
            LocalDate lo = when.earliest(), hi = when.latest();
            if (hi.isBefore(from) || lo.isAfter(to)) {
                return;
            }
            boolean inside = !lo.isBefore(from) && !hi.isAfter(to);
            switch (when.precision()) {
                case EXACT -> {
                    Acc m = months.computeIfAbsent(YearMonth.from(lo), k -> new Acc());
                    m.add(type, capital, intr, effect);
                    confirmed.add(type, capital, intr, effect);
                }
                case MONTH -> {
                    if (inside) {
                        Acc m = months.computeIfAbsent(YearMonth.from(lo), k -> new Acc());
                        m.approximate = true;
                        m.add(type, capital, intr, effect);
                        confirmed.add(type, capital, intr, effect);
                    } else {
                        partial.add(type, capital, intr, effect);
                    }
                }
                default -> (inside ? year : partial).add(type, capital, intr, effect);
            }
        }, accountId);
        List<PeriodRow> rows = new ArrayList<>();
        months.forEach((ym, a) -> {
            List<CashEffectAmounts> byCash = new ArrayList<>();
            a.byCash.forEach((e, v) -> byCash.add(new CashEffectAmounts(e, v[0], v[1], v[2])));
            rows.add(new PeriodRow(ym.toString(), a.approximate, a.amounts(), byCash));
        });
        return new PeriodBlock(from, to, false, confirmed.amounts(), rows,
                new AmountBucket(year.count, year.amounts()), new AmountBucket(partial.count, partial.amounts()), new AmountBucket(undated.count, undated.amounts()));
    }

    private static BigDecimal[] zeros(int n) {
        BigDecimal[] a = new BigDecimal[n];
        java.util.Arrays.fill(a, ZERO);
        return a;
    }
}
