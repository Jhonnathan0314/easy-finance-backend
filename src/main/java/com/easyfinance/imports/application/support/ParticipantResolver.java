package com.easyfinance.imports.application.support;

import com.easyfinance.accounts.application.port.out.AccountParticipantRepositoryPort;
import com.easyfinance.accounts.application.port.out.ParticipantLookupPort;
import com.easyfinance.accounts.application.response.ParticipantInfo;
import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.application.service.AssignedParticipantValidator;
import com.easyfinance.accounts.domain.model.AccountParticipantStatus;
import com.easyfinance.shared.domain.DomainException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Resolución de participantes compartida por los importadores (misma regla que antes: etiqueta, nombre o correo; respeta quién puede asignar a quién). */
@Component
public class ParticipantResolver {

    public record Candidate(Long participantId, String label, String displayName, String email) {
    }

    public record Catalog(Map<Long, Candidate> byId, Map<String, List<Candidate>> aliases) {
        public List<String> labels() {
            return byId.values().stream().map(Candidate::label).sorted().toList();
        }
    }

    public record Resolution(Long participantId, String label) {
    }

    private final AccountParticipantRepositoryPort accountParticipantRepository;
    private final ParticipantLookupPort participantLookupPort;
    private final AssignedParticipantValidator assignedParticipantValidator;

    public ParticipantResolver(
            AccountParticipantRepositoryPort accountParticipantRepository,
            ParticipantLookupPort participantLookupPort,
            AssignedParticipantValidator assignedParticipantValidator
    ) {
        this.accountParticipantRepository = accountParticipantRepository;
        this.participantLookupPort = participantLookupPort;
        this.assignedParticipantValidator = assignedParticipantValidator;
    }

    public Catalog catalog(Long accountId) {
        var activeMemberships = accountParticipantRepository.findByAccountId(accountId).stream()
                .filter(membership -> membership.status() == AccountParticipantStatus.ACTIVE)
                .toList();
        Map<Long, ParticipantInfo> participants = participantLookupPort.findByParticipantIds(
                activeMemberships.stream().map(membership -> membership.participantId()).toList());
        Map<Long, Candidate> byId = activeMemberships.stream()
                .map(membership -> participants.get(membership.participantId()))
                .filter(Objects::nonNull)
                .filter(ParticipantInfo::active)
                .map(info -> new Candidate(info.participantId(), label(info), info.displayName(), info.email()))
                .collect(Collectors.toMap(Candidate::participantId, Function.identity(), (first, second) -> first));
        Map<String, List<Candidate>> aliases = new HashMap<>();
        for (Candidate candidate : byId.values()) {
            addAlias(aliases, candidate.label(), candidate);
            addAlias(aliases, candidate.displayName(), candidate);
            addAlias(aliases, candidate.email(), candidate);
        }
        return new Catalog(byId, aliases);
    }

    /**
     * Resuelve la columna de participante de una fila. Vacío = el usuario actual (o ninguno si {@code nullable}). Añade el error a la fila y devuelve null si no es válido.
     */
    public Resolution resolve(RowReader row, String key, AccountAccess access, Catalog catalog, boolean nullable) {
        String label = row.text(key);
        Long requested = null;
        if (label != null) {
            List<Candidate> candidates = catalog.aliases().get(ImportText.catalogKey(label));
            if (candidates == null || candidates.isEmpty()) {
                row.error(key, "IMPORT_PARTICIPANT_NOT_FOUND", "el participante «" + label + "» no existe en la cuenta o está inactivo.");
                return null;
            }
            if (candidates.size() > 1) {
                row.error(key, "IMPORT_PARTICIPANT_AMBIGUOUS", "el participante «" + label + "» es ambiguo; use «Nombre <correo>».");
                return null;
            }
            requested = candidates.getFirst().participantId();
        } else if (nullable) {
            return new Resolution(null, null);
        }
        try {
            Long resolved = nullable
                    ? assignedParticipantValidator.resolveNullableAssignedParticipantId(access, requested)
                    : assignedParticipantValidator.resolveAssignedParticipantId(access, requested);
            Candidate candidate = catalog.byId().get(resolved);
            String shown = candidate == null ? label : candidate.label();
            row.display(key, shown);
            return new Resolution(resolved, shown);
        } catch (DomainException ex) {
            row.error(key, switch (ex.code()) {
                case "ASSIGNED_PARTICIPANT_NOT_ALLOWED" -> "IMPORT_PARTICIPANT_NOT_ALLOWED";
                case "ASSIGNED_PARTICIPANT_NOT_FOUND", "ASSIGNED_PARTICIPANT_NOT_ACTIVE" -> "IMPORT_PARTICIPANT_NOT_FOUND";
                default -> "IMPORT_PARTICIPANT_INVALID";
            }, switch (ex.code()) {
                case "ASSIGNED_PARTICIPANT_NOT_ALLOWED" -> "su usuario no puede asignar este participante.";
                case "ASSIGNED_PARTICIPANT_NOT_FOUND", "ASSIGNED_PARTICIPANT_NOT_ACTIVE" -> "el participante no existe en la cuenta o está inactivo.";
                default -> "el participante no es válido.";
            });
            return null;
        }
    }

    private static void addAlias(Map<String, List<Candidate>> aliases, String alias, Candidate candidate) {
        String normalized = ImportText.catalogKey(alias);
        if (normalized.isBlank()) {
            return;
        }
        List<Candidate> list = aliases.computeIfAbsent(normalized, ignored -> new ArrayList<>());
        if (list.stream().noneMatch(existing -> existing.participantId().equals(candidate.participantId()))) {
            list.add(candidate);
        }
    }

    private static String label(ParticipantInfo participant) {
        if (participant.email() == null || participant.email().isBlank()) {
            return participant.displayName();
        }
        return participant.displayName() + " <" + participant.email() + ">";
    }
}
