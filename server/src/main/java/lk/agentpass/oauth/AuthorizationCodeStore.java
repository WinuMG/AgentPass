package lk.agentpass.oauth;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.config.AgentPassProperties;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * One-time authorization codes in Redis: like a cloakroom ticket, worthless alone, valid for
 * {@code agentpass.authorization-code-ttl} (60 seconds) and usable once.
 *
 * <p>A used code leaves a marker behind ({@code authcode-used:<sha256(code)>}, a hash), kept as long as an access
 * token lives: who the code was for, and later the refresh family and access token it produced. When the same code
 * comes back, someone else has it (RFC 6749, Section 4.1.2), and {@link #reuse} hands over what must be revoked.
 *
 * <p>Codes are never logged, and Redis holds only their hashes ({@link #redisKey}): someone who can read Redis cannot
 * redeem a waiting code. Secrets are hashed at rest, like client secrets, refresh tokens and CIBA tickets.
 */
@Component
public class AuthorizationCodeStore {

    public static final String KEY_PREFIX = "authcode:";
    static final String USED_PREFIX = "authcode-used:";

    private static final int CODE_BYTES = 32;

    /** Takes the code and leaves the "used" marker, in one step: a second request can never slip in between. */
    private static final RedisScript<String> CONSUME = RedisScript.of("""
            local value = redis.call('GETDEL', KEYS[1])
            if not value then
              return false
            end
            local data = cjson.decode(value)
            redis.call('HSET', KEYS[2], 'state', 'pending', 'userId', tostring(data['userId']),
                       'clientId', tostring(data['clientId']))
            redis.call('PEXPIRE', KEYS[2], ARGV[1])
            return value
            """, String.class);

    /** Writes what the code produced; 0 when the code was reused meanwhile (the caller revokes it at once). */
    private static final RedisScript<Long> RECORD = RedisScript.of("""
            if redis.call('EXISTS', KEYS[1]) == 0 then
              return 1
            end
            if redis.call('HGET', KEYS[1], 'state') == 'reused' then
              return 0
            end
            redis.call('HSET', KEYS[1], 'state', 'issued', 'familyId', ARGV[1], 'jti', ARGV[2], 'expiresAt', ARGV[3])
            return 1
            """, Long.class);

    /** For a code that is gone: its marker (flagged as reused from now on), or nothing for a code never used. */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> REUSE = RedisScript.of("""
            if redis.call('EXISTS', KEYS[1]) == 0 then
              return false
            end
            local fields = redis.call('HGETALL', KEYS[1])
            redis.call('HSET', KEYS[1], 'state', 'reused')
            return fields
            """, List.class);

    private final SecureRandom random = new SecureRandom();
    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final Duration ttl;
    private final Duration usedMarkerTtl;

    public AuthorizationCodeStore(StringRedisTemplate redis, JsonMapper json, AgentPassProperties properties) {
        this.redis = redis;
        this.json = json;
        this.ttl = properties.authorizationCodeTtl();
        // As long as what the code produced can still be used: after that an access token has expired anyway.
        this.usedMarkerTtl = properties.accessTokenTtl().compareTo(ttl) > 0 ? properties.accessTokenTtl() : ttl;
    }

    /** Saves the code's data and returns the new code (256 random bits, Base64-URL). */
    public String issue(AuthorizationCode data) {
        byte[] bytes = new byte[CODE_BYTES];
        random.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        // One SET ... NX PX command: the key can never exist without its expiry, and a code is never overwritten.
        Boolean saved = redis.opsForValue().setIfAbsent(redisKey(code), json.writeValueAsString(data), ttl);
        if (!Boolean.TRUE.equals(saved)) {
            throw new IllegalStateException("Could not save the authorization code");
        }
        return code;
    }

    /**
     * Reads and deletes the code in one step, so two requests can never both use it, and leaves the "used" marker.
     * Empty if the code is unknown, expired or already used (then see {@link #reuse}).
     */
    public Optional<AuthorizationCode> consume(String code) {
        if (code == null || code.isEmpty()) {
            return Optional.empty();
        }
        String value = redis.execute(CONSUME, List.of(redisKey(code), usedKey(code)),
                Long.toString(usedMarkerTtl.toMillis()));
        return Optional.ofNullable(value).map(saved -> json.readValue(saved, AuthorizationCode.class));
    }

    /**
     * Records what a consumed code produced, for a later {@link #reuse}.
     *
     * @param familyId the refresh token family, or {@code null} when none was issued
     * @return false when the same code was presented again in the meantime: the caller must revoke what it just
     *         issued instead of handing it out
     */
    public boolean recordIssued(String code, UUID familyId, String jti, Instant expiresAt) {
        Long recorded = redis.execute(RECORD, List.of(usedKey(code)), familyId == null ? "" : familyId.toString(),
                jti, Long.toString(expiresAt.getEpochSecond()));
        return recorded == null || recorded != 0;
    }

    /**
     * For a code {@link #consume} did not find: whether it was used before, and if so what it produced. Calling this
     * marks it reused, so a first use still in progress revokes its own tokens ({@link #recordIssued}).
     */
    public Optional<UsedCode> reuse(String code) {
        if (code == null || code.isEmpty()) {
            return Optional.empty();
        }
        List<?> fields = redis.execute(REUSE, List.of(usedKey(code)));
        if (fields == null || fields.isEmpty()) {
            return Optional.empty();
        }
        Map<String, String> marker = new HashMap<>();
        for (int i = 0; i + 1 < fields.size(); i += 2) {
            marker.put(String.valueOf(fields.get(i)), String.valueOf(fields.get(i + 1)));
        }
        return Optional.of(UsedCode.of(marker));
    }

    /** Where a waiting code's data is kept: its SHA-256, never the code itself. */
    public static String redisKey(String code) {
        return KEY_PREFIX + ClientSecrets.hash(code);
    }

    private static String usedKey(String code) {
        return USED_PREFIX + ClientSecrets.hash(code);
    }

    /**
     * What a reused code had produced.
     *
     * @param familyId      its refresh token family, or {@code null} (none issued, or not yet)
     * @param jti           its access token, or {@code null} (not yet issued, or the code was refused)
     * @param firstReport   false when this reuse was already reported once
     */
    public record UsedCode(UUID userId, String clientId, UUID familyId, String jti, Instant expiresAt,
            boolean firstReport) {

        static UsedCode of(Map<String, String> marker) {
            return new UsedCode(
                    uuid(marker.get("userId")),
                    marker.get("clientId"),
                    uuid(marker.get("familyId")),
                    blankToNull(marker.get("jti")),
                    marker.containsKey("expiresAt") ? Instant.ofEpochSecond(Long.parseLong(marker.get("expiresAt")))
                            : null,
                    !"reused".equals(marker.get("state")));
        }

        private static UUID uuid(String value) {
            try {
                return value == null || value.isEmpty() ? null : UUID.fromString(value);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        private static String blankToNull(String value) {
            return value == null || value.isEmpty() ? null : value;
        }
    }
}
