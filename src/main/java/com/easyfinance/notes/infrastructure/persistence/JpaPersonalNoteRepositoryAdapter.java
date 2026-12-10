package com.easyfinance.notes.infrastructure.persistence;

import com.easyfinance.notes.application.port.out.PersonalNoteRepositoryPort;
import com.easyfinance.notes.domain.model.PersonalNote;
import com.easyfinance.notes.infrastructure.persistence.jpa.PersonalNoteJpaEntity;
import com.easyfinance.notes.infrastructure.persistence.jpa.SpringDataPersonalNoteRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class JpaPersonalNoteRepositoryAdapter implements PersonalNoteRepositoryPort {

    private final SpringDataPersonalNoteRepository repository;

    public JpaPersonalNoteRepositoryAdapter(SpringDataPersonalNoteRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<PersonalNote> findByUserId(Long userId) {
        return repository.findById(userId).map(JpaPersonalNoteRepositoryAdapter::toDomain);
    }

    @Override
    public PersonalNote save(PersonalNote note) {
        PersonalNoteJpaEntity entity = repository.findById(note.userId()).orElseGet(PersonalNoteJpaEntity::new);
        entity.setUserId(note.userId());
        entity.setContent(note.content());
        return toDomain(repository.saveAndFlush(entity));
    }

    private static PersonalNote toDomain(PersonalNoteJpaEntity entity) {
        return new PersonalNote(entity.getUserId(), entity.getContent(), entity.getUpdatedAt());
    }
}
