package lk.agentpass.oauth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.agents.Agent;
import lk.agentpass.authn.User;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.keys.KeyService;
import lk.agentpass.web.Secrets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Makes the signed tokens, ES256 with the active key from {@link KeyService}:
 * <ul>
 *   <li>access tokens for APIs (RFC 9068, {@code typ: at+jwt}, ADR 0002);</li>
 *   <li>ID tokens for the app itself (OIDC Core Section 2, {@code typ: JWT}).</li>
 * </ul>
 * The different {@code typ} values keep the two apart: {@link AccessTokenVerifier} refuses an ID token.
 */
@Service
public class TokenService {

    /** RFC 9068, Section 2.1: tells an access token apart from an ID token. */
    static final JOSEObjectType ACCESS_TOKEN_TYPE = new JOSEObjectType("at+jwt");
    /** RFC 8693, Section 4.1: who is acting for the subject. */
    public static final String ACTOR = "act";
    /** The agent consent a token stands on; revoking it stops the token at once. */
    public static final String CONSENT_ID = "cid";
    /**
     * The agent's number when the token was made ({@link Agent#getAuthGeneration}, ADR 0008): a token with another
     * number than the agent has now was made before a suspension and is never good again.
     */
    public static final String AGENT_GENERATION = "gen";
    /** A token that works for one action only: {@code /introspect} says "active" for it once (CIBA, FR-13). */
    public static final String SINGLE_USE = "single_use";
    /** RFC 9396: exactly what a single-use token was approved for (the one payment), when the agent named it. */
    public static final String AUTHORIZATION_DETAILS = "authorization_details";

    private final KeyService keys;
    private final Clock clock;
    private final String issuer;
    private final Duration accessTokenTtl;
    private final Duration idTokenTtl;
    private final Duration delegatedTokenTtl;

    public TokenService(KeyService keys, Clock clock, AgentPassProperties properties,
            @Value("${agentpass.delegated-token-ttl:5m}") Duration delegatedTokenTtl) {
        this.keys = keys;
        this.clock = clock;
        this.delegatedTokenTtl = delegatedTokenTtl;
        this.issuer = properties.issuer();
        this.accessTokenTtl = properties.accessTokenTtl();
        this.idTokenTtl = properties.idTokenTtl();
    }

    /**
     * An access token for what the user allowed with this code; for an agent never longer than the consent, and it
     * carries the consent id ({@code cid}) so revoking the consent stops it at once.
     *
     * @param scopes the scopes the token may really hold: for a code bound to an API ({@code resource}) only the
     *               scopes that API accepts ({@link ApiScopes}), and its {@code aud} is that API instead of the app
     * @param agent  the agent the code was given to, exactly as it was when {@code AgentAccess.mayAct} said yes;
     *               {@code null} for an app that is not an agent
     */
    public AccessToken issueAccessToken(AuthorizationCode code, List<String> scopes, Agent agent) {
        JWTClaimsSet.Builder claims = baseClaims(code.userId().toString(), code.clientId(), scopes, code.authTime(),
                null);
        if (code.resource() != null) {
            claims.audience(code.resource());
        }
        if (code.consentId() != null) {
            claims.claim(CONSENT_ID, code.consentId().toString());
        }
        return sign(withGeneration(claims, agent), accessTokenTtl, code.notAfter(), String.join(" ", scopes));
    }

    /** Whether a token limited by {@code notAfter} (the end of a consent) can still be issued now. */
    public boolean isStillValid(Instant notAfter) {
        return notAfter == null || notAfter.truncatedTo(ChronoUnit.SECONDS).isAfter(now());
    }

    /**
     * A delegated token (RFC 8693, Token Exchange): the agent acts for the user at one API.
     *
     * @param agent     the agent, exactly as it was when {@code AgentAccess.mayAct} said yes
     * @param resource  the API it is for ({@code aud})
     * @param consentId the user's consent ({@code cid}); revoking it stops this token at once
     * @param notAfter  the latest expiry allowed (consent end, agent end, subject token end); must be in the future
     */
    public AccessToken issueDelegatedToken(UUID userId, Agent agent, String resource, List<String> scopes,
            UUID consentId, Instant authTime, Instant notAfter) {
        return sign(delegatedClaims(userId, agent, resource, scopes, consentId, authTime), delegatedTokenTtl,
                notAfter, String.join(" ", scopes));
    }

    /**
     * A delegated token for one risky action the user approved (CIBA): it lives only minutes and says
     * {@code "single_use": true}, so {@code /introspect} answers "active" for it once only.
     *
     * @param agent    the agent, exactly as it was when {@code AgentAccess.mayAct} said yes
     * @param lifetime how long the token lives at most (still never past {@code notAfter})
     * @param authorizationDetails what exactly the user approved (RFC 9396, e.g. one payment), signed into the token
     *                             so the API can compare it with what it is asked to do; {@code null} for none
     */
    public AccessToken issueSingleUseToken(UUID userId, Agent agent, String resource, List<String> scopes,
            UUID consentId, Instant notAfter, Duration lifetime, List<Map<String, Object>> authorizationDetails) {
        JWTClaimsSet.Builder claims = delegatedClaims(userId, agent, resource, scopes, consentId, null)
                .claim(SINGLE_USE, true);
        if (authorizationDetails != null) {
            claims.claim(AUTHORIZATION_DETAILS, authorizationDetails);
        }
        return sign(claims, lifetime, notAfter, String.join(" ", scopes));
    }

    private JWTClaimsSet.Builder delegatedClaims(UUID userId, Agent agent, String resource,
            List<String> scopes, UUID consentId, Instant authTime) {
        JWTClaimsSet.Builder claims = baseClaims(userId.toString(), agent.getClientId(), scopes, authTime, null)
                .audience(resource)
                .claim(ACTOR, Map.of("sub", agent.getClientId()))
                .claim(CONSENT_ID, consentId.toString());
        return withGeneration(claims, agent);
    }

    private static JWTClaimsSet.Builder withGeneration(JWTClaimsSet.Builder claims, Agent agent) {
        return agent == null ? claims : claims.claim(AGENT_GENERATION, agent.getAuthGeneration());
    }

    /**
     * A client's token for itself (client credentials): {@code sub} is the client and no person is behind it.
     *
     * @param audience the API the token is for (RFC 8707, {@code aud}), or {@code null} for the app itself
     * @param agent    the agent, exactly as it was when {@code AgentAccess.mayAct} said yes; {@code null} for an app
     */
    public AccessToken issueMachineToken(String clientId, List<String> scopes, String audience, Agent agent) {
        JWTClaimsSet.Builder claims = baseClaims(clientId, clientId, scopes, null, null);
        if (audience != null) {
            claims.audience(audience);
        }
        return sign(withGeneration(claims, agent), accessTokenTtl, null, String.join(" ", scopes));
    }

    /**
     * An access token of an app, never of an agent.
     *
     * @param subject  the user id, or the client id when no person is involved (client credentials)
     * @param authTime when the user logged in, or {@code null} when no person is involved
     */
    public AccessToken issueAccessToken(String subject, String clientId, List<String> scopes, Instant authTime) {
        return issueAccessToken(subject, clientId, scopes, authTime, null, null);
    }

    /**
     * @param audience the API the token is for (RFC 8707, {@code aud}), or {@code null} for the app itself
     * @param jti      the token's id, chosen by the caller so it can be recorded first (a refresh token row), or
     *                 {@code null} for a new random one
     */
    public AccessToken issueAccessToken(String subject, String clientId, List<String> scopes, Instant authTime,
            String audience, String jti) {
        JWTClaimsSet.Builder claims = baseClaims(subject, clientId, scopes, authTime, jti);
        if (audience != null) {
            claims.audience(audience);
        }
        return sign(claims, accessTokenTtl, null, String.join(" ", scopes));
    }

    /** The claims every access token has; {@code aud} is the client unless the caller sets another. */
    private JWTClaimsSet.Builder baseClaims(String subject, String clientId, List<String> scopes, Instant authTime,
            String jti) {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject(subject)
                .audience(clientId)
                .claim("client_id", clientId)
                .claim("scope", String.join(" ", scopes))
                .jwtID(jti != null ? jti : UUID.randomUUID().toString());
        if (authTime != null) {
            claims.claim("auth_time", authTime.getEpochSecond());
        }
        return claims;
    }

    /** Sets iat and exp (the lifetime, never past {@code notAfter}) and signs an access token. */
    private AccessToken sign(JWTClaimsSet.Builder claims, Duration ttl, Instant notAfter, String scope) {
        Instant now = now();
        Instant expiry = now.plus(ttl);
        if (notAfter != null) {
            Instant limit = notAfter.truncatedTo(ChronoUnit.SECONDS);
            if (!limit.isAfter(now)) {
                throw new IllegalArgumentException("The permission behind this token has already ended");
            }
            if (limit.isBefore(expiry)) {
                expiry = limit;
            }
        }
        claims.issueTime(Date.from(now)).expirationTime(Date.from(expiry));
        JWTClaimsSet built = claims.build();
        return new AccessToken(sign(built, ACCESS_TOKEN_TYPE), expiry.getEpochSecond() - now.getEpochSecond(), scope,
                built.getJWTID(), expiry);
    }

    /**
     * An ID token telling the app who logged in (OIDC Core Section 3.1.3.3). Only for codes with the
     * {@code openid} scope.
     *
     * @param accessToken the access token issued with it, bound through {@code at_hash}
     */
    public String issueIdToken(AuthorizationCode code, User user, String accessToken) {
        if (!code.scopes().contains(ScopeDescriptions.OPENID)) {
            throw new IllegalArgumentException("ID tokens need the openid scope");
        }
        Instant now = now();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject(user.getId().toString())
                .audience(code.clientId())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(idTokenTtl)))
                .claim("auth_time", code.authTime().getEpochSecond())
                .claim("at_hash", accessTokenHash(accessToken));
        if (code.nonce() != null) {
            claims.claim("nonce", code.nonce());
        }
        // No "amr" claim (how the person logged in, RFC 8176); the discovery document does not promise one.
        if (code.scopes().contains(ScopeDescriptions.EMAIL)) {
            claims.claim("email", user.getEmail()).claim("email_verified", user.isEmailVerified());
        }
        return sign(claims.build(), JOSEObjectType.JWT);
    }

    /** OIDC Core 3.1.3.6: Base64-URL of the left half of SHA-256 (the hash of ES256) of the access token. */
    static String accessTokenHash(String accessToken) {
        byte[] hash = Secrets.sha256(accessToken.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(hash, hash.length / 2));
    }

    /** JWT times are whole seconds; cutting here keeps exp - iat exactly the configured lifetime. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.SECONDS);
    }

    private String sign(JWTClaimsSet claims, JOSEObjectType type) {
        ECKey key = keys.activeSigningKey();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.getKeyID()).type(type).build(), claims);
        try {
            jwt.sign(new ECDSASigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot sign the token", e);
        }
        return jwt.serialize();
    }

    /**
     * A signed access token.
     *
     * @param value     the compact JWT; never log it
     * @param expiresIn lifetime in seconds
     * @param scope     space-separated scopes
     * @param jti       its unique id ({@code jti}), for the deny-list
     * @param expiresAt when it expires ({@code exp})
     */
    public record AccessToken(String value, long expiresIn, String scope, String jti, Instant expiresAt) {

        @Override
        public String toString() {
            return "AccessToken[expiresIn=" + expiresIn + ", scope=" + scope + "]";
        }
    }
}
