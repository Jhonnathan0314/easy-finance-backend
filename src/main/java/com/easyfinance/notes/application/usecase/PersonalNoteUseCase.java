package com.easyfinance.notes.application.usecase;

import com.easyfinance.notes.application.port.in.GetPersonalNotePort;
import com.easyfinance.notes.application.port.in.SavePersonalNotePort;
import com.easyfinance.notes.application.port.out.PersonalNoteRepositoryPort;
import com.easyfinance.notes.application.response.PersonalNoteResponse;
import com.easyfinance.notes.domain.model.PersonalNote;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Free-text personal note owned by the authenticated user; never shared with other users. */
@Service
public class PersonalNoteUseCase implements GetPersonalNotePort, SavePersonalNotePort {

    private final CurrentUserProvider currentUserProvider;
    private final PersonalNoteRepositoryPort repository;

    public PersonalNoteUseCase(CurrentUserProvider currentUserProvider, PersonalNoteRepositoryPort repository) {
        this.currentUserProvider = currentUserProvider;
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public PersonalNoteResponse getPersonalNote() {
        Long userId = currentUser().userId();
        return toResponse(repository.findByUserId(userId).orElseGet(() -> PersonalNote.empty(userId)));
    }

    @Override
    @Transactional
    public PersonalNoteResponse savePersonalNote(String content) {
        if (content != null && content.length() > PersonalNote.MAX_LENGTH) {
            throw new BusinessRuleViolationException(
                    "PERSONAL_NOTE_TOO_LONG",
                    "Personal note must be at most " + PersonalNote.MAX_LENGTH + " characters."
            );
        }
        Long userId = currentUser().userId();
        return toResponse(repository.save(new PersonalNote(userId, content, null)));
    }

    private CurrentUser currentUser() {
        return currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }

    private PersonalNoteResponse toResponse(PersonalNote note) {
        return new PersonalNoteResponse(note.content(), note.updatedAt());
    }
}
