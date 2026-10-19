package com.easyfinance.notes.domain.model;

import java.time.Instant;

public record PersonalNote(Long userId, String content, Instant updatedAt) {

    public static final int MAX_LENGTH = 10_000;

    public PersonalNote {
        content = content == null ? "" : content;
    }

    public static PersonalNote empty(Long userId) {
        return new PersonalNote(userId, "", null);
    }
}
