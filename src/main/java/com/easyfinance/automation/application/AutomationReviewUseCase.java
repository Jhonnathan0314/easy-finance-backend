package com.easyfinance.automation.application;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.automation.AutomationProperties;
import com.easyfinance.automation.application.McpReviewPort.Resolution;
import com.easyfinance.automation.application.McpReviewPort.Snapshot;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Gestión, desde Easy Finance, de los movimientos que el MCP dejó pendientes. Solo administradores activos de la cuenta; la cola, las reglas, los límites y
 * la escritura siguen siendo del MCP. La aclaración no se reintenta nunca.
 */
@Service
public class AutomationReviewUseCase {

    public enum Action { REGISTER, DISMISS }

    public record ResolveCommand(Action action, String description, String category, boolean remember) {
    }

    public record PendingResponse(String status, boolean writeAuthorized, boolean halted, int pendingCount, List<McpReviewPort.Item> items) {
    }

    public record ResolveResponse(String outcome, String reason) {
    }

    private static final int MAX_DESCRIPTION = 200;
    private static final int MAX_CATEGORY = 120;

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService authorization;
    private final AutomationProperties properties;
    private final McpReviewPort mcp;
    private final AuditEventPort audit;
    private final TransactionTemplate transaction;

    public AutomationReviewUseCase(CurrentUserProvider currentUserProvider, AccountAuthorizationService authorization, AutomationProperties properties,
                                   McpReviewPort mcp, AuditEventPort audit, TransactionTemplate transaction) {
        this.currentUserProvider = currentUserProvider;
        this.authorization = authorization;
        this.properties = properties;
        this.mcp = mcp;
        this.audit = audit;
        this.transaction = transaction;
    }

    public PendingResponse pending(long accountId) {
        requireAdmin(accountId);
        Snapshot snapshot = properties.configured() ? mcp.fetch(accountId) : Snapshot.of(Snapshot.Status.DISABLED);
        boolean active = snapshot.status() == Snapshot.Status.ACTIVE;
        List<McpReviewPort.Item> items = active ? snapshot.items() : List.of();
        return new PendingResponse(snapshot.status().name(), active && snapshot.writeAuthorized(), active && snapshot.halted(), items.size(), items);
    }

    public ResolveResponse resolve(long accountId, String messageId, ResolveCommand command) {
        CurrentUser user = requireAdmin(accountId);
        if (messageId == null || messageId.isBlank() || messageId.length() > 128 || command == null || command.action() == null) {
            throw new BusinessRuleViolationException("AUTOMATION_RESOLUTION_REJECTED", "Invalid resolution request.");
        }
        String description = command.description() == null ? "" : command.description().trim();
        String category = command.category() == null ? "" : command.category().trim();
        if (command.action() == Action.REGISTER && (description.isEmpty() || category.isEmpty()
                || description.length() > MAX_DESCRIPTION || category.length() > MAX_CATEGORY)) {
            throw new BusinessRuleViolationException("AUTOMATION_RESOLUTION_REJECTED", "Description and category are required.");
        }
        if (!properties.configured()) {
            throw new ConflictException("AUTOMATION_UNAVAILABLE", "Automation is not available.");
        }
        Resolution result = mcp.resolve(accountId, messageId, command.action().name().toLowerCase(), description, category, command.remember(), "user:" + user.userId());
        ResolveResponse response = switch (result.kind()) {
            case NOT_FOUND -> throw new NotFoundException("AUTOMATION_PENDING_NOT_FOUND", "The movement is no longer pending.");
            case IN_PROGRESS -> throw new ConflictException("AUTOMATION_RESOLUTION_IN_PROGRESS", "The movement is already being resolved.");
            case REJECTED -> throw new BusinessRuleViolationException("AUTOMATION_RESOLUTION_REJECTED", "Resolution rejected: " + result.reason());
            case UNAVAILABLE -> throw new ConflictException("AUTOMATION_UNAVAILABLE", "Automation is not available.");
            case UNCERTAIN -> new ResolveResponse("UNCERTAIN", result.reason());
            case DONE -> new ResolveResponse(outcome(result.state()), blankToNull(result.reason()));
        };
        recordAudit(accountId, user, messageId, command, response);
        return response;
    }

    /** Estado del libro del MCP → resultado para la interfaz. Lo no reconocido o no verificado nunca se presenta como éxito. */
    static String outcome(String state) {
        return switch (state == null ? "" : state) {
            case "REGISTERED" -> "REGISTERED";
            case "DISMISSED" -> "DISMISSED";
            case "QUEUED" -> "STILL_PENDING";
            case "WOULD_REGISTER", "HELD" -> "NOT_REGISTERED";
            case "DUPLICATE" -> "DUPLICATE";
            case "FAILED" -> "FAILED";
            default -> "UNCERTAIN";
        };
    }

    private void recordAudit(long accountId, CurrentUser user, String messageId, ResolveCommand command, ResolveResponse response) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("messageId", messageId);
        metadata.put("action", command.action().name());
        metadata.put("remember", command.remember());
        metadata.put("outcome", response.outcome());
        if (response.reason() != null) {
            metadata.put("reason", response.reason());
        }
        transaction.executeWithoutResult(status -> audit.record(new AuditEvent("AUTOMATION_PENDING_RESOLVED", "AUTOMATION_PENDING", null, accountId,
                user.userId(), user.participantId(), metadata, null, null)));
    }

    private CurrentUser requireAdmin(long accountId) {
        CurrentUser user = currentUserProvider.currentUser().filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
        authorization.requireActiveAdminForActiveAccount(accountId, user.participantId());
        return user;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
