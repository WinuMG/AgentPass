package lk.agentpass.keys;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Component;

/**
 * AgentPass's own public keys for checking token signatures, read from {@link KeyService} (never over HTTP).
 *
 * <p>Kept in memory, and read again:
 * <ul>
 *   <li>when a token names an unknown {@code kid} (a key another instance has just published), at most once per
 *       {@link #MIN_REFRESH_INTERVAL}, so a stream of tokens with made-up kids cannot turn into a stream of database
 *       queries;</li>
 *   <li>after {@link #MAX_AGE}, so a retired key deleted on another instance stops being trusted here too;</li>
 *   <li>at once after a rotation step on this instance ({@link #invalidate()}).</li>
 * </ul>
 */
@Component
public class PublicKeySource implements JWKSource<SecurityContext> {

    static final Duration MIN_REFRESH_INTERVAL = Duration.ofSeconds(5);
    static final Duration MAX_AGE = Duration.ofMinutes(1);

    private final KeyService keyService;
    private final Clock clock;
    private volatile JWKSet keys;
    private volatile Instant loadedAt = Instant.MIN;
    private final ReentrantLock lock = new ReentrantLock();

    public PublicKeySource(KeyService keyService, Clock clock) {
        this.keyService = keyService;
        this.clock = clock;
    }

    @Override
    public List<JWK> get(JWKSelector selector, SecurityContext context) {
        List<JWK> found = selector.select(current());
        if (found.isEmpty()) {
            found = selector.select(load(true));
        }
        return found;
    }

    /**
     * The published keys as loaded now: what {@code /jwks.json} serves (Day 53: it no longer reads the database for
     * every download). At most {@link #MAX_AGE} old, and fresh at once after a rotation step on this server.
     */
    public JWKSet current() {
        JWKSet current = keys;
        if (current == null) {
            return load(false);
        }
        if (clock.instant().isAfter(loadedAt.plus(MAX_AGE))) {
            // Old enough to read again. One thread does it; the others keep using the keys they have meanwhile
            // instead of all queueing behind one database read.
            if (lock.tryLock()) {
                try {
                    return reloadIfDue(false);
                } finally {
                    lock.unlock();
                }
            }
        }
        return current;
    }

    /** Forgets the loaded keys; the next check reads them again. */
    public void invalidate() {
        keys = null;
    }

    /**
     * @param unknownKid reload unless the last load was very recent; otherwise reload only when nothing is loaded or
     *                   the keys are older than {@link #MAX_AGE} (another thread may have just done it)
     */
    private JWKSet load(boolean unknownKid) {
        // A lock, not synchronized: a virtual thread blocked on a monitor pins its carrier thread (Java 21), and this
        // waits for the database. With every carrier pinned, the request holding the lock could not finish.
        lock.lock();
        try {
            return reloadIfDue(unknownKid);
        } finally {
            lock.unlock();
        }
    }

    /** Must hold {@link #lock}. */
    private JWKSet reloadIfDue(boolean unknownKid) {
        Instant now = clock.instant();
        JWKSet current = keys;
        if (current != null && (unknownKid
                ? now.isBefore(loadedAt.plus(MIN_REFRESH_INTERVAL))
                : !now.isAfter(loadedAt.plus(MAX_AGE)))) {
            return current;
        }
        current = keyService.publicJwks();
        keys = current;
        loadedAt = now;
        return current;
    }
}
