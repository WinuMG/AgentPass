package lk.agentpass.consents;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import lk.agentpass.agents.Agent;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What a user lets an agent do for them (FR-11). The admin decides what an agent could ever do; each user decides
 * what it may do for them, and for how long.
 */
@Service
public class AgentConsentService {

    private final ConsentRepository consents;
    private final ConsentRevocations revocations;
    private final AuditService audit;
    private final Clock clock;

    public AgentConsentService(ConsentRepository consents, ConsentRevocations revocations, AuditService audit,
            Clock clock) {
        this.consents = consents;
        this.revocations = revocations;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * The scopes a user may be asked to allow: the requested ones the agent is allowed, without its risky ones (each
     * risky action is approved on its own, never in advance). Kept in the order asked.
     */
    public static List<String> offer(Agent agent, Collection<String> requested) {
        return requested.stream()
                .filter(agent.getAllowedScopes()::contains)
                .filter(scope -> !agent.getRiskyScopes().contains(scope))
                .toList();
    }

    /** The consent in force now, if any. */
    @Transactional(readOnly = true)
    public Optional<Consent> active(UUID userId, UUID agentId) {
        return consents.findActive(userId, agentId, clock.instant());
    }

    /**
     * Saves the user's "Allow": the open consent (if any) is closed and this one replaces it. It ends after
     * {@code duration}, and never after the agent's own end date. Saved with its audit row.
     *
     * @throws IllegalArgumentException when {@code scopes} holds a risky or unknown scope for this agent
     * @throws org.springframework.dao.DataIntegrityViolationException when another consent for the same user and
     *         agent was saved at the same moment (the V8 unique index)
     */
    @Transactional
    public Consent grant(UUID userId, Agent agent, List<String> scopes, ConsentDuration duration, String ip) {
        if (scopes.isEmpty() || !offer(agent, scopes).equals(scopes)) {
            throw new IllegalArgumentException("Scopes the agent may not be given in advance");
        }
        Instant now = clock.instant();
        Instant wanted = now.plus(duration.length());
        Instant expiresAt = wanted.isAfter(agent.getExpiresAt()) ? agent.getExpiresAt() : wanted;
        // The consent it replaces stops its tokens at once, like a revocation.
        revocations.closeAfterCommit(consents.findOpen(userId, agent.getId()).stream()
                .collect(Collectors.toMap(Consent::getId, Consent::getExpiresAt)));
        consents.revokeOpen(userId, agent.getId(), now);
        Consent consent = consents.saveAndFlush(new Consent(userId, agent.getId(), scopes, expiresAt, now));
        audit.record(AuditEvent.of(AuditEventType.CONSENT_GRANTED)
                .withUser(userId)
                .withAgent(agent.getId(), agent.getClientId())
                .withScopes(scopes)
                .withIp(ip)
                .withDetails(Map.of("duration", duration.value(), "expires_at", expiresAt.toString())));
        return consent;
    }

    /** The user's "Deny", for the audit log; nothing else changes. */
    @Transactional
    public void denied(UUID userId, Agent agent, List<String> scopes, String ip) {
        audit.record(AuditEvent.of(AuditEventType.CONSENT_DENIED)
                .withUser(userId)
                .withAgent(agent.getId(), agent.getClientId())
                .withScopes(scopes)
                .withIp(ip));
    }
}
