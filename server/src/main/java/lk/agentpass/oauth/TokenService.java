package lk.agentpass.oauth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.UUID;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.keys.KeyService;
import org.springframework.stereotype.Service;

/**
 * Makes signed JWT access tokens (RFC 9068, ADR 0002), ES256 with the active key from {@link KeyService}.
 */
@Service
public class TokenService {

    /** RFC 9068, Section 2.1: tells an access token apart from an ID token. */
    static final JOSEObjectType ACCESS_TOKEN_TYPE = new JOSEObjectType("at+jwt");

    private final KeyService keys;
    private final Clock clock;
    private final String issuer;
    private final Duration accessTokenTtl;

    public TokenService(KeyService keys, Clock clock, AgentPassProperties properties) {
        this.keys = keys;
        this.clock = clock;
        this.issuer = properties.issuer();
        this.accessTokenTtl = properties.accessTokenTtl();
    }

    /** An access token for what the user allowed with this code. */
    public AccessToken issueAccessToken(AuthorizationCode code) {
        // JWT times are whole seconds; cutting here keeps exp - iat exactly the configured lifetime.
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        String scope = String.join(" ", code.scopes());
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject(code.userId().toString())
                .audience(code.clientId())
                .claim("client_id", code.clientId())
                .claim("scope", scope)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(accessTokenTtl)))
                .jwtID(UUID.randomUUID().toString())
                .claim("auth_time", code.authTime().getEpochSecond())
                .build();

        ECKey key = keys.activeSigningKey();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.getKeyID()).type(ACCESS_TOKEN_TYPE).build(),
                claims);
        try {
            jwt.sign(new ECDSASigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot sign the access token", e);
        }
        return new AccessToken(jwt.serialize(), accessTokenTtl.toSeconds(), scope);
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
