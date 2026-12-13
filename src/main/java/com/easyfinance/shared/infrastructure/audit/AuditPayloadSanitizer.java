package com.easyfinance.shared.infrastructure.audit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Removes credentials and transport data before an audit payload reaches durable storage. */
final class AuditPayloadSanitizer {
    private static final String REDACTED = "[REDACTED]";
    private AuditPayloadSanitizer() { }

    static Map<String, Object> sanitize(Map<String, Object> source) {
        if (source == null) return null;
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(key, sensitive(key) ? REDACTED : sanitizeValue(value)));
        return result;
    }

    private static Object sanitizeValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> nested = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                String name = String.valueOf(key);
                nested.put(name, sensitive(name) ? REDACTED : sanitizeValue(item));
            });
            return nested;
        }
        if (value instanceof List<?> list) return list.stream().map(AuditPayloadSanitizer::sanitizeValue).toList();
        return value;
    }

    private static boolean sensitive(String key) {
        String normalized = key == null ? "" : key.toLowerCase(Locale.ROOT);
        return normalized.contains("password") || normalized.contains("token") || normalized.contains("secret")
                || normalized.contains("cookie") || normalized.contains("authorization") || normalized.contains("jwt")
                || normalized.contains("refresh") || normalized.contains("credential") || normalized.contains("filecontent");
    }
}
