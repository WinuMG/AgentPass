package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.function.Consumer;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.agents.AgentStatus;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.config.MasterKey;
import lk.agentpass.config.WebAuthnSettings;
import lk.agentpass.consents.ConsentRevocations;
import lk.agentpass.keys.KeyService;
import lk.agentpass.keys.PublicKeySource;
import lk.agentpass.oauth.AccessTokenVerification.Rejected;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The attacks the access-token verifier must stop (threat model: tampering, spoofing).
 */
class AccessTokenVerifierTest {

    private static final String ISSUER = "https://id.example.com";
    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");

    private final RevokedAccessTokens revoked = mock(RevokedAccessTokens.class);
    private final ConsentRevocations consents = mock(ConsentRevocations.class);
    private final ExistingClients clients = mock(ExistingClients.class);
    private final AgentAccess agents = mock(AgentAccess.class);
    private ECKey signingKey;
    private KeyService keyService;
    private AccessTokenVerifier verifier;

    @BeforeEach
    void setUp() throws Exception {
        signingKey = new ECKeyGenerator(Curve.P_256).keyID("kid-1").generate();
        keyService = mock(KeyService.class);
        when(keyService.publicJwks()).thenReturn(new JWKSet(signingKey.toPublicJWK()));
        when(clients.existedWhenIssued(eq("test-app"), any())).thenReturn(true);
        verifier = verifierAt(NOW);
    }

    @Test
    void aGoodTokenIsVerified() throws Exception {
        AccessTokenVerification result = verifier.verify(token(claims -> { }));

        assertThat(result).isInstanceOfSatisfying(Verified.class, verified -> {
            assertThat(verified.token().subject()).isEqualTo("user-1");
            assertThat(verified.token().clientId()).isEqualTo("test-app");
            assertThat(verified.token().scopes()).containsExactlyInAnyOrder("openid", "email");
            assertThat(verified.token().jti()).isEqualTo("jti-1");
            assertThat(verified.token().expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
        });
    }

    @Test
    void aRevokedTokenIsRefused() throws Exception {
        String token = token(claims -> { });
        when(revoked.isRevoked("jti-1")).thenReturn(true);

        assertRejectedAsGenuine(token, "token_revoked");
    }

    @Test
    void aTokenOfAnAppThatWasDeletedOrReplacedIsRefused() throws Exception {
        // The app no longer exists, or a new app took the same id after this token was issued.
        when(clients.existedWhenIssued(eq("test-app"), any())).thenReturn(false);

        assertRejectedAsGenuine(token(claims -> { }), "app_deleted");
    }

    @Test
    void theApprovedPaymentIsReadFromTheToken() throws Exception {
        List<Object> details = List.of(Map.of("type", "payment", "order_id", "ord-1", "amount", 2500,
                "currency", "LKR", "payee", "City Pharmacy"));

        AccessTokenVerification result = verifier.verify(token(claims -> claims.claim("authorization_details",
                details)));

        assertThat(result).isInstanceOfSatisfying(Verified.class, verified -> assertThat(
                verified.token().authorizationDetails()).singleElement().satisfies(payment -> assertThat(payment)
                .containsEntry("order_id", "ord-1").containsEntry("payee", "City Pharmacy")));
        assertThat(verifier.verify(token(claims -> { }))).isInstanceOfSatisfying(Verified.class,
                verified -> assertThat(verified.token().authorizationDetails()).isNull());
    }

    @Test
    void authorizationDetailsThatAreNotAListOfObjectsAreRefused() throws Exception {
        assertRejected(token(claims -> claims.claim("authorization_details", "pay everything")));
        assertRejected(token(claims -> claims.claim("authorization_details", List.of("payment"))));
        assertRejected(token(claims -> claims.claim("authorization_details", List.of())));
    }

    @Test
    void theDenyListIsOnlyAskedForAGenuineToken() throws Exception {
        verifier.verify(token(builder -> builder.issuer("https://evil.example")));
        verifier.verify("not.a.jwt");

        verify(revoked, never()).isRevoked(any());
    }

    @Test
    void algNoneIsRefused() {
        String unsigned = new PlainJWT(claims(builder -> { })).serialize();

        assertRejected(unsigned);
    }

    @Test
    void hs256SignedWithThePublicKeyIsRefused() throws Exception {
        // "Key confusion": an attacker signs with HMAC using our public key as the secret.
        SignedJWT forged = new SignedJWT(header(JWSAlgorithm.HS256, "kid-1", "at+jwt"), claims(builder -> { }));
        forged.sign(new MACSigner(signingKey.toPublicJWK().toECPublicKey().getEncoded()));

        assertRejected(forged.serialize());
    }

    @Test
    void aChangedPayloadIsRefused() throws Exception {
        String[] parts = token(claims -> { }).split("\\.");
        String forgedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                claims(builder -> builder.claim("scope", "openid payments:write")).toString().getBytes());

        assertRejected(parts[0] + "." + forgedPayload + "." + parts[2]);
    }

    @Test
    void aTokenFromAnotherKeyIsRefused() throws Exception {
        ECKey otherKey = new ECKeyGenerator(Curve.P_256).keyID("kid-1").generate();
        SignedJWT jwt = new SignedJWT(header(JWSAlgorithm.ES256, "kid-1", "at+jwt"), claims(builder -> { }));
        jwt.sign(new ECDSASigner(otherKey));

        assertRejected(jwt.serialize());
    }

    @Test
    void anUnknownKidIsRefused() throws Exception {
        assertRejected(sign(header(JWSAlgorithm.ES256, "unknown-kid", "at+jwt"), claims(builder -> { })));
    }

    @Test
    void aMissingKidIsRefused() throws Exception {
        assertRejected(sign(header(JWSAlgorithm.ES256, null, "at+jwt"), claims(builder -> { })));
    }

    @Test
    void unknownKidsReloadTheKeysAtMostOncePerInterval() throws Exception {
        MovableClock clock = new MovableClock(NOW);
        AccessTokenVerifier movable = new AccessTokenVerifier(new PublicKeySource(keyService, clock), revoked, consents,
                clients, agents, clock, properties());
        String unknown = sign(header(JWSAlgorithm.ES256, "unknown-kid", "at+jwt"), claims(builder -> { }));

        for (int i = 0; i < 50; i++) {
            movable.verify(unknown);
        }
        // The first load only: the keys were read a moment ago, so 50 unknown kids cause no further query.
        verify(keyService, times(1)).publicJwks();

        clock.advance(Duration.ofSeconds(6));
        for (int i = 0; i < 50; i++) {
            movable.verify(unknown);
        }
        verify(keyService, times(2)).publicJwks();
    }

    @Test
    void aKeyAddedLaterIsFoundAfterTheInterval() throws Exception {
        MovableClock clock = new MovableClock(NOW);
        AccessTokenVerifier movable = new AccessTokenVerifier(new PublicKeySource(keyService, clock), revoked, consents,
                clients, agents, clock, properties());
        movable.verify(token(claims -> { }));
        ECKey nextKey = new ECKeyGenerator(Curve.P_256).keyID("kid-2").generate();
        when(keyService.publicJwks()).thenReturn(new JWKSet(List.of(signingKey.toPublicJWK(), nextKey.toPublicJWK())));
        SignedJWT jwt = new SignedJWT(header(JWSAlgorithm.ES256, "kid-2", "at+jwt"), claims(builder -> { }));
        jwt.sign(new ECDSASigner(nextKey));

        clock.advance(Duration.ofSeconds(6));

        assertThat(movable.verify(jwt.serialize())).isInstanceOf(Verified.class);
    }

    @Test
    void aKeyDeletedElsewhereStopsBeingTrustedAfterAMinute() throws Exception {
        MovableClock clock = new MovableClock(NOW);
        AccessTokenVerifier movable = new AccessTokenVerifier(new PublicKeySource(keyService, clock), revoked, consents,
                clients, agents, clock, properties());
        String token = token(claims -> { });
        assertThat(movable.verify(token)).isInstanceOf(Verified.class);
        // Another instance deletes the (retired) key.
        when(keyService.publicJwks()).thenReturn(new JWKSet(List.of()));

        clock.advance(Duration.ofSeconds(59));
        assertThat(movable.verify(token)).as("still the copy in memory").isInstanceOf(Verified.class);

        clock.advance(Duration.ofSeconds(2));
        assertThat(movable.verify(token)).isInstanceOf(Rejected.class);
    }

    /** A clock a test can move forward. */
    private static final class MovableClock extends Clock {

        private Instant now;

        MovableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    @Test
    void aWrongIssuerIsRefused() throws Exception {
        assertRejected(token(builder -> builder.issuer("https://evil.example")));
    }

    @Test
    void anExpiredTokenIsRefused() throws Exception {
        String token = token(claims -> { });

        assertThat(verifierAt(NOW.plus(Duration.ofMinutes(15)).plusSeconds(31)).verify(token))
                .isInstanceOf(Rejected.class);
        assertThat(verifierAt(NOW.plus(Duration.ofMinutes(15)).plusSeconds(29)).verify(token))
                .as("within the 30 s clock skew")
                .isInstanceOf(Verified.class);
    }

    @Test
    void aTokenIssuedInTheFutureIsRefused() throws Exception {
        assertRejected(token(builder -> builder.issueTime(Date.from(NOW.plusSeconds(120)))
                .expirationTime(Date.from(NOW.plusSeconds(1000)))));
    }

    @Test
    void anIdTokenIsNotAnAccessToken() throws Exception {
        assertRejected(sign(header(JWSAlgorithm.ES256, "kid-1", "JWT"), claims(builder -> { })));
        assertRejected(sign(header(JWSAlgorithm.ES256, "kid-1", null), claims(builder -> { })));
    }

    @Test
    void theLongTypeNameIsAccepted() throws Exception {
        assertThat(verifier.verify(sign(header(JWSAlgorithm.ES256, "kid-1", "application/at+jwt"),
                claims(builder -> { })))).isInstanceOf(Verified.class);
    }

    @Test
    void requiredClaimsMustBePresent() throws Exception {
        assertRejected(token(builder -> builder.claim("client_id", null)));
        assertRejected(token(builder -> builder.claim("scope", null)));
        assertRejected(token(builder -> builder.jwtID(null)));
        assertRejected(token(builder -> builder.subject(null)));
    }

    @Test
    void singleUseIsReadAndMustBeABoolean() throws Exception {
        assertThat(verifier.verify(token(builder -> builder.claim("single_use", true))))
                .isInstanceOfSatisfying(Verified.class, verified -> assertThat(verified.token().singleUse()).isTrue());
        assertThat(verifier.verify(token(builder -> { })))
                .isInstanceOfSatisfying(Verified.class, verified -> assertThat(verified.token().singleUse()).isFalse());
        assertRejected(token(builder -> builder.claim("single_use", "true")));
        assertRejected(token(builder -> builder.claim("single_use", 1)));
    }

    @Test
    void aScopeThatIsNotTextIsRefused() throws Exception {
        assertRejected(token(builder -> builder.claim("scope", 42)));
    }

    @Test
    void anOversizedTokenIsRefusedBeforeParsing() {
        assertThat(verifier.verify("x".repeat(AccessTokenVerifier.MAX_TOKEN_LENGTH + 1)))
                .isEqualTo(new Rejected("token too long"));
        assertThat(verifier.verify("")).isInstanceOf(Rejected.class);
        assertThat(verifier.verify(null)).isInstanceOf(Rejected.class);
        assertThat(verifier.verify("not.a.jwt")).isInstanceOf(Rejected.class);
    }

    @Test
    void anAgentsTokenNeedsTheNumberTheAgentHasNow() throws Exception {
        Agent agent = mock(Agent.class);
        when(agent.getAuthGeneration()).thenReturn(3L);
        when(agent.getStatus()).thenReturn(AgentStatus.ACTIVE);
        when(agents.agentOf("test-app")).thenReturn(Optional.of(agent));

        assertThat(verifier.verify(token(claims -> claims.claim("gen", 3)))).isInstanceOf(Verified.class);
        assertRejectedAsGenuine(token(claims -> claims.claim("gen", 2)), "old_agent_token");
        assertRejectedAsGenuine(token(claims -> claims.claim("gen", 4)), "old_agent_token");
        // From version 1.0: no number at all.
        assertRejectedAsGenuine(token(claims -> { }), "old_agent_token");
        assertRejected(token(claims -> claims.claim("gen", "3")));

        when(agent.getStatus()).thenReturn(AgentStatus.SUSPENDED);
        assertRejectedAsGenuine(token(claims -> claims.claim("gen", 2)), "agent_not_active");
    }

    @Test
    void anExpectedAudienceIsEnforced() throws Exception {
        String token = token(claims -> { });

        assertThat(verifier.verify(token, "test-app")).isInstanceOf(Verified.class);
        assertThat(verifier.verify(token, "medibot-api")).isInstanceOf(Rejected.class);
    }

    private AccessTokenVerifier verifierAt(Instant now) {
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        return new AccessTokenVerifier(new PublicKeySource(keyService, clock), revoked, consents, clients, agents,
                clock, properties());
    }

    /** Refused, but the log can say whose token it was. */
    private void assertRejectedAsGenuine(String token, String reason) {
        assertThat(verifier.verify(token)).isInstanceOfSatisfying(Rejected.class, rejected -> {
            assertThat(rejected.reason()).isEqualTo(reason);
            assertThat(rejected.token().clientId()).isEqualTo("test-app");
        });
    }

    private void assertRejected(String token) {
        assertThat(verifier.verify(token)).isInstanceOfSatisfying(Rejected.class,
                // Nothing in a token that AgentPass did not make may ever be believed.
                rejected -> assertThat(rejected.token()).isNull());
    }

    private String token(Consumer<JWTClaimsSet.Builder> change) throws Exception {
        return sign(header(JWSAlgorithm.ES256, "kid-1", "at+jwt"), claims(change));
    }

    private String sign(JWSHeader header, JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(header, claims);
        jwt.sign(new ECDSASigner(signingKey));
        return jwt.serialize();
    }

    private static JWSHeader header(JWSAlgorithm alg, String kid, String type) {
        JWSHeader.Builder builder = new JWSHeader.Builder(alg).keyID(kid);
        if (type != null) {
            builder.type(new JOSEObjectType(type));
        }
        return builder.build();
    }

    private static JWTClaimsSet claims(Consumer<JWTClaimsSet.Builder> change) {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject("user-1")
                .audience("test-app")
                .claim("client_id", "test-app")
                .claim("scope", "openid email")
                .issueTime(Date.from(NOW))
                .expirationTime(Date.from(NOW.plus(Duration.ofMinutes(15))))
                .jwtID("jti-1");
        change.accept(builder);
        return builder.build();
    }

    private static AgentPassProperties properties() {
        return new AgentPassProperties(ISSUER, Duration.ofMinutes(15), Duration.ofMinutes(15), Duration.ofDays(30),
                Duration.ofSeconds(60), Duration.ofMinutes(2),
                new AgentPassProperties.LoginRateLimit(5, 20, Duration.ofMinutes(15)),
                new MasterKey(Base64.getEncoder().encodeToString(new byte[32])), List.of(),
                new WebAuthnSettings("localhost", "AgentPass", List.of("http://localhost:8080"), Duration.ofMinutes(10),
                        10, Duration.ofMinutes(5)));
    }
}
