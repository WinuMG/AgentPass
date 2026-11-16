package lk.agentpass.authn;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.config.AgentPassProperties.LoginRateLimit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Counts failed logins in Redis and blocks guessing: per email (one account attacked) and per IP address (one
 * attacker trying many accounts).
 *
 * <p>Redis errors are NOT caught here. If Redis is down, login fails instead of silently running without limits:
 * an identity server must fail closed, never open.
 */
@Component
public class LoginRateLimiter {

    /**
     * Adds one to a counter and, only when the counter is new, starts its expiry. One atomic script, so a counter
     * can never exist without an expiry (which would block an account forever).
     */
    private static final RedisScript<Long> INCREMENT_WITH_EXPIRY = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then
                redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return count
            """, Long.class);

    private final StringRedisTemplate redis;
    private final LoginRateLimit limits;

    public LoginRateLimiter(StringRedisTemplate redis, AgentPassProperties properties) {
        this.redis = redis;
        this.limits = properties.loginRateLimit();
    }

    /** True when this email or this IP address has too many recent failures. */
    public boolean isBlocked(String normalizedEmail, String clientIp) {
        return count(emailKey(normalizedEmail)) >= limits.maxFailuresPerEmail()
                || count(ipKey(clientIp)) >= limits.maxFailuresPerIp();
    }

    /** Records one failed login for both the email and the IP address. */
    public void recordFailure(String normalizedEmail, String clientIp) {
        increment(emailKey(normalizedEmail));
        increment(ipKey(clientIp));
    }

    /**
     * True when this account has too many recent wrong TOTP codes. Counted per user, not per session: otherwise
     * someone who knows the password could start new logins forever and try all 1,000,000 codes.
     */
    public boolean isTotpBlocked(UUID userId) {
        return count(totpKey(userId)) >= limits.maxFailuresPerEmail();
    }

    public void recordTotpFailure(UUID userId) {
        increment(totpKey(userId));
    }

    public void clearTotp(UUID userId) {
        redis.delete(totpKey(userId));
    }

    private static String totpKey(UUID userId) {
        return "totp-fail:" + userId;
    }

    /** True when this IP address has too many recent failures (for logins without an email, such as passkeys). */
    public boolean isIpBlocked(String clientIp) {
        return count(ipKey(clientIp)) >= limits.maxFailuresPerIp();
    }

    /** Records one failed login for the IP address only. */
    public void recordIpFailure(String clientIp) {
        increment(ipKey(clientIp));
    }

    /**
     * Clears the email's counter after a successful login. The IP counter is kept on purpose: otherwise an
     * attacker could reset it by logging in to their own account between guesses at other accounts.
     */
    public void clearEmail(String normalizedEmail) {
        redis.delete(emailKey(normalizedEmail));
    }

    private void increment(String key) {
        redis.execute(INCREMENT_WITH_EXPIRY, List.of(key), Long.toString(limits.window().toMillis()));
    }

    private long count(String key) {
        String value = redis.opsForValue().get(key);
        return value == null ? 0 : Long.parseLong(value);
    }

    /** The email is hashed, so raw addresses never end up in Redis. */
    private static String emailKey(String normalizedEmail) {
        return "login-fail:email:" + sha256Hex(normalizedEmail);
    }

    private static String ipKey(String clientIp) {
        return "login-fail:ip:" + clientIp;
    }

    private static String sha256Hex(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
