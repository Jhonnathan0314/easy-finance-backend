package com.easyfinance.notes.application.usecase;

import com.easyfinance.notes.application.port.out.PersonalNoteRepositoryPort;
import com.easyfinance.notes.domain.model.PersonalNote;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PersonalNoteUseCaseTest {

    private final CurrentUserProvider currentUserProvider = mock(CurrentUserProvider.class);
    private final PersonalNoteRepositoryPort repository = mock(PersonalNoteRepositoryPort.class);
    private final PersonalNoteUseCase useCase = new PersonalNoteUseCase(currentUserProvider, repository);

    private void authenticate() {
        when(currentUserProvider.currentUser())
                .thenReturn(Optional.of(new CurrentUser(7L, 70L, "a@x.com", Set.of(), true)));
    }

    @Test
    void returnsAnEmptyNoteWhenTheUserHasNone() {
        authenticate();
        when(repository.findByUserId(7L)).thenReturn(Optional.empty());

        var response = useCase.getPersonalNote();

        assertThat(response.content()).isEmpty();
        assertThat(response.updatedAt()).isNull();
    }

    @Test
    void savesTheNoteForTheCurrentUserOnly() {
        authenticate();
        when(repository.save(any())).thenAnswer(invocation -> {
            PersonalNote note = invocation.getArgument(0);
            return new PersonalNote(note.userId(), note.content(), Instant.parse("2026-06-01T00:00:00Z"));
        });

        var response = useCase.savePersonalNote("Presté 50.000 a Ana");

        ArgumentCaptor<PersonalNote> captor = ArgumentCaptor.forClass(PersonalNote.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().userId()).isEqualTo(7L);
        assertThat(response.content()).isEqualTo("Presté 50.000 a Ana");
        assertThat(response.updatedAt()).isNotNull();
    }

    @Test
    void rejectsNotesThatAreTooLong() {
        authenticate();

        assertThatThrownBy(() -> useCase.savePersonalNote("x".repeat(PersonalNote.MAX_LENGTH + 1)))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("PERSONAL_NOTE_TOO_LONG"));
        verify(repository, never()).save(any());
    }

    @Test
    void requiresAuthentication() {
        when(currentUserProvider.currentUser()).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.getPersonalNote()).isInstanceOf(UnauthorizedOperationException.class);
    }
}
