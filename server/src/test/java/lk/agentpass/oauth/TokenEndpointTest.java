package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.keys.KeyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
 * {@code POST /token} with the authorization code grant, after a real {@code /authorize} (FR-02, FR-03, Day 7).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "agentpass.authorization-code-ttl=3s")
@AutoConfigureMockMvc
class TokenEndpointTest {

    private static final String CALLBACK = "http://localhost:3000/callback";
    private static final String SECRET_A = "secret-a";
    private static final String SECRET_B = "secret-b";
    private static final String ODD_SECRET = "p@ss:w rd+/ü";
    private static final List<String> SCOPES = List.of("openid", "email");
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
    private KeyService keyService;

    @Autowired
    private StringRedisTemplate redis;

    private User user;
    private MockHttpSession session;
    private Instant authTime;
    private String appA;
    private String appB;

    @BeforeEach
    void setUp() {
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        authTime = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, authTime);
        appA = confidentialApp(SECRET_A);
        appB = confidentialApp(SECRET_B);
    }

    @Test
    void rightCodeAndVerifierGiveASignedAccessToken() throws Exception {
        String verifier = newVerifier();
        String code = code(appA, verifier);

        String body = mvc.perform(tokenRequest(code, verifier).with(httpBasic(appA, SECRET_A)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE))
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.expires_in").value(900))
                .andExpect(jsonPath("$.scope").value("openid email"))
                .andReturn().getResponse().getContentAsString();

        SignedJWT jwt = SignedJWT.parse(JsonPath.<String>read(body, "$.access_token"));
        JWKSet published = JWKSet.parse(mvc.perform(get("/jwks.json")).andReturn().getResponse().getContentAsString());
        ECKey publicKey = (ECKey) published.getKeyByKeyId(jwt.getHeader().getKeyID());
        assertThat(jwt.verify(new ECDSAVerifier(publicKey))).isTrue();

        assertThat(jwt.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.ES256);
        assertThat(jwt.getHeader().getKeyID()).isEqualTo(keyService.activeSigningKey().getKeyID());
        assertThat(jwt.getHeader().getType()).isEqualTo(new JOSEObjectType("at+jwt"));

        JWTClaimsSet claims = jwt.getJWTClaimsSet();
        assertThat(claims.getIssuer()).isEqualTo("http://localhost:8080");
        assertThat(claims.getSubject()).isEqualTo(user.getId().toString());
        assertThat(claims.getAudience()).containsExactly(appA);
        assertThat(claims.getStringClaim("client_id")).isEqualTo(appA);
        assertThat(claims.getStringClaim("scope")).isEqualTo("openid email");
        assertThat(claims.getJWTID()).isNotBlank();
        assertThat(claims.getLongClaim("auth_time")).isEqualTo(authTime.getEpochSecond());
        assertThat(Duration.between(claims.getIssueTime().toInstant(), claims.getExpirationTime().toInstant()))
                .isEqualTo(Duration.ofMinutes(15));
        assertThat(claims.getIssueTime().toInstant()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void formSecretWorksToo() throws Exception {
        String verifier = newVerifier();
        String code = code(appA, verifier);

        mvc.perform(tokenRequest(code, verifier).formField("client_id", appA).formField("client_secret", SECRET_A))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").isNotEmpty());
    }

    @Test
    void urlEncodedBasicCredentialsWork() throws Exception {
        String app = confidentialApp(ODD_SECRET);
        String verifier = newVerifier();
        String code = code(app, verifier);
        String credentials = URLEncoder.encode(app, StandardCharsets.UTF_8) + ":"
                + URLEncoder.encode(ODD_SECRET, StandardCharsets.UTF_8);

        mvc.perform(tokenRequest(code, verifier).header(HttpHeaders.AUTHORIZATION,
                        "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isOk());
    }

    @Test
    void publicClientUsesPkceAlone() throws Exception {
        String app = "spa-" + UUID.randomUUID();
        clients.save(Client.publicClient(app, "SPA", List.of(CALLBACK), SCOPES, List.of("authorization_code")));
        String verifier = newVerifier();
        String code = code(app, verifier);

        mvc.perform(tokenRequest(code, verifier).formField("client_id", app))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").isNotEmpty());
    }

    // The code

    @Test
    void aCodeWorksOnlyOnce() throws Exception {
        String verifier = newVerifier();
        String code = code(appA, verifier);
        mvc.perform(tokenRequest(code, verifier).with(httpBasic(appA, SECRET_A))).andExpect(status().isOk());

        refused(mvc.perform(tokenRequest(code, verifier).with(httpBasic(appA, SECRET_A))), 400, "invalid_grant");
    }

    @Test
    void wrongVerifierIsRefusedAndBurnsTheCode() throws Exception {
        String verifier = newVerifier();
        String code = code(appA, verifier);

        refused(mvc.perform(tokenRequest(code, newVerifier()).with(httpBasic(appA, SECRET_A))), 400, "invalid_grant");
        refused(mvc.perform(tokenRequest(code, verifier).with(httpBasic(appA, SECRET_A))), 400, "invalid_grant");
    }

    @Test
    void aCodeIssuedWithPkceNeedsItsVerifierAndIsBurnedWithout() throws Exception {
        String verifier = newVerifier();
        String code = code(appA, verifier);
        MockHttpServletRequestBuilder withoutVerifier = post("/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "authorization_code")
                .formField("code", code)
                .formField("redirect_uri", CALLBACK)
                .with(httpBasic(appA, SECRET_A));

        refused(mvc.perform(withoutVerifier), 400, "invalid_grant");
        refused(mvc.perform(tokenRequest(code, verifier).with(httpBasic(appA, SECRET_A))), 400, "invalid_grant");
    }

    @Test
    void expiredCodeIsRefused() throws Exception {
        String verifier = newVerifier();
        String code = code(appA, verifier);

        await().atMost(Duration.ofSeconds(15))
                .until(() -> !Boolean.TRUE.equals(redis.hasKey(AuthorizationCodeStore.KEY_PREFIX + code)));

        refused(mvc.perform(tokenRequest(code, verifier).with(httpBasic(appA, SECRET_A))), 400, "invalid_grant");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:3000/callback/", "http://localhost:3000/other", "https://localhost:3000/callback"})
    void differentRedirectUriIsRefused(String redirectUri) throws Exception {
        String verifier = newVerifier();
        String code = code(appA, verifier);

        refused(mvc.perform(post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "authorization_code")
                        .formField("code", code)
                        .formField("redirect_uri", redirectUri)
                        .formField("code_verifier", verifier)
                        .with(httpBasic(appA, SECRET_A))),
                400, "invalid_grant");
    }

    @Test
    void aCodeOfAppAIsUselessForAppB() throws Exception {
        String verifier = newVerifier();
        String code = code(appA, verifier);

        refused(mvc.perform(tokenRequest(code, verifier).with(httpBasic(appB, SECRET_B))), 400, "invalid_grant");
    }

    @Test
    void unknownCodeIsRefused() throws Exception {
        refused(mvc.perform(tokenRequest("no-such-code", newVerifier()).with(httpBasic(appA, SECRET_A))),
                400, "invalid_grant");
    }

    // The client

    @Test
    void wrongSecretAndUnknownClientGetTheSameAnswer() throws Exception {
        String verifier = newVerifier();
        String code = code(appA, verifier);

        String wrongSecret = refused(mvc.perform(tokenRequest(code, verifier).with(httpBasic(appA, "wrong")))
                        .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"agentpass\"")),
                401, "invalid_client");
        String unknownClient = refused(mvc.perform(tokenRequest(code, verifier).with(httpBasic("nobody", SECRET_A)))
                        .andExpect(header().exists(HttpHeaders.WWW_AUTHENTICATE)),
                401, "invalid_client");

        assertThat(unknownClient).isEqualTo(wrongSecret);
        // The code was not touched: client authentication comes first.
        mvc.perform(tokenRequest(code, verifier).with(httpBasic(appA, SECRET_A))).andExpect(status().isOk());
    }

    @Test
    void wrongFormSecretHasNoBasicChallenge() throws Exception {
        refused(mvc.perform(tokenRequest("x", newVerifier())
                        .formField("client_id", appA).formField("client_secret", "wrong"))
                        .andExpect(header().doesNotExist(HttpHeaders.WWW_AUTHENTICATE)),
                401, "invalid_client");
    }

    @Test
    void credentialsInHeaderAndFormAreRefused() throws Exception {
        refused(mvc.perform(tokenRequest("x", newVerifier()).with(httpBasic(appA, SECRET_A))
                .formField("client_secret", SECRET_A)), 400, "invalid_request");
    }

    @Test
    void clientWithoutTheCodeGrantIsRefused() throws Exception {
        String app = "machine-" + UUID.randomUUID();
        clients.save(Client.confidential(app, "Machine", ClientSecrets.hash("m"), List.of(CALLBACK), SCOPES,
                List.of("client_credentials")));

        refused(mvc.perform(tokenRequest("x", newVerifier()).with(httpBasic(app, "m"))), 400, "unauthorized_client");
    }

    // The request

    @ParameterizedTest
    @ValueSource(strings = {"code", "redirect_uri"})
    void missingParameterIsInvalidRequest(String missing) throws Exception {
        MockHttpServletRequestBuilder request = post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "authorization_code").with(httpBasic(appA, SECRET_A));
        for (String name : List.of("code", "redirect_uri", "code_verifier")) {
            if (!name.equals(missing)) {
                request.formField(name, name.equals("redirect_uri") ? CALLBACK : newVerifier());
            }
        }

        refused(mvc.perform(request), 400, "invalid_request");
    }

    @ParameterizedTest
    @ValueSource(strings = {"too-short", "has spaces in it but is long enough to pass the length check ok", ""})
    void malformedVerifierIsInvalidRequest(String verifier) throws Exception {
        refused(mvc.perform(tokenRequest("x", verifier).with(httpBasic(appA, SECRET_A))), 400, "invalid_request");
    }

    @ParameterizedTest
    @ValueSource(strings = {"password", "implicit"})
    void otherGrantTypesAreUnsupported(String grantType) throws Exception {
        refused(mvc.perform(post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", grantType).with(httpBasic(appA, SECRET_A))), 400, "unsupported_grant_type");
    }

    @ParameterizedTest
    @ValueSource(strings = {"urn:openid:params:grant-type:ciba", "urn:ietf:params:oauth:grant-type:token-exchange"})
    void agentGrantsAreRefusedToAnApp(String grantType) throws Exception {
        // Supported by the server, but only AI agents are ever registered with them.
        refused(mvc.perform(post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", grantType).with(httpBasic(appA, SECRET_A))), 400, "unauthorized_client");
    }

    @Test
    void missingGrantTypeIsInvalidRequest() throws Exception {
        refused(mvc.perform(post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("code", "x").with(httpBasic(appA, SECRET_A))), 400, "invalid_request");
    }

    @Test
    void repeatedParameterIsInvalidRequest() throws Exception {
        refused(mvc.perform(tokenRequest("x", newVerifier()).formField("code", "y").with(httpBasic(appA, SECRET_A))),
                400, "invalid_request");
    }

    @Test
    void parametersInTheUrlAreRefused() throws Exception {
        String verifier = newVerifier();
        String code = code(appA, verifier);

        refused(mvc.perform(post("/token").queryParam("code", code).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "authorization_code").formField("redirect_uri", CALLBACK)
                .formField("code_verifier", verifier).with(httpBasic(appA, SECRET_A))), 400, "invalid_request");
    }

    @Test
    void jsonBodyIsRefused() throws Exception {
        String verifier = newVerifier();
        String code = code(appA, verifier);

        String body = mvc.perform(post("/token").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"grant_type":"authorization_code","code":"%s","redirect_uri":"%s",\
                                "code_verifier":"%s"}""".formatted(code, CALLBACK, verifier))
                        .with(httpBasic(appA, SECRET_A)))
                .andExpect(status().isUnsupportedMediaType())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("access_token");
    }

    @Test
    void answersSpringGivesBeforeTheEndpointRunsAreNotCachedEither() throws Exception {
        // A 405 or 415 never reaches TokenController; Spring Security's default headers still forbid caching.
        mvc.perform(get("/token"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL,
                        containsString("no-store")));
        mvc.perform(post("/token").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL,
                        containsString("no-store")));
    }

    // CSRF is off for /token only

    @Test
    void tokenNeedsNoCsrfTokenButThePageApiStillDoes() throws Exception {
        String verifier = newVerifier();
        mvc.perform(tokenRequest(code(appA, verifier), verifier).with(httpBasic(appA, SECRET_A)))
                .andExpect(status().isOk());

        mvc.perform(post("/api/consent").session(session).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"x\",\"decision\":\"allow\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/logout")).andExpect(status().isForbidden());
    }

    // Helpers

    /** Registers a confidential app the user has already allowed, so /authorize answers with a code at once. */
    private String confidentialApp(String secret) {
        String id = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(id, "App", ClientSecrets.hash(secret), List.of(CALLBACK), SCOPES,
                List.of("authorization_code", "refresh_token")));
        return id;
    }

    /** A real code from /authorize for this app and verifier. */
    private String code(String clientId, String verifier) throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);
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
        assertThat(location).startsWith(CALLBACK + "?code=");
        return UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("code");
    }

    private static MockHttpServletRequestBuilder tokenRequest(String code, String verifier) {
        return post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "authorization_code")
                .formField("code", code)
                .formField("redirect_uri", CALLBACK)
                .formField("code_verifier", verifier);
    }

    /** Checks an OAuth error answer and returns its body. */
    private static String refused(ResultActions result, int status, String error) throws Exception {
        return result
                .andExpect(status().is(status))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
                .andExpect(jsonPath("$.error").value(error))
                .andExpect(jsonPath("$.error_description").isNotEmpty())
                .andExpect(jsonPath("$.access_token").doesNotExist())
                .andReturn().getResponse().getContentAsString();
    }

    private static String newVerifier() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String challenge(String verifier) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    }
}
