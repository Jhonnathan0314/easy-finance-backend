package com.easyfinance.receivables.domain;

/** Explicit reference of an ALREADY_RECORDED_ELSEWHERE movement. EF_* carries {@code recordId}; EXTERNAL_DOCUMENT carries {@code text} (never verified). */
public record CashReference(CashReferenceKind kind, Long recordId, String text) {
}
