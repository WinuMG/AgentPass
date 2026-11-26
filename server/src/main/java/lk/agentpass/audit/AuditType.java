package lk.agentpass.audit;

import java.util.Set;

/**
 * The events written to {@code audit_events}, each with the only {@code details} keys it may carry. A fixed list,
 * so a secret, token or request body can never end up in the log by accident.
 */
public enum AuditType {

    AGENT_REGISTERED("agent.registered", Set.of("name", "risky_scopes", "expires_at")),
    AGENT_SUSPENDED("agent.suspended", Set.of()),
    AGENT_ACTIVATED("agent.activated", Set.of()),
    AGENT_SECRET_ROTATED("agent.secret_rotated", Set.of()),
    AGENT_DELETED("agent.deleted", Set.of("name")),
    CONSENT_GRANTED("consent.granted", Set.of("duration", "expires_at")),
    CONSENT_DENIED("consent.denied", Set.of()),
    CONSENT_REVOKED("consent.revoked", Set.of("consent_id", "revoked_by", "admin_id")),
    TOKEN_EXCHANGED("token.exchanged", Set.of("consent_id", "resource", "expires_at"));

    private final String eventType;
    private final Set<String> detailKeys;

    AuditType(String eventType, Set<String> detailKeys) {
        this.eventType = eventType;
        this.detailKeys = detailKeys;
    }

    /** The value in {@code audit_events.event_type}. */
    public String eventType() {
        return eventType;
    }

    Set<String> detailKeys() {
        return detailKeys;
    }
}
