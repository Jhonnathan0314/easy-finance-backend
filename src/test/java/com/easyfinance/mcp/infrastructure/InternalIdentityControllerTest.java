package com.easyfinance.mcp.infrastructure;

import com.easyfinance.identity.application.port.out.ParticipantRepositoryPort;
import com.easyfinance.identity.application.port.out.PasswordHasherPort;
import com.easyfinance.identity.application.port.out.UserRepositoryPort;
import com.easyfinance.identity.domain.model.GlobalRoleName;
import com.easyfinance.identity.domain.model.Participant;
import com.easyfinance.identity.domain.model.ParticipantStatus;
import com.easyfinance.identity.domain.model.User;
import com.easyfinance.identity.domain.model.UserStatus;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InternalIdentityControllerTest {
    @Test
    void validatesExistingCredentialsWithoutReturningPasswordMaterial() {
        var properties = new InternalIdentityProperties(); properties.setEnabled(true); properties.setMtlsRequired(false);
        var users = mock(UserRepositoryPort.class); var participants = mock(ParticipantRepositoryPort.class); var passwords = mock(PasswordHasherPort.class);
        when(users.findByEmail("user@example.com")).thenReturn(Optional.of(User.restore(7L, "user@example.com", "bcrypt", "User", UserStatus.ACTIVE, Set.of(GlobalRoleName.USER))));
        when(passwords.matches("secret1", "bcrypt")).thenReturn(true);
        when(participants.findByUserId(7L)).thenReturn(Optional.of(Participant.restore(70L, 7L, "User", ParticipantStatus.ACTIVE)));
        var result = new InternalIdentityController(properties, users, participants, passwords)
                .validate(new InternalIdentityController.Credentials("user@example.com", "secret1"), mock(HttpServletRequest.class));
        assertEquals(7L, result.userId());
        assertEquals(70L, result.participantId());
        assertFalse(result.toString().contains("bcrypt"));
    }

    @Test
    void refusesWithoutClientCertificateWhenEnabled() {
        var properties = new InternalIdentityProperties(); properties.setEnabled(true); properties.setMtlsRequired(true); properties.setAllowedClientSubjectDn("CN=keycloak");
        var controller = new InternalIdentityController(properties, mock(UserRepositoryPort.class), mock(ParticipantRepositoryPort.class), mock(PasswordHasherPort.class));
        assertThrows(UnauthorizedOperationException.class, () -> controller.validate(new InternalIdentityController.Credentials("user@example.com", "secret1"), mock(HttpServletRequest.class)));
    }

    @Test
    void lookupUsesTheSameCanonicalIdentityWithoutPasswordValidation() {
        var properties = new InternalIdentityProperties(); properties.setEnabled(true); properties.setMtlsRequired(false);
        var users = mock(UserRepositoryPort.class); var participants = mock(ParticipantRepositoryPort.class); var passwords = mock(PasswordHasherPort.class);
        when(users.findByEmail("user@example.com")).thenReturn(Optional.of(User.restore(7L, "user@example.com", "bcrypt", "User", UserStatus.ACTIVE, Set.of(GlobalRoleName.USER))));
        when(participants.findByUserId(7L)).thenReturn(Optional.of(Participant.restore(70L, 7L, "User", ParticipantStatus.ACTIVE)));
        var controller = new InternalIdentityController(properties, users, participants, passwords);
        var result = controller.lookup(new InternalIdentityController.Lookup("user@example.com"), mock(HttpServletRequest.class));
        assertEquals(7L, result.userId());
        verifyNoInteractions(passwords);
    }
}
