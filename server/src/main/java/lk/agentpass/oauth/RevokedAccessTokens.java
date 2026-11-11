package lk.agentpass.oauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * The deny-list of cancelled access tokens (FR-16): their {@code jti}, kept in Redis only until the token would
 * have expired anyway. A JWT cannot know by itself that it was cancelled; {@link AccessTokenVerifier} asks here.
 */
@Component
public class RevokedAccessTokens {

    static final String KEY_PREFIX = "revoked-jti:";

    private final StringRedisTemplate redis;
    private final Clock clock;

    public RevokedAccessTokens(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /** Cancels the token with this id; a token that has already expired needs nothing. */
    public void revoke(String jti, Instant expiresAt) {
        // The verifier allows a little clock skew after exp, so the entry must outlive the token by that much.
        Duration ttl = Duration.between(clock.instant(), expiresAt)
                .plusSeconds(AccessTokenVerifier.MAX_CLOCK_SKEW_SECONDS);
        if (ttl.isNegative() || ttl.isZero()) {
            return;
        }
        redis.opsForValue().set(KEY_PREFIX + jti, "1", ttl);
    }

    public boolean isRevoked(String jti) {
        return Boolean.TRUE.equals(redis.hasKey(KEY_PREFIX + jti));
    }
}
