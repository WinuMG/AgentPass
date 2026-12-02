package lk.agentpass.oauth;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.oauth.RefreshResult.Reason;
import lk.agentpass.oauth.RefreshResult.Rejected;
import lk.agentpass.oauth.RefreshResult.Rotated;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Refresh tokens (FR-05): long-lived random strings, rotated on every use, with reuse detection.
 *
 * <ul>
 *   <li>Only the SHA-256 hash is stored; the plain token exists only in the answer to the app.</li>
 *   <li>Rotation: every use marks the old row as used and creates the next row of the same family.</li>
 *   <li>Absolute lifetime: the new row inherits the old row's expiry, so a family dies
 *       {@code refresh-token-ttl} after login no matter how often it is refreshed.</li>
 *   <li>Reuse: a used token showing up again means two parties hold it, so the whole family is cancelled.</li>
 * </ul>
 */
@Service
public class RefreshTokenService {

    private static final Logger LOG = LoggerFactory.getLogger(RefreshTokenService.class);
    private static final int TOKEN_BYTES = 32;

    private final RefreshTokenRepository tokens;
    private final RefreshFamilies families;
    private final AuditService audit;
    private final UserRepository users;
    private final Clock clock;
    private final Duration ttl;
    private final Duration accessTokenTtl;
    private final SecureRandom random = new SecureRandom();

    public RefreshTokenService(RefreshTokenRepository tokens, RefreshFamilies families, UserRepository users,
            Clock clock, AgentPassProperties properties, AuditService audit) {
        this.tokens = tokens;
        this.families = families;
        this.users = users;
        this.clock = clock;
        this.ttl = properties.refreshTokenTtl();
        this.accessTokenTtl = properties.accessTokenTtl();
        this.audit = audit;
    }

    /** The first refresh token of a new family, issued when a code is swapped for tokens. */
    @Transactional
    public IssuedRefreshToken issue(UUID userId, String clientId, List<String> scopes, Instant authTime) {
        return issue(userId, clientId, scopes, authTime, null);
    }

    /**
     * @param resource the API every access token of the family is for (RFC 8707), or {@code null} for the app
     */
    @Transactional
    public IssuedRefreshToken issue(UUID userId, String clientId, List<String> scopes, Instant authTime,
            String resource) {
        return issue(userId, clientId, scopes, authTime, resource, null, null);
    }

    /**
     * @param accessTokenJti       the access token issued with it, stopped too when the family is revoked
     * @param accessTokenExpiresAt when that access token expires
     */
    @Transactional
    public IssuedRefreshToken issue(UUID userId, String clientId, List<String> scopes, Instant authTime,
            String resource, String accessTokenJti, Instant accessTokenExpiresAt) {
        Instant now = clock.instant();
        String plain = newToken();
        RefreshToken row = tokens.save(RefreshToken.firstOfFamily(
                        ClientSecrets.hash(plain), userId, clientId, scopes, authTime, now, now.plus(ttl), resource)
                .withAccessToken(accessTokenJti, accessTokenExpiresAt));
        return new IssuedRefreshToken(plain, row);
    }

    /**
     * Uses up {@code plainToken} and issues the next token of its family.
     *
     * <p>Every refusal is returned as {@link Rejected}, never thrown: a thrown exception would roll back the
     * transaction, and with it the family revocation that a detected reuse must keep.
     *
     * @param requestedScopes a subset of the token's scopes for the access token; empty means all of them. Either
     *                        way only the scopes the client is still allowed count.
     */
    @Transactional
    public RefreshResult rotate(String plainToken, Client client, Set<String> requestedScopes) {
        return rotate(plainToken, client, requestedScopes, null);
    }

    /**
     * @param requestedResource the API the client names ({@code resource}, already resolved to its registered name),
     *                          or {@code null}: it must be the family's own API, checked before the token is used up
     */
    @Transactional
    public RefreshResult rotate(String plainToken, Client client, Set<String> requestedScopes,
            String requestedResource) {
        return rotate(plainToken, client, requestedScopes, requestedResource, null);
    }

    /**
     * @param accessTokenJti the id the caller will give the new access token, recorded on the new row so revoking
     *                       the family stops that token too; {@code null} records none
     */
    @Transactional
    public RefreshResult rotate(String plainToken, Client client, Set<String> requestedScopes,
            String requestedResource, String accessTokenJti) {
        Instant now = clock.instant();
        // The row lock makes a second request with the same token wait here until this one has committed.
        Optional<RefreshToken> found = tokens.findByTokenHash(ClientSecrets.hash(plainToken));
        if (found.isEmpty()) {
            return new Rejected(Reason.UNKNOWN);
        }
        RefreshToken old = found.get();
        if (!old.getClientId().equals(client.getId())) {
            return new Rejected(Reason.WRONG_CLIENT);
        }
        if (old.getRevokedAt() != null) {
            return new Rejected(Reason.REVOKED);
        }
        if (!old.getExpiresAt().isAfter(now)) {
            return new Rejected(Reason.EXPIRED);
        }
        if (old.getUsedAt() != null) {
            // Two parties hold this token: one of them is a thief, and we cannot tell which. Cancel them all.
            int revoked = families.revokeFamily(old.getFamilyId(), now);
            LOG.warn("Refresh token reuse detected, family {} of client {} revoked ({} tokens)",
                    old.getFamilyId(), old.getClientId(), revoked);
            audit.record(AuditEvent.of(AuditEventType.REFRESH_TOKEN_REUSE_DETECTED)
                    .withResult(AuditResult.BLOCKED)
                    .withUser(old.getUserId())
                    .withClient(old.getClientId())
                    .withScopes(old.getScopes())
                    .withDetails(Map.of("family_id", old.getFamilyId().toString())));
            return new Rejected(Reason.REUSED);
        }
        if (!users.existsByIdAndDisabledFalse(old.getUserId())) {
            return new Rejected(Reason.USER_GONE);
        }
        if (requestedResource != null && !requestedResource.equals(old.getResource())) {
            return new Rejected(Reason.WRONG_RESOURCE);
        }
        // The app's CURRENT settings win: a scope an admin took away is gone at the next refresh, for good (the
        // new token of the family carries only what is left, so adding the scope back later does not revive it).
        List<String> stillAllowed = keepOrder(old.getScopes(), client.getAllowedScopes());
        if (stillAllowed.isEmpty()) {
            // Nothing this family may ever do again: end it, so it does not linger until it expires.
            families.revokeFamily(old.getFamilyId(), now);
            return new Rejected(Reason.NO_SCOPES_LEFT);
        }
        List<String> accessTokenScopes = stillAllowed;
        if (!requestedScopes.isEmpty()) {
            if (!stillAllowed.containsAll(requestedScopes)) {
                return new Rejected(Reason.SCOPE_EXCEEDED);
            }
            accessTokenScopes = keepOrder(stillAllowed, requestedScopes);
        }

        old.markUsed(now);
        String plain = newToken();
        // The access token's real expiry may be earlier (an agent consent); the deny-list only needs an upper bound.
        RefreshToken next = tokens.save(old.next(ClientSecrets.hash(plain), stillAllowed, now)
                .withAccessToken(accessTokenJti, accessTokenJti == null ? null : now.plus(accessTokenTtl)));
        return new Rotated(plain, next, accessTokenScopes);
    }

    private String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static List<String> keepOrder(List<String> original, Collection<String> wanted) {
        return original.stream().filter(wanted::contains).toList();
    }

    /**
     * A freshly issued refresh token.
     *
     * @param token the plain token for the app; never log it
     * @param row   what was stored
     */
    public record IssuedRefreshToken(String token, RefreshToken row) {

        @Override
        public String toString() {
            return "IssuedRefreshToken[" + row + "]";
        }
    }
}
