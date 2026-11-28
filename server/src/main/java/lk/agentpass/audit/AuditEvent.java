package lk.agentpass.audit;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One row for {@code audit_events}. Build it with {@link #of(AuditType)} and the {@code with...} methods.
 *
 * @param userId  the person who acted or was acted for (an admin, or the user who consented)
 * @param ip      the caller's address, or {@code null}
 * @param result  {@code success} or {@code failure}
 * @param details only the keys {@link AuditType} allows for this event
 */
public record AuditEvent(AuditType type, UUID userId, UUID agentId, String clientId, List<String> scopes, String ip,
        String result, Map<String, Object> details) {

    public static final String SUCCESS = "success";

    public AuditEvent {
        scopes = scopes == null ? null : List.copyOf(scopes);
        details = details == null ? Map.of() : Map.copyOf(details);
    }

    public static AuditEvent of(AuditType type) {
        return new AuditEvent(type, null, null, null, null, null, SUCCESS, Map.of());
    }

    public AuditEvent withUser(UUID user) {
        return new AuditEvent(type, user, agentId, clientId, scopes, ip, result, details);
    }

    public AuditEvent withAgent(UUID agent, String client) {
        return new AuditEvent(type, userId, agent, client, scopes, ip, result, details);
    }

    public AuditEvent withScopes(List<String> list) {
        return new AuditEvent(type, userId, agentId, clientId, list, ip, result, details);
    }

    public AuditEvent withIp(String address) {
        return new AuditEvent(type, userId, agentId, clientId, scopes, address, result, details);
    }

    public AuditEvent withDetails(Map<String, Object> map) {
        return new AuditEvent(type, userId, agentId, clientId, scopes, ip, result, map);
    }
}
