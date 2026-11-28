package lk.agentpass.consents;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * "Is this consent still in force?" for every token that carries one ({@code cid}), asked on each use so a revoked
 * consent stops its tokens at once, not when they expire (FR-11).
 *
 * <p>The database decides; Redis only saves trips to it:
 * <ol>
 *   <li>{@code revoked-consent:<id>} present: closed. Written right after a revocation commits, and kept until the
 *       consent would have ended anyway. It always wins over the next key.</li>
 *   <li>{@code consent-ok:<id>} present: open. A short-lived memo of a database answer.</li>
 *   <li>Otherwise the database: not revoked and not expired. An open answer is memoised for {@link #OPEN_MEMO}.</li>
 * </ol>
 * If Redis fails, the database answers. If Redis loses its data, the next check costs one query; a revoked consent
 * never comes back to life.
 */
@Component
public class ConsentRevocations {

    static final String REVOKED_PREFIX = "revoked-consent:";
    static final String OPEN_PREFIX = "consent-ok:";
    static final Duration OPEN_MEMO = Duration.ofSeconds(30);
    /** Tokens may be accepted a little after exp (clock skew), so the mark outlives the consent by that much. */
    private static final Duration SKEW = Duration.ofSeconds(60);

    private static final Logger LOG = LoggerFactory.getLogger(ConsentRevocations.class);

    private final ConsentRepository consents;
    private final StringRedisTemplate redis;
    private final Clock clock;

    public ConsentRevocations(ConsentRepository consents, StringRedisTemplate redis, Clock clock) {
        this.consents = consents;
        this.redis = redis;
        this.clock = clock;
    }

    public boolean isOpen(UUID consentId) {
        try {
            if (Boolean.TRUE.equals(redis.hasKey(REVOKED_PREFIX + consentId))) {
                return false;
            }
            if (Boolean.TRUE.equals(redis.hasKey(OPEN_PREFIX + consentId))) {
                return true;
            }
        } catch (DataAccessException e) {
            LOG.warn("Redis unavailable for the consent check; asking the database ({})", e.getClass().getSimpleName());
            return openInDatabase(consentId);
        }
        boolean open = openInDatabase(consentId);
        if (open) {
            try {
                redis.opsForValue().set(OPEN_PREFIX + consentId, "1", OPEN_MEMO);
            } catch (DataAccessException e) {
                LOG.warn("Could not memoise an open consent ({})", e.getClass().getSimpleName());
            }
        }
        return open;
    }

    /**
     * Marks these consents closed once the current transaction commits (at once when there is none), so no token
     * carrying them is accepted any more.
     *
     * @param closed consent id → when it would have ended
     */
    public void closeAfterCommit(Map<UUID, Instant> closed) {
        if (closed.isEmpty()) {
            return;
        }
        Map<UUID, Instant> copy = Map.copyOf(closed);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    markClosed(copy);
                }
            });
        } else {
            markClosed(copy);
        }
    }

    private void markClosed(Map<UUID, Instant> closed) {
        Instant now = clock.instant();
        closed.forEach((id, endsAt) -> {
            Duration ttl = Duration.between(now, endsAt).plus(SKEW);
            try {
                redis.opsForValue().set(REVOKED_PREFIX + id, "1", ttl.isNegative() || ttl.isZero() ? SKEW : ttl);
                redis.delete(OPEN_PREFIX + id);
            } catch (DataAccessException e) {
                // The database already says revoked; only the memo of an open answer may live on, for at most
                // OPEN_MEMO.
                LOG.warn("Could not mark consent {} closed in Redis ({})", id, e.getClass().getSimpleName());
            }
        });
    }

    private boolean openInDatabase(UUID consentId) {
        Instant now = clock.instant();
        return consents.findById(consentId)
                .filter(consent -> consent.getRevokedAt() == null && consent.getExpiresAt().isAfter(now))
                .isPresent();
    }
}
