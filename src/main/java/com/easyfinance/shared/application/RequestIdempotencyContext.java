package com.easyfinance.shared.application;

/** Request-scoped transport key. Legacy clients that do not send the header retain their existing behavior. */
public final class RequestIdempotencyContext {
    private static final ThreadLocal<String> KEY = new ThreadLocal<>();
    private RequestIdempotencyContext() { }
    public static void set(String key) { if (key != null && !key.isBlank()) KEY.set(key.trim()); }
    public static String key() { return KEY.get(); }
    public static void clear() { KEY.remove(); }
}
