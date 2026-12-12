package com.easyfinance.liquidity.domain;

import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/** Rules of the balance reconciliation (R8): difference = declared - computed; no automatic adjustments; stale detection by a hash of the movements. */
public final class ReconciliationRules {

    public static final Set<String> CAUSES = Set.of("UNREGISTERED_MOVEMENT", "TIMING", "BANK_FEE", "PENDING_EF09", "DATA_ERROR", "OTHER");

    private ReconciliationRules() {
    }

    public static BigDecimal difference(BigDecimal declared, BigDecimal computed) {
        return declared.subtract(computed);
    }

    public static String statusFor(BigDecimal difference) {
        return difference.signum() == 0 ? "MATCHED" : "DIFFERENCE_OPEN";
    }

    /** The difference that would remain if the UNASSIGNED net movements truly belonged to the account (shown apart, never applied). */
    public static BigDecimal differenceAfterUnassigned(BigDecimal difference, BigDecimal unassignedNet) {
        return difference.subtract(unassignedNet);
    }

    public static String requireCause(String cause) {
        if (cause == null || !CAUSES.contains(cause)) {
            throw new BusinessRuleViolationException("RECONCILIATION_CAUSE_INVALID", "causeCode must be one of " + new java.util.TreeSet<>(CAUSES) + ".");
        }
        return cause;
    }

    public record MovementKey(LocalDate date, String sourceType, long sourceId, BigDecimal signedAmount) {
    }

    /**
     * Hash of everything the computed balance depends on: the opening balance (id, date, amount) and every computable movement of the account up to asOf, plus
     * the count and net amount of the unassigned bucket. Independent of the order the rows come in.
     */
    public static String movementsHash(long openingId, LocalDate openingDate, BigDecimal openingAmount, LocalDate asOf, List<MovementKey> movements,
                                       long unassignedCount, BigDecimal unassignedNet) {
        StringBuilder sb = new StringBuilder("opening:").append(openingId).append('|').append(openingDate).append('|').append(openingAmount.stripTrailingZeros().toPlainString())
                .append("|asOf:").append(asOf);
        movements.stream()
                .sorted(java.util.Comparator.comparing(MovementKey::date).thenComparing(MovementKey::sourceType).thenComparingLong(MovementKey::sourceId))
                .forEach(m -> sb.append('|').append(m.date()).append(':').append(m.sourceType()).append(':').append(m.sourceId()).append(':').append(m.signedAmount().stripTrailingZeros().toPlainString()));
        sb.append("|unassigned:").append(unassignedCount).append(':').append(unassignedNet.stripTrailingZeros().toPlainString());
        return sha256(sb.toString());
    }

    public static String planHash(long accountId, long financialAccountId, LocalDate asOf, BigDecimal declared, BigDecimal computed, String movementsHash) {
        return sha256("rec|" + accountId + '|' + financialAccountId + '|' + asOf + '|' + declared.stripTrailingZeros().toPlainString() + '|'
                + computed.stripTrailingZeros().toPlainString() + '|' + movementsHash);
    }

    public static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
