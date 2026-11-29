package lk.agentpass.oauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Single-use tokens that have been used (FR-13): a CIBA token for one approved payment says
 * {@code "single_use": true}, and the first {@code /introspect} of it marks its {@code jti} here. Every later
 * introspection then answers "inactive", so the API can do the action only once.
 *
 * <p>One atomic {@code SET NX} decides, so two APIs asking at the same moment can never both hear "active". The
 * mark lives until the token would have expired anyway. Redis errors are not caught: if the mark cannot be written,
 * the introspection fails rather than calling the token active twice.
 */
@Component
public class UsedTokens {

    static final String KEY_PREFIX = "used-jti:";

    private final StringRedisTemplate redis;
    private final Clock clock;

    public UsedTokens(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /** @return true the first time for this token id, false every time after (or when it has expired) */
    public boolean useOnce(String jti, Instant expiresAt) {
        Duration ttl = Duration.between(clock.instant(), expiresAt)
                .plusSeconds(AccessTokenVerifier.MAX_CLOCK_SKEW_SECONDS);
        if (ttl.isNegative() || ttl.isZero()) {
            return false;
        }
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(KEY_PREFIX + jti, "1", ttl));
    }
}
