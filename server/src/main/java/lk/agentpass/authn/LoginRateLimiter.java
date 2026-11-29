package lk.agentpass.authn;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.config.AgentPassProperties.LoginRateLimit;
import lk.agentpass.web.FixedWindowCounter;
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

    private final FixedWindowCounter counters;
    private final LoginRateLimit limits;

    public LoginRateLimiter(FixedWindowCounter counters, AgentPassProperties properties) {
        this.counters = counters;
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
        counters.clear(totpKey(userId));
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
        counters.clear(emailKey(normalizedEmail));
    }

    private void increment(String key) {
        counters.increment(key, limits.window());
    }

    private long count(String key) {
        return counters.count(key);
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
