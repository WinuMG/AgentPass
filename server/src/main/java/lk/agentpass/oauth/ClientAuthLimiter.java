package lk.agentpass.oauth;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.Map;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.audit.AuditService;
import lk.agentpass.web.FixedWindowCounter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Limits guessing of app secrets at the endpoints apps log in to ({@code /token}, {@code /introspect},
 * {@code /revoke}, {@code /bc-authorize}, {@code /audit/events}): after {@code agentpass.client-auth-max-failures}
 * (default {@value #DEFAULT_MAX_FAILURES}) failed client logins from one address within {@link #WINDOW}, every further
 * failed login from that address is answered 429. The right secret always works ({@link ClientAuthenticator}).
 *
 * <ul>
 *   <li>Per address only, never per app: a limit per {@code client_id} would let anyone lock a real API out by
 *       sending wrong secrets in its name.</li>
 *   <li>Only failures are counted (in Redis, shared by every server copy). A successful login costs nothing: the
 *       block itself is remembered in this copy's memory, by the copy that saw the count reach the limit (each copy
 *       learns of it at the next failure it sees itself, so another copy allows at most one more guess).</li>
 *   <li>The block is written to the audit log once, by the copy whose count reached the limit exactly.</li>
 * </ul>
 * Secrets are 256-bit random values, so guessing one is hopeless anyway and refusing right secrets would protect
 * nothing. What this adds is a clear signal: an audit row for the admin, and a 429 that tells a misconfigured app to
 * slow down.
 */
@Component
public class ClientAuthLimiter {

    static final int DEFAULT_MAX_FAILURES = 50;
    static final Duration WINDOW = Duration.ofMinutes(15);
    static final String KEY_PREFIX = "client-auth-fail:ip:";

    private static final Logger LOG = LoggerFactory.getLogger(ClientAuthLimiter.class);

    private final FixedWindowCounter counters;
    private final AuditService audit;
    private final int maxFailures;
    private final Cache<String, Boolean> blocked = Caffeine.newBuilder()
            .maximumSize(100_000)
            .expireAfterWrite(WINDOW)
            .build();

    public ClientAuthLimiter(FixedWindowCounter counters, AuditService audit,
            @Value("${agentpass.client-auth-max-failures:" + DEFAULT_MAX_FAILURES + "}") int maxFailures) {
        this.counters = counters;
        this.audit = audit;
        this.maxFailures = maxFailures;
    }

    /** True while failed logins from this address get 429; answered from memory, no Redis call. */
    public boolean isBlocked(String ip) {
        return ip != null && blocked.getIfPresent(ip) != null;
    }

    /**
     * Counts one failed client login from {@code ip}. Redis errors are not caught: a failure that cannot be counted
     * fails the request (it was refused anyway).
     */
    public void recordFailure(String ip) {
        if (ip == null) {
            return;
        }
        long count = counters.increment(KEY_PREFIX + ip, WINDOW);
        if (count >= maxFailures) {
            blocked.put(ip, Boolean.TRUE);
            if (count == maxFailures) {
                LOG.warn("Too many failed client logins from one address; further ones get 429 for {}", WINDOW);
                audit.record(AuditEvent.of(AuditEventType.CLIENT_AUTH_RATE_LIMITED)
                        .withResult(AuditResult.BLOCKED)
                        .withIp(ip)
                        .withDetails(Map.of("failures", count)));
            }
        }
    }
}
