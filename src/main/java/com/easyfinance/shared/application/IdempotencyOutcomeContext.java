package com.easyfinance.shared.application;

/** Transport outcome used only to select 201 for a first create and 200 for a replay. */
public final class IdempotencyOutcomeContext {
    private static final ThreadLocal<Boolean> REPLAY = new ThreadLocal<>();
    private IdempotencyOutcomeContext() { }
    public static void set(boolean replay) { REPLAY.set(replay); }
    public static boolean replay() { return Boolean.TRUE.equals(REPLAY.get()); }
    public static void clear() { REPLAY.remove(); }
}
