package com.easyfinance.notes.entrypoint.rest.dto;

import jakarta.validation.constraints.Size;

public record PersonalNoteRequest(
        @Size(max = 10000, message = "Personal note must be at most 10000 characters.")
        String content
) {
}
