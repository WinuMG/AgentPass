package lk.agentpass.audit;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One row for {@code audit_events}. Build it with {@link #of(AuditEventType)} and the {@code with...} methods.
 *
 * @param userId  the person who acted or was acted for (the user who logged in or consented, the account an admin
 *                changed, or the admin for agent and client changes)
 * @param ip      the caller's address; {@code null} means "take it from the current request"
 * @param result  how it ended; success unless set
 * @param details only the keys {@link AuditEventType} allows for this event
 */
public record AuditEvent(AuditEventType type, UUID userId, UUID agentId, String clientId, List<String> scopes,
        String ip, AuditResult result, Map<String, Object> details) {

    public AuditEvent {
        scopes = scopes == null ? null : List.copyOf(scopes);
        details = details == null ? Map.of() : Map.copyOf(details);
        result = result == null ? AuditResult.SUCCESS : result;
    }

    public static AuditEvent of(AuditEventType type) {
        return new AuditEvent(type, null, null, null, null, null, AuditResult.SUCCESS, Map.of());
    }

    public AuditEvent withUser(UUID user) {
        return new AuditEvent(type, user, agentId, clientId, scopes, ip, result, details);
    }

    public AuditEvent withAgent(UUID agent, String client) {
        return new AuditEvent(type, userId, agent, client, scopes, ip, result, details);
    }

    public AuditEvent withClient(String client) {
        return new AuditEvent(type, userId, agentId, client, scopes, ip, result, details);
    }

    public AuditEvent withScopes(List<String> list) {
        return new AuditEvent(type, userId, agentId, clientId, list, ip, result, details);
    }

    public AuditEvent withIp(String address) {
        return new AuditEvent(type, userId, agentId, clientId, scopes, address, result, details);
    }

    public AuditEvent withResult(AuditResult outcome) {
        return new AuditEvent(type, userId, agentId, clientId, scopes, ip, outcome, details);
    }

    public AuditEvent withDetails(Map<String, Object> map) {
        return new AuditEvent(type, userId, agentId, clientId, scopes, ip, result, map);
    }
}
