package lk.agentpass.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * "Use this once" across every server copy: the first {@link #claim} of a name wins, every later one loses, until
 * the claim expires. One atomic Redis {@code SET NX}, so two requests at the same moment, on the same server or on
 * two, can never both win.
 *
 * <p>Browser sessions live in Redis and every request works on its own copy of the session, so a lock on the session
 * object (as {@code WebUtils.getSessionMutex} gives) no longer stops two requests of one browser from using the same
 * thing twice. Whatever must happen once per session value (a passkey confirmation approving one payment, a sign-in
 * request answered once) is claimed here instead.
 *
 * <p>Redis errors are not caught: if the claim cannot be recorded, the request fails rather than letting the thing be
 * used twice.
 */
@Component
public class OneTimeClaims {

    static final String KEY_PREFIX = "claim:";

    private final StringRedisTemplate redis;

    public OneTimeClaims(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * @param name what is being used, e.g. {@code "consent-request:" + id}; only its hash is stored
     * @param ttl  how long the claim is remembered: at least as long as the thing could still be used
     * @return true for the first claim of this name, false while an earlier claim is remembered
     */
    public boolean claim(String name, Duration ttl) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key(name), "1", ttl));
    }

    /** Gives a claim back, for when the use it was made for failed and may be tried again. */
    public void release(String name) {
        redis.delete(key(name));
    }

    /** Names may hold session ids, so only a hash goes into Redis. */
    static String key(String name) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(name.getBytes(StandardCharsets.UTF_8));
            return KEY_PREFIX + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
