package com.easyfinance.support;

import org.assertj.core.api.ThrowingConsumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Asserts that a database rejection was caused by a specific named constraint, so a rejection test cannot
 * pass because of an unrelated failure (for example a missing mandatory column in the fixture).
 */
public final class SqlConstraintAssertions {

    private SqlConstraintAssertions() {
    }

    public static ThrowingConsumer<Throwable> violatesConstraint(String constraintName) {
        return throwable -> {
            Throwable root = throwable;
            while (root.getCause() != null && root.getCause() != root) {
                root = root.getCause();
            }
            assertThat(root.getMessage())
                    .as("root cause of the rejection")
                    .contains("\"" + constraintName + "\"");
        };
    }
}
