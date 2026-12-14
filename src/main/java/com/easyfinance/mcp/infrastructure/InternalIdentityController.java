package com.easyfinance.mcp.infrastructure;

import com.easyfinance.identity.application.port.out.ParticipantRepositoryPort;
import com.easyfinance.identity.application.port.out.PasswordHasherPort;
import com.easyfinance.identity.application.port.out.UserRepositoryPort;
import com.easyfinance.identity.domain.model.ParticipantStatus;
import com.easyfinance.identity.domain.model.UserStatus;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.stream.Collectors;
import java.security.cert.X509Certificate;

/** Read-only credential bridge for the Keycloak User Storage SPI. It never returns password material. */
@RestController
@RequestMapping("/internal/identity/keycloak")
public class InternalIdentityController {
    private final InternalIdentityProperties properties;
    private final UserRepositoryPort users;
    private final ParticipantRepositoryPort participants;
    private final PasswordHasherPort passwords;

    public InternalIdentityController(InternalIdentityProperties properties, UserRepositoryPort users,
                                      ParticipantRepositoryPort participants, PasswordHasherPort passwords) {
        this.properties = properties; this.users = users; this.participants = participants; this.passwords = passwords;
    }

    @PostMapping("/validate-credentials")
    @ResponseStatus(HttpStatus.OK)
    public IdentityLookup validate(@Valid @RequestBody Credentials request, HttpServletRequest servletRequest) {
        requireClientCertificate(servletRequest);
        if (!properties.isEnabled()) throw new UnauthorizedOperationException("INTERNAL_IDENTITY_DISABLED", "Internal identity bridge is disabled.");
        var user = users.findByEmail(request.email().trim().toLowerCase())
                .filter(value -> passwords.matches(request.password(), value.passwordHash()))
                .filter(value -> value.status() == UserStatus.ACTIVE)
                .orElseThrow(InternalIdentityController::invalidCredentials);
        var participant = participants.findByUserId(user.id())
                .filter(value -> value.status() == ParticipantStatus.ACTIVE)
                .orElseThrow(InternalIdentityController::invalidCredentials);
        return new IdentityLookup(user.id(), user.email(), user.fullName(), participant.id(), user.globalRoles().stream().map(Enum::name).collect(Collectors.toSet()));
    }

    @PostMapping("/lookup")
    @ResponseStatus(HttpStatus.OK)
    public IdentityLookup lookup(@Valid @RequestBody Lookup request, HttpServletRequest servletRequest) {
        requireClientCertificate(servletRequest);
        if (!properties.isEnabled()) throw new UnauthorizedOperationException("INTERNAL_IDENTITY_DISABLED", "Internal identity bridge is disabled.");
        var user = users.findByEmail(request.email().trim().toLowerCase())
                .filter(value -> value.status() == UserStatus.ACTIVE)
                .orElseThrow(InternalIdentityController::invalidCredentials);
        var participant = participants.findByUserId(user.id())
                .filter(value -> value.status() == ParticipantStatus.ACTIVE)
                .orElseThrow(InternalIdentityController::invalidCredentials);
        return new IdentityLookup(user.id(), user.email(), user.fullName(), participant.id(), user.globalRoles().stream().map(Enum::name).collect(Collectors.toSet()));
    }

    @PostMapping("/lookup-by-id")
    @ResponseStatus(HttpStatus.OK)
    public IdentityLookup lookupById(@Valid @RequestBody LookupById request, HttpServletRequest servletRequest) {
        requireClientCertificate(servletRequest);
        if (!properties.isEnabled()) throw new UnauthorizedOperationException("INTERNAL_IDENTITY_DISABLED", "Internal identity bridge is disabled.");
        var user = users.findById(request.userId()).filter(value -> value.status() == UserStatus.ACTIVE).orElseThrow(InternalIdentityController::invalidCredentials);
        var participant = participants.findByUserId(user.id()).filter(value -> value.status() == ParticipantStatus.ACTIVE).orElseThrow(InternalIdentityController::invalidCredentials);
        return new IdentityLookup(user.id(), user.email(), user.fullName(), participant.id(), user.globalRoles().stream().map(Enum::name).collect(Collectors.toSet()));
    }

    private void requireClientCertificate(HttpServletRequest request) {
        if (!properties.isMtlsRequired()) return;
        Object raw = request.getAttribute("jakarta.servlet.request.X509Certificate");
        if (!(raw instanceof X509Certificate[] certificates) || certificates.length == 0) throw new UnauthorizedOperationException("INTERNAL_MTLS_REQUIRED", "Client certificate is required.");
        String allowed = properties.getAllowedClientSubjectDn();
        if (allowed == null || allowed.isBlank() || !allowed.equals(certificates[0].getSubjectX500Principal().getName())) throw new UnauthorizedOperationException("INTERNAL_MTLS_CLIENT_REJECTED", "Client certificate is not authorized.");
    }

    private static UnauthorizedOperationException invalidCredentials() { return new UnauthorizedOperationException("INVALID_CREDENTIALS", "Invalid credentials."); }

    public record Credentials(@NotBlank @Email String email, @NotBlank String password) { }
    public record Lookup(@NotBlank @Email String email) { }
    public record LookupById(@jakarta.validation.constraints.NotNull Long userId) { }
    public record IdentityLookup(Long userId, String email, String fullName, Long participantId, java.util.Set<String> globalRoles) { }
}
