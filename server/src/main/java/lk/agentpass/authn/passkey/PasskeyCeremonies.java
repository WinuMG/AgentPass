package lk.agentpass.authn.passkey;

import jakarta.servlet.http.HttpSession;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import lk.agentpass.config.AgentPassProperties;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Started passkey ceremonies (the challenge the device must sign), kept in Redis for a few minutes.
 *
 * <p>Only a random id is put in the browser session; the challenge stays on the server. Taking a ceremony deletes
 * it in the same step (GETDEL), so every challenge can be answered once, by the session that started it.
 */
@Component
public class PasskeyCeremonies {

    private static final int ID_BYTES = 32;

    private final SecureRandom random = new SecureRandom();
    private final StringRedisTemplate redis;
    private final Duration ttl;

    public PasskeyCeremonies(StringRedisTemplate redis, AgentPassProperties properties) {
        this.redis = redis;
        this.ttl = properties.webauthn().ceremonyTimeout();
    }

    /** Saves a ceremony and links it to the session under {@code sessionKey}. */
    public void start(HttpSession session, String sessionKey, String redisPrefix, String value) {
        byte[] bytes = new byte[ID_BYTES];
        random.nextBytes(bytes);
        String id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        redis.opsForValue().set(redisPrefix + id, value, ttl);
        session.setAttribute(sessionKey, id);
    }

    /** The session's ceremony, removed so it cannot be used again; empty when none, expired or already used. */
    public Optional<String> take(HttpSession session, String sessionKey, String redisPrefix) {
        if (session == null || !(session.getAttribute(sessionKey) instanceof String id)) {
            return Optional.empty();
        }
        session.removeAttribute(sessionKey);
        return Optional.ofNullable(redis.opsForValue().getAndDelete(redisPrefix + id));
    }
}
