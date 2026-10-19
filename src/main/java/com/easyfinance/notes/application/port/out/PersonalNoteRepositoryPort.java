package com.easyfinance.notes.application.port.out;

import com.easyfinance.notes.domain.model.PersonalNote;

import java.util.Optional;

public interface PersonalNoteRepositoryPort {

    Optional<PersonalNote> findByUserId(Long userId);

    PersonalNote save(PersonalNote note);
}
