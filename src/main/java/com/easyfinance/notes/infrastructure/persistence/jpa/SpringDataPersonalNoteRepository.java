package com.easyfinance.notes.infrastructure.persistence.jpa;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SpringDataPersonalNoteRepository extends JpaRepository<PersonalNoteJpaEntity, Long> {
}
