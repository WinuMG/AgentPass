package lk.agentpass.oauth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import java.text.ParseException;
import java.time.Clock;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.agents.AgentStatus;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.consents.ConsentRevocations;
import lk.agentpass.keys.PublicKeySource;
import lk.agentpass.oauth.AccessTokenVerification.Rejected;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import org.springframework.stereotype.Component;

/**
 * The one place that checks AgentPass access tokens (RFC 9068), for {@code /userinfo} and every later endpoint.
 *
 * <ul>
 *   <li>Only ES256 is accepted: {@code alg: none}, HS256 signed with the public key ("key confusion") and every
 *       other algorithm are refused.</li>
 *   <li>Only {@code typ: at+jwt}: an ID token ({@code typ: JWT}) cannot be used as an access token.</li>
 *   <li>The key is found by {@code kid} among AgentPass's own public keys.</li>
 *   <li>Exact {@code iss}; {@code exp} in the future and {@code iat} not in the future (30 s clock skew);
 *       {@code sub}, {@code jti}, {@code client_id} and {@code scope} required.</li>
 *   <li>Not on the deny-list of cancelled tokens ({@link RevokedAccessTokens}, filled by {@code /revoke}).</li>
 *   <li>A token that stands on an agent consent ({@code cid}) only while that consent is in force
 *       ({@link ConsentRevocations}): revoking the consent stops it at once.</li>
 *   <li>An agent's token only with the number the agent has now ({@code gen}, ADR 0008): suspending the agent stops
 *       every token it has, for good.</li>
 * </ul>
 */
@Component
public class AccessTokenVerifier {

    /** Real tokens are about 700 bytes; refusing big inputs early keeps parsing cheap. */
    static final int MAX_TOKEN_LENGTH = 8 * 1024;
    static final int MAX_CLOCK_SKEW_SECONDS = 30;

    private static final Set<String> REQUIRED_CLAIMS = Set.of("sub", "exp", "iat", "jti", "client_id", "scope");

    private final PublicKeySource keys;
    private final RevokedAccessTokens revoked;
    private final ConsentRevocations consents;
    private final ExistingClients clients;
    private final AgentAccess agents;
    private final Clock clock;
    private final String issuer;
    private final DefaultJWTProcessor<SecurityContext> anyAudience;

    public AccessTokenVerifier(PublicKeySource keys, RevokedAccessTokens revoked, ConsentRevocations consents,
            ExistingClients clients, AgentAccess agents, Clock clock, AgentPassProperties properties) {
        this.keys = keys;
        this.clients = clients;
        this.agents = agents;
        this.revoked = revoked;
        this.consents = consents;
        this.clock = clock;
        this.issuer = properties.issuer();
        this.anyAudience = processor(null);
    }

    /** Checks a token without an audience rule (AgentPass's own endpoints such as {@code /userinfo}). */
    public AccessTokenVerification verify(String token) {
        return verify(token, anyAudience);
    }

    /** Checks a token that must be meant for {@code expectedAudience} (a resource server). */
    public AccessTokenVerification verify(String token, String expectedAudience) {
        return verify(token, processor(Set.of(expectedAudience)));
    }

    private AccessTokenVerification verify(String token, DefaultJWTProcessor<SecurityContext> processor) {
        if (token == null || token.isEmpty()) {
            return new Rejected("no token");
        }
        if (token.length() > MAX_TOKEN_LENGTH) {
            return new Rejected("token too long");
        }
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            // Without a kid the key selector would try every key; AgentPass always sets one.
            if (jwt.getHeader().getKeyID() == null) {
                return new Rejected("no kid");
            }
            JWTClaimsSet claims = processor.process(jwt, null);
            // Nimbus checks exp and nbf but not iat.
            if (claims.getIssueTime().toInstant()
                    .isAfter(clock.instant().plusSeconds(MAX_CLOCK_SKEW_SECONDS))) {
                return new Rejected("issued in the future");
            }
            Set<String> scopes = ScopeDescriptions.split(claims.getStringClaim("scope"));
            String actor = actorOf(claims);
            UUID consentId = consentOf(claims);
            boolean singleUse = singleUseOf(claims);
            List<Map<String, Object>> authorizationDetails = authorizationDetailsOf(claims);
            VerifiedAccessToken accessToken = new VerifiedAccessToken(
                    claims.getSubject(),
                    claims.getStringClaim("client_id"),
                    scopes,
                    claims.getJWTID(),
                    claims.getIssueTime().toInstant(),
                    claims.getExpirationTime().toInstant(),
                    claims.getAudience(),
                    actor,
                    consentId,
                    singleUse,
                    authorizationDetails,
                    claims.getLongClaim(TokenService.AGENT_GENERATION));
            // Last, after the signature: only a genuine token can cost a Redis round trip.
            if (revoked.isRevoked(accessToken.jti())) {
                return new Rejected("token_revoked", accessToken);
            }
            if (consentId != null && !consents.isOpen(consentId)) {
                return new Rejected("consent_ended", accessToken);
            }
            // A deleted app's tokens stop at once, and never work for a new app that got the same id later.
            if (!clients.existedWhenIssued(accessToken.clientId(), accessToken.issuedAt())) {
                return new Rejected("app_deleted", accessToken);
            }
            Optional<Agent> agent = agents.agentOf(accessToken.clientId());
            if (agent.isPresent() && !madeForAgentAsItIsNow(accessToken, agent.get())) {
                return new Rejected(agent.get().getStatus() == AgentStatus.ACTIVE ? "old_agent_token"
                        : "agent_not_active", accessToken);
            }
            return new Verified(accessToken);
        } catch (ParseException | BadJOSEException | JOSEException | IllegalArgumentException e) {
            return new Rejected(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** False for a token from before the agent's last suspension, and for one from version 1.0, which has no number. */
    private static boolean madeForAgentAsItIsNow(VerifiedAccessToken token, Agent agent) {
        return token.agentGeneration() != null && token.agentGeneration() == agent.getAuthGeneration();
    }

    /** {@code act.sub} of a delegated token, or {@code null}; an {@code act} without a text {@code sub} is refused. */
    private static String actorOf(JWTClaimsSet claims) throws ParseException {
        Map<String, Object> act = claims.getJSONObjectClaim(TokenService.ACTOR);
        if (act == null) {
            return null;
        }
        if (!(act.get("sub") instanceof String sub) || sub.isEmpty()) {
            throw new ParseException("act without sub", 0);
        }
        return sub;
    }

    /** The {@code single_use} claim: absent is false; anything but a JSON boolean is refused. */
    private static boolean singleUseOf(JWTClaimsSet claims) throws ParseException {
        Object value = claims.getClaim(TokenService.SINGLE_USE);
        if (value == null) {
            return false;
        }
        if (!(value instanceof Boolean flag)) {
            throw new ParseException("single_use is not a boolean", 0);
        }
        return flag;
    }

    /**
     * The {@code authorization_details} claim (RFC 9396): what exactly a single-use token was approved for, or
     * {@code null}. Anything but a JSON array of objects is refused.
     */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> authorizationDetailsOf(JWTClaimsSet claims) throws ParseException {
        Object value = claims.getClaim(TokenService.AUTHORIZATION_DETAILS);
        if (value == null) {
            return null;
        }
        if (!(value instanceof List<?> list) || list.isEmpty() || !list.stream().allMatch(Map.class::isInstance)) {
            throw new ParseException("authorization_details is not an array of objects", 0);
        }
        return (List<Map<String, Object>>) list;
    }

    /** The {@code cid} claim; not a UUID is refused (IllegalArgumentException). */
    private static UUID consentOf(JWTClaimsSet claims) throws ParseException {
        String cid = claims.getStringClaim(TokenService.CONSENT_ID);
        return cid == null ? null : UUID.fromString(cid);
    }

    private DefaultJWTProcessor<SecurityContext> processor(Set<String> acceptedAudience) {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<>(
                new JOSEObjectType("at+jwt"), new JOSEObjectType("application/at+jwt")));
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.ES256, keys));
        DefaultJWTClaimsVerifier<SecurityContext> claimsVerifier = new DefaultJWTClaimsVerifier<>(
                acceptedAudience,
                new JWTClaimsSet.Builder().issuer(issuer).build(),
                REQUIRED_CLAIMS,
                null) {
            @Override
            protected Date currentTime() {
                return Date.from(clock.instant());
            }
        };
        claimsVerifier.setMaxClockSkew(MAX_CLOCK_SKEW_SECONDS);
        processor.setJWTClaimsSetVerifier(claimsVerifier);
        return processor;
    }
}
