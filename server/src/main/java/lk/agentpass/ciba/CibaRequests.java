package lk.agentpass.ciba;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.ciba.CibaRequest.Status;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.oauth.ClientSecrets;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * The open CIBA approval requests, in Redis (FR-13).
 *
 * <ul>
 *   <li>{@code ciba:<sha256(auth_req_id)>}: the ticket, a hash; it expires after {@code agentpass.ciba-request-ttl}.
 *       The {@code auth_req_id} is a bearer secret for the agent, so only its hash is ever stored.</li>
 *   <li>{@code ciba-request:<requestId>}: the ticket's hash, for the user's approval pages.</li>
 *   <li>{@code ciba-user:<userId>}: a sorted set of the user's pending request ids, scored by when they end.</li>
 * </ul>
 * Every change of state is one Lua script on one ticket, so creating (with the flood guard), polling, approving,
 * denying and collecting can never interleave wrongly. Times come from the {@link Clock}, not from Redis.
 */
@Component
public class CibaRequests {

    static final String TICKET_PREFIX = "ciba:";
    static final String REQUEST_PREFIX = "ciba-request:";
    static final String USER_PREFIX = "ciba-user:";
    /** CIBA Core 11: after {@code slow_down} the client must wait 5 seconds longer. */
    static final int SLOW_DOWN_STEP_SECONDS = 5;
    static final int MAX_INTERVAL_SECONDS = 60;

    private static final int AUTH_REQ_ID_BYTES = 32;
    private static final int REQUEST_ID_BYTES = 16;

    private static final RedisScript<Long> CREATE = RedisScript.of("""
            redis.call('ZREMRANGEBYSCORE', KEYS[3], '-inf', ARGV[2])
            if redis.call('ZCARD', KEYS[3]) >= tonumber(ARGV[3]) then
              return 0
            end
            local fields = {}
            for i = 7, #ARGV do
              fields[#fields + 1] = ARGV[i]
            end
            redis.call('HSET', KEYS[1], unpack(fields))
            redis.call('PEXPIRE', KEYS[1], ARGV[1])
            redis.call('SET', KEYS[2], ARGV[6], 'PX', ARGV[1])
            redis.call('ZADD', KEYS[3], ARGV[5], ARGV[4])
            redis.call('PEXPIRE', KEYS[3], ARGV[1])
            return 1
            """, Long.class);

    private static final RedisScript<String> POLL = RedisScript.of("""
            if redis.call('EXISTS', KEYS[1]) == 0 then
              return 'expired'
            end
            if redis.call('HGET', KEYS[1], 'clientId') ~= ARGV[1] then
              return 'other_client'
            end
            local status = redis.call('HGET', KEYS[1], 'status')
            if status ~= 'pending' then
              redis.call('DEL', KEYS[1])
              return status
            end
            local now = tonumber(ARGV[2])
            local last = tonumber(redis.call('HGET', KEYS[1], 'lastPollAt'))
            local interval = tonumber(redis.call('HGET', KEYS[1], 'interval'))
            redis.call('HSET', KEYS[1], 'lastPollAt', ARGV[2])
            if now - last < interval * 1000 then
              redis.call('HSET', KEYS[1], 'interval', math.min(interval + tonumber(ARGV[3]), tonumber(ARGV[4])))
              return 'slow_down'
            end
            return 'pending'
            """, String.class);

    private static final RedisScript<String> DECIDE = RedisScript.of("""
            if redis.call('EXISTS', KEYS[1]) == 0 or redis.call('HGET', KEYS[1], 'userId') ~= ARGV[1] then
              return 'gone'
            end
            if redis.call('HGET', KEYS[1], 'status') ~= 'pending' then
              return 'decided'
            end
            redis.call('HSET', KEYS[1], 'status', ARGV[2], 'decidedAt', ARGV[3])
            redis.call('ZREM', KEYS[2], ARGV[4])
            return 'ok'
            """, String.class);

    private final SecureRandom random = new SecureRandom();
    private final StringRedisTemplate redis;
    private final Clock clock;
    private final Duration ttl;
    private final Duration interval;
    private final int maxPendingPerUser;

    /** For Spring; the other constructor is for tests with a short lifetime or a hand-moved clock. */
    @Autowired
    public CibaRequests(StringRedisTemplate redis, Clock clock, AgentPassProperties properties,
            @Value("${agentpass.ciba-poll-interval:5s}") Duration interval,
            @Value("${agentpass.ciba-max-pending:5}") int maxPendingPerUser) {
        this(redis, clock, properties.cibaRequestTtl(), interval, maxPendingPerUser);
    }

    CibaRequests(StringRedisTemplate redis, Clock clock, Duration ttl, Duration interval, int maxPendingPerUser) {
        this.redis = redis;
        this.clock = clock;
        this.ttl = ttl;
        this.interval = interval;
        this.maxPendingPerUser = maxPendingPerUser;
    }

    /** What the agent asks for, after every check. */
    public record NewRequest(String clientId, UUID agentId, UUID userId, UUID consentId, List<String> scopes,
            String resource, String bindingMessage, PaymentDetails payment) {

        /** A request without payment details. */
        public NewRequest(String clientId, UUID agentId, UUID userId, UUID consentId, List<String> scopes,
                String resource, String bindingMessage) {
            this(clientId, agentId, userId, consentId, scopes, resource, bindingMessage, null);
        }
    }

    /**
     * A created ticket. {@code authReqId} goes to the agent once and is never stored or logged.
     */
    public record Created(String authReqId, CibaRequest request, long expiresIn, long interval) {

        @Override
        public String toString() {
            return "Created[" + request.requestId() + "]";
        }
    }

    /** @return the new ticket, or empty when the user already has the most pending requests allowed */
    public Optional<Created> create(NewRequest ask) {
        String authReqId = randomId(AUTH_REQ_ID_BYTES);
        String hash = ClientSecrets.hash(authReqId);
        String requestId = randomId(REQUEST_ID_BYTES);
        Instant now = clock.instant();
        Instant expiresAt = now.plus(ttl);
        List<String> args = new ArrayList<>(List.of(
                String.valueOf(ttl.toMillis()), String.valueOf(now.toEpochMilli()), String.valueOf(maxPendingPerUser),
                requestId, String.valueOf(expiresAt.toEpochMilli()), hash));
        Map<String, String> fields = Map.ofEntries(
                Map.entry("requestId", requestId),
                Map.entry("clientId", ask.clientId()),
                Map.entry("agentId", ask.agentId().toString()),
                Map.entry("userId", ask.userId().toString()),
                Map.entry("consentId", ask.consentId().toString()),
                Map.entry("scopes", String.join(" ", ask.scopes())),
                Map.entry("resource", ask.resource()),
                Map.entry("bindingMessage", ask.bindingMessage()),
                Map.entry("status", Status.PENDING.value()),
                Map.entry("createdAt", String.valueOf(now.toEpochMilli())),
                Map.entry("expiresAt", String.valueOf(expiresAt.toEpochMilli())),
                Map.entry("lastPollAt", String.valueOf(now.toEpochMilli())),
                Map.entry("interval", String.valueOf(interval.toSeconds())),
                // The approved payment (RFC 9396); empty strings when the agent named none.
                Map.entry("paymentOrderId", ask.payment() == null ? "" : ask.payment().orderId()),
                Map.entry("paymentAmount", ask.payment() == null ? "" : String.valueOf(ask.payment().amount())),
                Map.entry("paymentCurrency", ask.payment() == null ? "" : ask.payment().currency()),
                Map.entry("paymentPayee", ask.payment() == null ? "" : ask.payment().payee()));
        fields.forEach((name, value) -> {
            args.add(name);
            args.add(value);
        });
        Long created = redis.execute(CREATE,
                List.of(TICKET_PREFIX + hash, REQUEST_PREFIX + requestId, USER_PREFIX + ask.userId()),
                args.toArray());
        if (created == null || created == 0) {
            return Optional.empty();
        }
        CibaRequest request = new CibaRequest(requestId, ask.clientId(), ask.agentId(), ask.userId(),
                ask.consentId(), ask.scopes(), ask.resource(), ask.bindingMessage(), Status.PENDING, now, expiresAt,
                ask.payment());
        return Optional.of(new Created(authReqId, request, ttl.toSeconds(), interval.toSeconds()));
    }

    /** The answer to one poll at {@code /token}. */
    public sealed interface Poll {
        /** Not found, expired, or already collected. */
        record Expired() implements Poll {
        }

        record OtherClient() implements Poll {
        }

        record Pending() implements Poll {
        }

        record SlowDown() implements Poll {
        }

        /** The ticket is gone now: a denial is told once. */
        record Denied(CibaRequest request) implements Poll {
        }

        /** The ticket is gone now: the token can be collected once. */
        record Approved(CibaRequest request) implements Poll {
        }
    }

    public Poll poll(String authReqId, String clientId) {
        String key = TICKET_PREFIX + ClientSecrets.hash(authReqId);
        // The fixed fields first: the script may delete the ticket.
        Optional<CibaRequest> ticket = read(key);
        String result = redis.execute(POLL, List.of(key), clientId, String.valueOf(clock.millis()),
                String.valueOf(SLOW_DOWN_STEP_SECONDS), String.valueOf(MAX_INTERVAL_SECONDS));
        if (ticket.isEmpty() || result == null) {
            return new Poll.Expired();
        }
        return switch (result) {
            case "other_client" -> new Poll.OtherClient();
            case "pending" -> new Poll.Pending();
            case "slow_down" -> new Poll.SlowDown();
            case "denied" -> new Poll.Denied(ticket.get());
            case "approved" -> new Poll.Approved(ticket.get());
            default -> new Poll.Expired();
        };
    }

    /** One request, for the user's pages; empty when missing or expired (the caller checks whose it is). */
    public Optional<CibaRequest> find(String requestId) {
        if (requestId == null || requestId.isEmpty() || requestId.length() > 64) {
            return Optional.empty();
        }
        String hash = redis.opsForValue().get(REQUEST_PREFIX + requestId);
        return hash == null ? Optional.empty() : read(TICKET_PREFIX + hash);
    }

    /** The user's requests still waiting for a decision, newest first. */
    public List<CibaRequest> pendingFor(UUID userId) {
        long now = clock.millis();
        var ids = redis.opsForZSet().rangeByScore(USER_PREFIX + userId, now + 1, Double.POSITIVE_INFINITY);
        if (ids == null) {
            return List.of();
        }
        return ids.stream()
                .map(this::find)
                .flatMap(Optional::stream)
                .filter(request -> request.userId().equals(userId) && request.status() == Status.PENDING)
                .sorted(Comparator.comparing(CibaRequest::createdAt).reversed())
                .toList();
    }

    /** The result of {@link #decide}. */
    public enum Decision { DONE, GONE, ALREADY_DECIDED }

    /** Approves or denies a pending request of this user; anyone else's request is {@link Decision#GONE}. */
    public Decision decide(String requestId, UUID userId, boolean approve) {
        String hash = requestId == null ? null : redis.opsForValue().get(REQUEST_PREFIX + requestId);
        if (hash == null) {
            return Decision.GONE;
        }
        String result = redis.execute(DECIDE, List.of(TICKET_PREFIX + hash, USER_PREFIX + userId),
                userId.toString(), (approve ? Status.APPROVED : Status.DENIED).value(),
                String.valueOf(clock.millis()), requestId);
        return switch (result == null ? "gone" : result) {
            case "ok" -> Decision.DONE;
            case "decided" -> Decision.ALREADY_DECIDED;
            default -> Decision.GONE;
        };
    }

    /** Ends a request at once (it can no longer be approved, for example because the consent ended). */
    public void remove(CibaRequest request) {
        String hash = redis.opsForValue().getAndDelete(REQUEST_PREFIX + request.requestId());
        if (hash != null) {
            redis.delete(TICKET_PREFIX + hash);
        }
        redis.opsForZSet().remove(USER_PREFIX + request.userId(), request.requestId());
    }

    private Optional<CibaRequest> read(String key) {
        Map<Object, Object> fields = redis.opsForHash().entries(key);
        if (fields.isEmpty()) {
            return Optional.empty();
        }
        String scopes = (String) fields.get("scopes");
        return Optional.of(new CibaRequest(
                (String) fields.get("requestId"),
                (String) fields.get("clientId"),
                UUID.fromString((String) fields.get("agentId")),
                UUID.fromString((String) fields.get("userId")),
                UUID.fromString((String) fields.get("consentId")),
                scopes.isEmpty() ? List.of() : Arrays.asList(scopes.split(" ")),
                (String) fields.get("resource"),
                (String) fields.get("bindingMessage"),
                Status.of((String) fields.get("status")),
                Instant.ofEpochMilli(Long.parseLong((String) fields.get("createdAt"))),
                Instant.ofEpochMilli(Long.parseLong((String) fields.get("expiresAt"))),
                payment(fields)));
    }

    /** The payment of a ticket, or {@code null}: tickets made before this field have none. */
    private static PaymentDetails payment(Map<Object, Object> fields) {
        Object orderId = fields.get("paymentOrderId");
        if (!(orderId instanceof String id) || id.isEmpty()) {
            return null;
        }
        return new PaymentDetails(id, Long.parseLong((String) fields.get("paymentAmount")),
                (String) fields.get("paymentCurrency"), (String) fields.get("paymentPayee"));
    }

    private String randomId(int bytes) {
        byte[] value = new byte[bytes];
        random.nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }
}
