package lk.agentpass.oauth;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import lk.agentpass.config.AgentPassProperties;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * One-time authorization codes in Redis: like a cloakroom ticket, worthless alone, valid for
 * {@code agentpass.authorization-code-ttl} (60 seconds) and usable once.
 *
 * <p>Codes are never logged.
 */
@Component
public class AuthorizationCodeStore {

    static final String KEY_PREFIX = "authcode:";

    private static final int CODE_BYTES = 32;

    private final SecureRandom random = new SecureRandom();
    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final Duration ttl;

    public AuthorizationCodeStore(StringRedisTemplate redis, JsonMapper json, AgentPassProperties properties) {
        this.redis = redis;
        this.json = json;
        this.ttl = properties.authorizationCodeTtl();
    }

    /** Saves the code's data and returns the new code (256 random bits, Base64-URL). */
    public String issue(AuthorizationCode data) {
        byte[] bytes = new byte[CODE_BYTES];
        random.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        // One SET ... NX PX command: the key can never exist without its expiry, and a code is never overwritten.
        Boolean saved = redis.opsForValue().setIfAbsent(KEY_PREFIX + code, json.writeValueAsString(data), ttl);
        if (!Boolean.TRUE.equals(saved)) {
            throw new IllegalStateException("Could not save the authorization code");
        }
        return code;
    }

    /**
     * Reads and deletes the code in one step (GETDEL), so two requests can never both use it. Empty if the code is
     * unknown, expired or already used.
     */
    public Optional<AuthorizationCode> consume(String code) {
        if (code == null || code.isEmpty()) {
            return Optional.empty();
        }
        String value = redis.opsForValue().getAndDelete(KEY_PREFIX + code);
        return Optional.ofNullable(value).map(saved -> json.readValue(saved, AuthorizationCode.class));
    }
}
