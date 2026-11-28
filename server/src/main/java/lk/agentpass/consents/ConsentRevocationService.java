package lk.agentpass.consents;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.agents.AgentRepository;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.oauth.RefreshTokenRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ends an agent consent at once (FR-11): the user on the Connected agents page, or an admin in the console. In one
 * transaction the consent is revoked, that agent's refresh tokens for the user end, and the audit row is written;
 * right after the commit every token carrying the consent stops working ({@link ConsentRevocations}).
 */
@Service
public class ConsentRevocationService {

    private static final Logger LOG = LoggerFactory.getLogger(ConsentRevocationService.class);

    private final ConsentRepository consents;
    private final AgentRepository agents;
    private final RefreshTokenRepository refreshTokens;
    private final ConsentRevocations revocations;
    private final AuditService audit;
    private final Clock clock;

    public ConsentRevocationService(ConsentRepository consents, AgentRepository agents,
            RefreshTokenRepository refreshTokens, ConsentRevocations revocations, AuditService audit, Clock clock) {
        this.consents = consents;
        this.agents = agents;
        this.refreshTokens = refreshTokens;
        this.revocations = revocations;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * The user revokes one of their own consents.
     *
     * @return false when there is no such consent or it is someone else's (the same answer for both, so ids cannot
     *         be probed); true when it is revoked now or was already
     */
    @Transactional
    public boolean revokeByUser(UUID userId, UUID consentId, String ip) {
        Optional<Consent> found = consents.findById(consentId).filter(consent -> consent.getUserId().equals(userId));
        found.ifPresent(consent -> revoke(consent, "user", null, ip));
        return found.isPresent();
    }

    /** An admin revokes any consent; false when there is no such consent. */
    @Transactional
    public boolean revokeByAdmin(UUID adminId, UUID consentId, String ip) {
        Optional<Consent> found = consents.findById(consentId);
        found.ifPresent(consent -> revoke(consent, "admin", adminId, ip));
        return found.isPresent();
    }

    private void revoke(Consent consent, String by, UUID adminId, String ip) {
        if (consent.getRevokedAt() != null) {
            // Already ended: nothing changes, nothing is audited twice. Its tokens were stopped then.
            return;
        }
        Instant now = clock.instant();
        consent.revoke(now);
        String clientId = agents.findById(consent.getAgentId()).map(agent -> agent.getClientId()).orElse(null);
        if (clientId != null) {
            // Agents have no refresh grant today; ending them here keeps that true if it ever changes.
            refreshTokens.revokeAllForUserAndClient(consent.getUserId(), clientId, now);
        }
        Map<String, Object> details = new HashMap<>();
        details.put("consent_id", consent.getId().toString());
        details.put("revoked_by", by);
        if (adminId != null) {
            details.put("admin_id", adminId.toString());
        }
        audit.record(AuditEvent.of(AuditEventType.CONSENT_REVOKED)
                .withUser(consent.getUserId())
                .withAgent(consent.getAgentId(), clientId)
                .withScopes(consent.getScopes())
                .withIp(ip)
                .withDetails(details));
        revocations.closeAfterCommit(Map.of(consent.getId(), consent.getExpiresAt()));
        LOG.info("Consent {} revoked by {}", consent.getId(), by);
    }
}
