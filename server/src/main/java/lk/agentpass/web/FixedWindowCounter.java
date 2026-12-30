package lk.agentpass.web;

import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Counters in Redis that reset themselves: the first count starts a window, and the key expires when it ends. Used
 * for rate limits (failed logins, self-registrations, the tool calls of an agent).
 *
 * <p>Redis errors are NOT caught: a limit that cannot be counted must stop the request (fail closed), never let it
 * through unlimited.
 */
@Component
public class FixedWindowCounter {

    /**
     * Adds one and, only when the counter is new, starts its expiry. One atomic script, so a counter can never exist
     * without an expiry (which would block forever). Answers "count milliseconds-left".
     */
    private static final RedisScript<String> INCREMENT_WITH_EXPIRY = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then
                redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return count .. ' ' .. redis.call('PTTL', KEYS[1])
            """, String.class);

    /** Both at the same moment, so the time left is never that of another window. */
    private static final RedisScript<String> COUNT_AND_TIME_LEFT = RedisScript.of("""
            return (redis.call('GET', KEYS[1]) or '0') .. ' ' .. redis.call('PTTL', KEYS[1])
            """, String.class);

    /**
     * @param count    how often it was counted since the window started
     * @param timeLeft until the counter starts again at 0; zero when no window is running
     */
    public record Window(long count, Duration timeLeft) {
    }

    private final StringRedisTemplate redis;

    public FixedWindowCounter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Adds one to the counter and returns its new value. */
    public long increment(String key, Duration window) {
        return hit(key, window).count();
    }

    /** Adds one to the counter and says how long its window still runs. */
    public Window hit(String key, Duration window) {
        return parse(redis.execute(INCREMENT_WITH_EXPIRY, List.of(key),
                Long.toString(Math.max(1, window.toMillis()))));
    }

    /** The counter now, without adding to it. */
    public Window look(String key) {
        return parse(redis.execute(COUNT_AND_TIME_LEFT, List.of(key)));
    }

    private static Window parse(String answer) {
        String[] parts = answer.split(" ");
        // PTTL is negative when there is no such counter.
        return new Window(Long.parseLong(parts[0]), Duration.ofMillis(Math.max(0, Long.parseLong(parts[1]))));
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
