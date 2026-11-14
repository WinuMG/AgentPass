package lk.agentpass.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.oauth.AppConsentStore;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * ID token, {@code /userinfo} and discovery against a real flow (FR-03, FR-04, Days 9–10).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class OidcFlowTest {

    private static final String ISSUER = "http://localhost:8080";
    private static final String CALLBACK = "http://localhost:3000/callback";
    private static final String SECRET = "secret";
    private static final String BEARER_CHALLENGE = "Bearer realm=\"agentpass\"";
    private static final String INVALID_TOKEN_CHALLENGE = "Bearer realm=\"agentpass\", error=\"invalid_token\", "
            + "error_description=\"The access token is invalid or expired\"";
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
    private UserRepository users;

    private User user;
    private Instant authTime;
    private MockHttpSession session;
    private String clientId;

    @BeforeEach
    void setUp() {
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        authTime = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, authTime);
        clientId = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(clientId, "App", ClientSecrets.hash(SECRET), List.of(CALLBACK),
                List.of("openid", "profile", "email", "doctors:read"), List.of("authorization_code")));
    }

    // ID token

    @Test
    void openidGivesASignedIdTokenWithTheNonce() throws Exception {
        Map<String, Object> tokens = login("openid email", "nonce-123");

        SignedJWT idToken = SignedJWT.parse((String) tokens.get("id_token"));
        assertThat(idToken.verify(new ECDSAVerifier(publishedKey(idToken.getHeader().getKeyID())))).isTrue();
        assertThat(idToken.getHeader().getType()).isEqualTo(JOSEObjectType.JWT);

        JWTClaimsSet claims = idToken.getJWTClaimsSet();
        assertThat(claims.getIssuer()).isEqualTo(ISSUER);
        assertThat(claims.getSubject()).isEqualTo(user.getId().toString());
        assertThat(claims.getAudience()).containsExactly(clientId);
        assertThat(claims.getLongClaim("auth_time")).isEqualTo(authTime.getEpochSecond());
        assertThat(claims.getStringClaim("nonce")).isEqualTo("nonce-123");
        assertThat(Duration.between(claims.getIssueTime().toInstant(), claims.getExpirationTime().toInstant()))
                .isEqualTo(Duration.ofMinutes(15));
        assertThat(claims.getStringClaim("at_hash")).isEqualTo(atHash((String) tokens.get("access_token")));
        assertThat(claims.getStringClaim("email")).isEqualTo(user.getEmail());
        assertThat(claims.getBooleanClaim("email_verified")).isFalse();
    }

    @Test
    void noNonceSentMeansNoNonceClaim() throws Exception {
        SignedJWT idToken = SignedJWT.parse((String) login("openid email", null).get("id_token"));

        assertThat(idToken.getJWTClaimsSet().getClaims()).doesNotContainKey("nonce");
    }

    @Test
    void emailClaimsOnlyWithTheEmailScope() throws Exception {
        SignedJWT idToken = SignedJWT.parse((String) login("openid", "n").get("id_token"));

        assertThat(idToken.getJWTClaimsSet().getClaims()).doesNotContainKeys("email", "email_verified");
    }

    @Test
    void withoutOpenidThereIsNoIdToken() throws Exception {
        Map<String, Object> tokens = login("doctors:read", null);

        assertThat(tokens).containsKey("access_token").doesNotContainKey("id_token");
    }

    // /userinfo

    @Test
    void userinfoWithAGoodTokenGivesTheEmail() throws Exception {
        String accessToken = (String) login("openid email", "n").get("access_token");

        mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andExpect(jsonPath("$.sub").value(user.getId().toString()))
                .andExpect(jsonPath("$.email").value(user.getEmail()))
                .andExpect(jsonPath("$.email_verified").value(false));
    }

    @Test
    void userinfoWithoutTheEmailScopeGivesOnlySub() throws Exception {
        String accessToken = (String) login("openid", "n").get("access_token");

        mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sub").value(user.getId().toString()))
                .andExpect(jsonPath("$.email").doesNotExist());
    }

    @Test
    void userinfoWithoutATokenAsksForOne() throws Exception {
        mvc.perform(get("/userinfo"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, BEARER_CHALLENGE));
        mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, BEARER_CHALLENGE));
    }

    @Test
    void userinfoWithAGarbageTokenIsInvalidToken() throws Exception {
        mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, INVALID_TOKEN_CHALLENGE))
                .andExpect(jsonPath("$.error").value("invalid_token"));
    }

    @Test
    void anIdTokenIsNotAcceptedAsAnAccessToken() throws Exception {
        String idToken = (String) login("openid email", "n").get("id_token");

        mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + idToken))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, INVALID_TOKEN_CHALLENGE));
    }

    @Test
    void aTokenWithoutOpenidHasInsufficientScope() throws Exception {
        String accessToken = (String) login("doctors:read", null).get("access_token");

        mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE,
                        "Bearer realm=\"agentpass\", error=\"insufficient_scope\", scope=\"openid\""));
    }

    @Test
    void aTokenInTheUrlIsNeverAccepted() throws Exception {
        String accessToken = (String) login("openid email", "n").get("access_token");

        mvc.perform(get("/userinfo").queryParam("access_token", accessToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"))
                .andExpect(jsonPath("$.sub").doesNotExist());
    }

    @Test
    void postWithAFormTokenWorksWithoutCsrf() throws Exception {
        String accessToken = (String) login("openid email", "n").get("access_token");

        mvc.perform(post("/userinfo").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("access_token", accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(user.getEmail()));
        mvc.perform(post("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk());
    }

    @Test
    void headerAndFormTokenTogetherAreRefused() throws Exception {
        String accessToken = (String) login("openid email", "n").get("access_token");

        mvc.perform(post("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).formField("access_token", accessToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
    }

    @Test
    void aTokenOfADeletedUserIsInvalid() throws Exception {
        String accessToken = (String) login("openid email", "n").get("access_token");
        users.deleteById(user.getId());

        mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, INVALID_TOKEN_CHALLENGE));
    }

    @Test
    void pagePostsStillNeedCsrf() throws Exception {
        mvc.perform(post("/api/auth/logout")).andExpect(status().isForbidden());
        mvc.perform(post("/api/consent").session(session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"requestId\":\"x\",\"decision\":\"allow\"}")).andExpect(status().isForbidden());
    }

    // CORS

    @Test
    void anotherSiteMayCallUserinfoWithoutCookies() throws Exception {
        mvc.perform(options("/userinfo")
                        .header(HttpHeaders.ORIGIN, "https://spa.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "*"))
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS));
    }

    @Test
    void thePageApiGetsNoCorsHeaders() throws Exception {
        mvc.perform(get("/api/account").header(HttpHeaders.ORIGIN, "https://evil.example"))
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    // Discovery

    @Test
    void bothDiscoveryAddressesServeTheSameDocument() throws Exception {
        String openid = mvc.perform(get("/.well-known/openid-configuration")
                        .header(HttpHeaders.ORIGIN, "https://spa.example"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=300, public"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "*"))
                .andReturn().getResponse().getContentAsString();
        String oauth = mvc.perform(get("/.well-known/oauth-authorization-server"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(oauth).isEqualTo(openid);
    }

    @Test
    void discoveryMatchesTheConfiguredIssuer() throws Exception {
        String body = mvc.perform(get("/.well-known/openid-configuration"))
                .andReturn().getResponse().getContentAsString();
        Map<String, Object> document = JsonPath.read(body, "$");

        assertThat(document.get("issuer")).isEqualTo(ISSUER);
        for (String key : List.of("authorization_endpoint", "token_endpoint", "userinfo_endpoint", "jwks_uri")) {
            assertThat((String) document.get(key)).as(key).startsWith(ISSUER + "/");
        }
        // OIDC Discovery Section 3: required for this kind of provider.
        assertThat(document).containsKeys("issuer", "authorization_endpoint", "token_endpoint", "jwks_uri",
                "response_types_supported", "subject_types_supported", "id_token_signing_alg_values_supported");
    }

    @Test
    void theHostHeaderDoesNotChangeTheDocument() throws Exception {
        String normal = mvc.perform(get("/.well-known/openid-configuration"))
                .andReturn().getResponse().getContentAsString();
        String withEvilHost = mvc.perform(get("/.well-known/openid-configuration")
                        .header(HttpHeaders.HOST, "evil.example")
                        .with(request -> {
                            request.setServerName("evil.example");
                            return request;
                        }))
                .andReturn().getResponse().getContentAsString();

        assertThat(withEvilHost).isEqualTo(normal).doesNotContain("evil.example");
    }

    @Test
    void theIssuerInDiscoveryEqualsTheIssInTokens() throws Exception {
        SignedJWT idToken = SignedJWT.parse((String) login("openid", "n").get("id_token"));
        String issuer = JsonPath.read(mvc.perform(get("/.well-known/openid-configuration"))
                .andReturn().getResponse().getContentAsString(), "$.issuer");

        assertThat(idToken.getJWTClaimsSet().getIssuer()).isEqualTo(issuer);
    }

    // Helpers

    /** /authorize (consent already given) → /token; returns the token answer. */
    private Map<String, Object> login(String scope, String nonce) throws Exception {
        consents.grant(user.getId(), clientId, Arrays.asList(scope.split(" ")));
        String verifier = verifier();
        var authorize = get("/authorize").session(session)
                .queryParam("response_type", "code")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", CALLBACK)
                .queryParam("scope", scope)
                .queryParam("state", "xyz")
                .queryParam("code_challenge", challenge(verifier))
                .queryParam("code_challenge_method", "S256");
        if (nonce != null) {
            authorize.queryParam("nonce", nonce);
        }
        String location = mvc.perform(authorize).andExpect(status().isFound())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        String code = UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("code");

        String body = mvc.perform(post("/token").with(httpBasic(clientId, SECRET))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "authorization_code")
                        .formField("code", code)
                        .formField("redirect_uri", CALLBACK)
                        .formField("code_verifier", verifier))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$");
    }

    private ECKey publishedKey(String kid) throws Exception {
        return (ECKey) JWKSet.parse(mvc.perform(get("/jwks.json")).andReturn().getResponse().getContentAsString())
                .getKeyByKeyId(kid);
    }

    private static String atHash(String accessToken) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(accessToken.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(hash, 16));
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
