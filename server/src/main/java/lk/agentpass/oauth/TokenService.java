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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import lk.agentpass.authn.User;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.keys.KeyService;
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

    private final KeyService keys;
    private final Clock clock;
    private final String issuer;
    private final Duration accessTokenTtl;
    private final Duration idTokenTtl;

    public TokenService(KeyService keys, Clock clock, AgentPassProperties properties) {
        this.keys = keys;
        this.clock = clock;
        this.issuer = properties.issuer();
        this.accessTokenTtl = properties.accessTokenTtl();
        this.idTokenTtl = properties.idTokenTtl();
    }

    /** An access token for what the user allowed with this code; never longer than its agent consent. */
    public AccessToken issueAccessToken(AuthorizationCode code) {
        return issueAccessToken(code.userId().toString(), code.clientId(), code.scopes(), code.authTime(),
                code.notAfter());
    }

    /**
     * An access token, for any grant.
     *
     * @param subject  the user id, or the client id when no person is involved (client credentials)
     * @param authTime when the user logged in, or {@code null} when no person is involved
     */
    public AccessToken issueAccessToken(String subject, String clientId, List<String> scopes, Instant authTime) {
        return issueAccessToken(subject, clientId, scopes, authTime, null);
    }

    /**
     * @param notAfter the latest expiry allowed (the end of an agent consent), or {@code null} for the normal
     *                 lifetime; must be in the future
     */
    public AccessToken issueAccessToken(String subject, String clientId, List<String> scopes, Instant authTime,
            Instant notAfter) {
        Instant now = now();
        Instant expiry = now.plus(accessTokenTtl);
        if (notAfter != null) {
            Instant limit = notAfter.truncatedTo(ChronoUnit.SECONDS);
            if (!limit.isAfter(now)) {
                throw new IllegalArgumentException("The permission behind this token has already ended");
            }
            if (limit.isBefore(expiry)) {
                expiry = limit;
            }
        }
        String scope = String.join(" ", scopes);
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject(subject)
                .audience(clientId)
                .claim("client_id", clientId)
                .claim("scope", scope)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(expiry))
                .jwtID(UUID.randomUUID().toString());
        if (authTime != null) {
            claims.claim("auth_time", authTime.getEpochSecond());
        }
        return new AccessToken(sign(claims.build(), ACCESS_TOKEN_TYPE), expiry.getEpochSecond() - now.getEpochSecond(),
                scope);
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
        // TODO(later): an "amr" claim from the session's login method (password / passkey / TOTP), RFC 8176.
        if (code.scopes().contains(ScopeDescriptions.EMAIL)) {
            claims.claim("email", user.getEmail()).claim("email_verified", user.isEmailVerified());
        }
        return sign(claims.build(), JOSEObjectType.JWT);
    }

    /** OIDC Core 3.1.3.6: Base64-URL of the left half of SHA-256 (the hash of ES256) of the access token. */
    static String accessTokenHash(String accessToken) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(accessToken.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(hash, hash.length / 2));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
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
     */
    public record AccessToken(String value, long expiresIn, String scope) {

        @Override
        public String toString() {
            return "AccessToken[expiresIn=" + expiresIn + ", scope=" + scope + "]";
        }
    }
}
