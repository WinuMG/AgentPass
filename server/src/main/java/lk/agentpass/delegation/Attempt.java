package lk.agentpass.delegation;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.agents.Agent;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.oauth.ScopeDescriptions;

/**
 * An agent's request to act for a user (Token Exchange or CIBA), as far as it has been checked: what is known by then
 * is what a refusal writes to the audit log.
 *
 * @param agent     {@code null} until the client is known to be an agent
 * @param userId    {@code null} until the user is known
 * @param requested the scopes as the caller sent them
 * @param resource  {@code null} until it is known to be one of the agent's APIs
 */
public record Attempt(Agent agent, String clientId, UUID userId, Set<String> requested, String resource, String ip) {

    public static Attempt by(String clientId, Set<String> requested, String ip) {
        return new Attempt(null, clientId, null, requested, null, ip);
    }

    public Attempt forAgent(Agent found) {
        return new Attempt(found, clientId, userId, requested, resource, ip);
    }

    public Attempt forUser(UUID user) {
        return new Attempt(agent, clientId, user, requested, resource, ip);
    }

    public Attempt forResource(String api) {
        return new Attempt(agent, clientId, userId, requested, api, ip);
    }

    /**
     * The audit row of a refusal. The caller's own text and tokens never go into the log: only fixed words, scopes
     * AgentPass knows, and an API the agent may use.
     *
     * @param error  the OAuth error the agent is told
     * @param reason the exact reason, for the admin
     */
    public AuditEvent refused(AuditEventType type, AuditResult result, String error, String reason) {
        Map<String, Object> details = new HashMap<>();
        details.put("error", error);
        details.put("reason", reason);
        if (resource != null) {
            details.put("resource", resource);
        }
        return AuditEvent.of(type)
                .withResult(result)
                .withUser(userId)
                .withAgent(agent == null ? null : agent.getId(), clientId)
                .withScopes(requested.stream().filter(ScopeDescriptions.supported()::contains).toList())
                .withIp(ip)
                .withDetails(details);
    }
}
