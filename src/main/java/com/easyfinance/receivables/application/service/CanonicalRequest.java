package com.easyfinance.receivables.application.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.TreeMap;

/**
 * Canonical representation of a request, used for idempotency fingerprints and preview hashes: keys sorted, texts trimmed and NFC
 * normalized (blank becomes null), money as a plain decimal with scale 2, dates ISO-8601, enums by name. The idempotency key and the
 * preview hash are never part of the content. SHA-256 over the UTF-8 JSON, lower-case hexadecimal.
 */
public final class CanonicalRequest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final TreeMap<String, Object> fields = new TreeMap<>();

    private CanonicalRequest() {
    }

    public static CanonicalRequest of(String operation) {
        return new CanonicalRequest().put("operation", operation);
    }

    public CanonicalRequest put(String name, Object value) {
        fields.put(name, canonical(value));
        return this;
    }

    public CanonicalRequest money(String name, BigDecimal value) {
        fields.put(name, value == null ? null : value.setScale(2, RoundingMode.HALF_UP).toPlainString());
        return this;
    }

    public CanonicalRequest rate(String name, BigDecimal value) {
        fields.put(name, value == null ? null : value.setScale(6, RoundingMode.HALF_UP).toPlainString());
        return this;
    }

    public CanonicalRequest nested(String name, CanonicalRequest value) {
        fields.put(name, value == null ? null : value.fields);
        return this;
    }

    public String json() {
        try {
            return JSON.writeValueAsString(fields);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Canonical request could not be serialized.", ex);
        }
    }

    public String sha256() {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(json().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available.", ex);
        }
    }

    public static String text(String value) {
        if (value == null) {
            return null;
        }
        String normalized = Normalizer.normalize(value.trim(), Normalizer.Form.NFC);
        return normalized.isEmpty() ? null : normalized;
    }

    private static Object canonical(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String s) {
            return text(s);
        }
        if (value instanceof Enum<?> e) {
            return e.name();
        }
        if (value instanceof LocalDate d) {
            return d.toString();
        }
        if (value instanceof BigDecimal) {
            throw new IllegalArgumentException("Use money() or rate() for decimals.");
        }
        return value;
    }
}
