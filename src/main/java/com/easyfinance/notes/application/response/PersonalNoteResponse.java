package com.easyfinance.notes.application.response;

import java.time.Instant;

public record PersonalNoteResponse(String content, Instant updatedAt) {
}
