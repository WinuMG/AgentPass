package lk.agentpass.keys;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.keys.KeyService.KeyInfo;
import lk.agentpass.keys.KeyService.Promoted;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Key rotation (FR-17): when each step of {@link KeyService} may run, who asked for it, and the audit log.
 *
 * <p>Used by the admin API ({@code adminId} set) and by the daily {@link KeyRotationJob} ({@code adminId}
 * {@code null}). After every step this instance's caches are brought up to date at once; other instances follow
 * within a minute.
 */
@Service
public class KeyRotationService {

    private static final Logger LOG = LoggerFactory.getLogger(KeyRotationService.class);

    private final KeyService keys;
    private final PublicKeySource publicKeys;
    private final AuditService audit;
    private final Clock clock;
    private final KeyRotationSettings settings;
    private final Duration longestTokenLifetime;

    public KeyRotationService(KeyService keys, PublicKeySource publicKeys, AuditService audit, Clock clock,
            KeyRotationSettings settings, AgentPassProperties properties,
            @Value("${agentpass.delegated-token-ttl:15m}") Duration delegatedTokenTtl) {
        this.keys = keys;
        this.publicKeys = publicKeys;
        this.audit = audit;
        this.clock = clock;
        this.settings = settings;
        // Every token AgentPass signs lives at most this long (CIBA single-use tokens are shorter still).
        this.longestTokenLifetime = Stream.of(properties.accessTokenTtl(), properties.idTokenTtl(), delegatedTokenTtl)
                .max(Duration::compareTo).orElseThrow();
    }

    public List<KeyInfo> list() {
        return keys.list();
    }

    /** Step 1: a next key, published at once. */
    public KeyInfo rotate(UUID adminId) {
        KeyInfo created = keys.createNext();
        publicKeys.invalidate();
        record(AuditEventType.KEY_CREATED, adminId, Map.of("kid", created.kid()));
        return created;
    }

    /**
     * Step 2: the next key starts signing.
     *
     * @param force promote even if the next key was published only moments ago, for a leaked active key. APIs that
     *              have not downloaded the new key yet refuse its tokens until they do (at most 5 minutes).
     */
    public Promoted promote(UUID adminId, boolean force) {
        return promote(adminId, force ? Duration.ZERO : settings.minPublishTime(), force);
    }

    /** Step 3: deletes every retired key whose tokens have all expired. */
    public List<String> cleanup(UUID adminId) {
        List<String> deleted = keys.deleteRetiredBefore(cleanupCutoff());
        if (!deleted.isEmpty()) {
            publicKeys.invalidate();
        }
        deleted.forEach(kid -> record(AuditEventType.KEY_DELETED, adminId, Map.of("kid", kid, "reason", "expired")));
        return deleted;
    }

    /**
     * Deletes one retired key now, before its tokens have expired (a leaked key): they stop checking out here at
     * once, and at the APIs once their cached copy of {@code /jwks.json} expires.
     *
     * @return {@code false} if there is no key with this kid
     */
    public boolean deleteRetired(UUID adminId, String kid) {
        if (!keys.deleteRetired(kid)) {
            return false;
        }
        publicKeys.invalidate();
        record(AuditEventType.KEY_DELETED, adminId, Map.of("kid", kid, "reason", "manual"));
        return true;
    }

    /**
     * The daily job: publish a next key when the active one is old, promote a next key that has been published long
     * enough, and delete retired keys nobody needs. Publishing and promoting never happen in the same run, so a new
     * key is always published for at least {@link KeyRotationSettings#nextKeyMinAge()} first.
     */
    public void runSchedule() {
        Instant now = clock.instant();
        List<KeyInfo> all = keys.list();
        Optional<KeyInfo> next = withStatus(all, SigningKey.STATUS_NEXT);
        Optional<KeyInfo> active = withStatus(all, SigningKey.STATUS_ACTIVE);
        try {
            if (next.isPresent()) {
                if (!next.get().createdAt().plus(settings.nextKeyMinAge()).isAfter(now)) {
                    promote(null, settings.nextKeyMinAge(), false);
                }
            } else if (active.isPresent()
                    && !signingSince(active.get()).plus(settings.rotationPeriod()).isAfter(now)) {
                rotate(null);
            }
        } catch (KeyRotationException e) {
            // Another instance ran the same step a moment ago: nothing left to do.
            LOG.info("Key rotation step skipped: {}", e.getMessage());
        }
        cleanup(null);
    }

    /** Keys retired before this have signed nothing that is still valid. */
    Instant cleanupCutoff() {
        return clock.instant().minus(longestTokenLifetime).minus(settings.retiredKeyMargin());
    }

    private Promoted promote(UUID adminId, Duration minPublished, boolean forced) {
        Promoted promoted = keys.promote(minPublished);
        // Committed: sign with the new key from now on.
        keys.refreshActive();
        publicKeys.invalidate();
        Map<String, Object> details = new HashMap<>();
        details.put("kid", promoted.activeKid());
        details.put("forced", forced);
        if (promoted.retiredKid() != null) {
            details.put("retired_kid", promoted.retiredKid());
        }
        record(AuditEventType.KEY_PROMOTED, adminId, details);
        return promoted;
    }

    private void record(AuditEventType type, UUID adminId, Map<String, Object> details) {
        Map<String, Object> all = new HashMap<>(details);
        all.put("by", adminId == null ? "scheduler" : "admin");
        AuditEvent event = AuditEvent.of(type);
        if (adminId != null) {
            all.put("admin_id", adminId.toString());
            event = event.withUser(adminId);
        }
        audit.record(event.withDetails(all));
    }

    private static Instant signingSince(KeyInfo key) {
        return key.activatedAt() != null ? key.activatedAt() : key.createdAt();
    }

    private static Optional<KeyInfo> withStatus(List<KeyInfo> all, String status) {
        return all.stream().filter(key -> key.status().equals(status)).findFirst();
    }
}
