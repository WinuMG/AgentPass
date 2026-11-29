package lk.agentpass.web;

import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Counters in Redis that reset themselves: the first count starts a window, and the key expires when it ends. Used
 * for rate limits (failed logins, self-registrations).
 *
 * <p>Redis errors are NOT caught: a limit that cannot be counted must stop the request (fail closed), never let it
 * through unlimited.
 */
@Component
public class FixedWindowCounter {

    /**
     * Adds one and, only when the counter is new, starts its expiry. One atomic script, so a counter can never exist
     * without an expiry (which would block forever).
     */
    private static final RedisScript<Long> INCREMENT_WITH_EXPIRY = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then
                redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return count
            """, Long.class);

    private final StringRedisTemplate redis;

    public FixedWindowCounter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Adds one to the counter and returns its new value. */
    public long increment(String key, Duration window) {
        Long count = redis.execute(INCREMENT_WITH_EXPIRY, List.of(key), Long.toString(window.toMillis()));
        return count == null ? 0 : count;
    }

    /** The counter's value now, 0 when it does not exist (or its window ended). */
    public long count(String key) {
        String value = redis.opsForValue().get(key);
        return value == null ? 0 : Long.parseLong(value);
    }

    public void clear(String key) {
        redis.delete(key);
    }
}
