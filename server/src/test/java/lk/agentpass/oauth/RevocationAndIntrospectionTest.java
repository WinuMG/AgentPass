package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * {@code /revoke} (RFC 7009) and {@code /introspect} (RFC 7662) against the real flow (FR-16, Day 14).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "agentpass.introspection-clients=" + RevocationAndIntrospectionTest.API)
@AutoConfigureMockMvc
class RevocationAndIntrospectionTest {

    static final String API = "api-introspector";

    private static final String CALLBACK = "http://localhost:3000/callback";
    static final String SECRET = "secret";
    private static final List<String> SCOPES = List.of("openid", "email", "doctors:read");
    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private AppConsentStore consents;

    @Autowired
    private SignupService signupService;

    @Autowired
    private RefreshTokenRepository refreshTokens;

    @Autowired
    private StringRedisTemplate redis;

    private User user;
    private MockHttpSession session;
    private String clientId;

    @BeforeEach
    void setUp() {
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now().truncatedTo(ChronoUnit.SECONDS));
        clientId = confidentialApp();
        if (!clients.existsById(API)) {
            clients.save(Client.confidential(API, "API", ClientSecrets.hash(SECRET), List.of(), List.of(),
                    List.of()));
        }
    }

    // The plan's test: active → revoke → inactive, and /userinfo refuses it

    @Test
    void aRevokedAccessTokenTurnsInactiveEverywhere() throws Exception {
        Map<String, Object> tokens = login();
        String accessToken = (String) tokens.get("access_token");
        String jti = SignedJWT.parse(accessToken).getJWTClaimsSet().getJWTID();

        introspect(accessToken)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.scope").value(String.join(" ", SCOPES)))
                .andExpect(jsonPath("$.client_id").value(clientId))
                .andExpect(jsonPath("$.sub").value(user.getId().toString()))
                .andExpect(jsonPath("$.aud").value(clientId))
                .andExpect(jsonPath("$.iss").value("http://localhost:8080"))
                .andExpect(jsonPath("$.jti").value(jti))
                .andExpect(jsonPath("$.exp").isNumber())
                .andExpect(jsonPath("$.iat").isNumber());
        userinfo(accessToken).andExpect(status().isOk());

        mvc.perform(revoke(accessToken, null).with(httpBasic(clientId, SECRET)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().string(""));

        introspect(accessToken).andExpect(content().json("{\"active\": false}", true));
        userinfo(accessToken)
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString(
                        "error=\"invalid_token\"")));
        // Kept only until the token would expire anyway (15 min + 30 s clock skew).
        Long ttl = redis.getExpire(RevokedAccessTokens.KEY_PREFIX + jti);
        assertThat(ttl).isBetween(Duration.ofMinutes(14).toSeconds(), Duration.ofMinutes(15).toSeconds() + 30);
    }

    // /revoke

    @Test
    void revokingARefreshTokenCancelsItsFamilyAndItsAccessToken() throws Exception {
        Map<String, Object> tokens = login();
        String refreshToken = (String) tokens.get("refresh_token");
        String accessToken = (String) tokens.get("access_token");
        UUID familyId = rowOf(refreshToken).getFamilyId();
        introspect(accessToken).andExpect(jsonPath("$.active").value(true));

        mvc.perform(revoke(refreshToken, "refresh_token").with(httpBasic(clientId, SECRET)))
                .andExpect(status().isOk());

        assertThat(refreshTokens.findByFamilyIdOrderByCreatedAt(familyId)).allMatch(r -> r.getRevokedAt() != null);
        // The app logged out: the access token from that login stops too, not 15 minutes later.
        introspect(accessToken).andExpect(content().json("{\"active\": false}", true));
        userinfo(accessToken).andExpect(status().isUnauthorized());
        mvc.perform(post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "refresh_token").formField("refresh_token", refreshToken)
                        .with(httpBasic(clientId, SECRET)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_grant"));
    }

    @Test
    void anAppsTokensStopWhenTheAppIsDeletedAndNeverComeBackWithANewAppOfTheSameId() throws Exception {
        String accessToken = (String) login().get("access_token");
        introspect(accessToken).andExpect(jsonPath("$.active").value(true));

        clients.deleteById(clientId);

        introspect(accessToken).andExpect(content().json("{\"active\": false}", true));
        userinfo(accessToken).andExpect(status().isUnauthorized());

        // An admin registers a new app and gives it the same id (token times are whole seconds, hence the wait).
        Thread.sleep(1100);
        clients.save(Client.confidential(clientId, "Another app", ClientSecrets.hash(SECRET), List.of(CALLBACK),
                SCOPES, List.of(GrantTypes.AUTHORIZATION_CODE)));
        introspect(accessToken).andExpect(content().json("{\"active\": false}", true));
        userinfo(accessToken).andExpect(status().isUnauthorized());
    }

    @Test
    void aWrongHintStillFindsTheToken() throws Exception {
        String refreshToken = (String) login().get("refresh_token");

        mvc.perform(revoke(refreshToken, "access_token").with(httpBasic(clientId, SECRET))).andExpect(status().isOk());

        assertThat(rowOf(refreshToken).getRevokedAt()).isNotNull();
    }

    @Test
    void unknownTokensAreAcceptedSilently() throws Exception {
        mvc.perform(revoke("no-such-token", null).with(httpBasic(clientId, SECRET)))
                .andExpect(status().isOk())
                .andExpect(content().string(""));
        mvc.perform(revoke("no-such-token", "made-up-hint").with(httpBasic(clientId, SECRET)))
                .andExpect(status().isOk());
    }

    @Test
    void anotherClientsTokensAreLeftAlone() throws Exception {
        Map<String, Object> tokens = login();
        String other = confidentialApp();

        mvc.perform(revoke((String) tokens.get("access_token"), null).with(httpBasic(other, SECRET)))
                .andExpect(status().isOk());
        mvc.perform(revoke((String) tokens.get("refresh_token"), null).with(httpBasic(other, SECRET)))
                .andExpect(status().isOk());

        introspect((String) tokens.get("access_token")).andExpect(jsonPath("$.active").value(true));
        assertThat(rowOf((String) tokens.get("refresh_token")).getRevokedAt()).isNull();
    }

    @Test
    void revokeNeedsTheClientAndAToken() throws Exception {
        mvc.perform(revoke("x", null).with(httpBasic(clientId, "wrong")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_client"));
        mvc.perform(revoke("x", null)).andExpect(status().isUnauthorized());
        mvc.perform(post("/revoke").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .with(httpBasic(clientId, SECRET)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
        mvc.perform(revoke("x", null).queryParam("token", "y").with(httpBasic(clientId, SECRET)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void publicClientMayRevokeItsOwnTokens() throws Exception {
        clientId = "spa-" + UUID.randomUUID();
        clients.save(Client.publicClient(clientId, "SPA", List.of(CALLBACK), SCOPES,
                List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN)));
        String accessToken = (String) login().get("access_token");

        mvc.perform(revoke(accessToken, null).formField("client_id", clientId)).andExpect(status().isOk());

        introspect(accessToken).andExpect(jsonPath("$.active").value(false));
    }

    // /introspect

    @Test
    void onlyTrustedConfidentialClientsMayIntrospect() throws Exception {
        String accessToken = (String) login().get("access_token");

        mvc.perform(introspectRequest(accessToken).with(httpBasic(clientId, SECRET)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("unauthorized_client"))
                .andExpect(jsonPath("$.active").doesNotExist());
        mvc.perform(introspectRequest(accessToken).with(httpBasic(API, "wrong")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_client"));
        mvc.perform(introspectRequest(accessToken)).andExpect(status().isUnauthorized());
    }

    @Test
    void anythingThatIsNotALiveAccessTokenIsInactive() throws Exception {
        Map<String, Object> tokens = login();

        introspect("garbage").andExpect(content().json("{\"active\": false}", true));
        introspect((String) tokens.get("id_token")).andExpect(content().json("{\"active\": false}", true));
        introspect((String) tokens.get("refresh_token")).andExpect(content().json("{\"active\": false}", true));
        mvc.perform(post("/introspect").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .with(httpBasic(API, SECRET)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
    }

    @Test
    void aMachineTokenIsIntrospectedWithTheClientAsSubject() throws Exception {
        String machine = "machine-" + UUID.randomUUID();
        clients.save(Client.confidential(machine, "Machine", ClientSecrets.hash(SECRET), List.of(),
                List.of("doctors:read"), List.of(GrantTypes.CLIENT_CREDENTIALS)));
        String accessToken = JsonPath.read(mvc.perform(post("/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "client_credentials").with(httpBasic(machine, SECRET)))
                .andReturn().getResponse().getContentAsString(), "$.access_token");

        introspect(accessToken)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.sub").value(machine))
                .andExpect(jsonPath("$.scope").value("doctors:read"));
    }

    @Test
    void discoveryListsBothEndpoints() throws Exception {
        mvc.perform(get("/.well-known/openid-configuration"))
                .andExpect(jsonPath("$.revocation_endpoint").value("http://localhost:8080/revoke"))
                .andExpect(jsonPath("$.introspection_endpoint").value("http://localhost:8080/introspect"));
    }

    // Helpers

    private ResultActions introspect(String token) throws Exception {
        return mvc.perform(introspectRequest(token).with(httpBasic(API, SECRET)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
    }

    private static MockHttpServletRequestBuilder introspectRequest(String token) {
        return post("/introspect").contentType(MediaType.APPLICATION_FORM_URLENCODED).formField("token", token);
    }

    private static MockHttpServletRequestBuilder revoke(String token, String hint) {
        MockHttpServletRequestBuilder request = post("/revoke").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("token", token);
        if (hint != null) {
            request.formField("token_type_hint", hint);
        }
        return request;
    }

    private ResultActions userinfo(String accessToken) throws Exception {
        return mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    private String confidentialApp() {
        String id = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(id, "App", ClientSecrets.hash(SECRET), List.of(CALLBACK), SCOPES,
                List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN)));
        return id;
    }

    /** /authorize (consent already given) → /token; returns the token answer. */
    private Map<String, Object> login() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);
        String verifier = verifier();
        String location = mvc.perform(get("/authorize").session(session)
                        .queryParam("response_type", "code")
                        .queryParam("client_id", clientId)
                        .queryParam("redirect_uri", CALLBACK)
                        .queryParam("scope", String.join(" ", SCOPES))
                        .queryParam("state", "xyz")
                        .queryParam("code_challenge", challenge(verifier))
                        .queryParam("code_challenge_method", "S256"))
                .andExpect(status().isFound())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        String code = UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("code");
        MockHttpServletRequestBuilder request = post("/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "authorization_code")
                .formField("code", code)
                .formField("redirect_uri", CALLBACK)
                .formField("code_verifier", verifier);
        Client client = clients.findById(clientId).orElseThrow();
        request = client.isConfidential() ? request.with(httpBasic(clientId, SECRET))
                : request.formField("client_id", clientId);
        String body = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$");
    }

    private RefreshToken rowOf(String plainToken) {
        String hash = ClientSecrets.hash(plainToken);
        return refreshTokens.findAll().stream().filter(row -> row.getTokenHash().equals(hash)).findFirst()
                .orElseThrow();
    }

    private static String verifier() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String challenge(String verifier) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    }
}
