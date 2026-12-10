package com.easyfinance.notes.entrypoint.rest.dto;

import java.time.Instant;

public record PersonalNoteResponseDto(String content, Instant updatedAt) {
}
