package lk.agentpass.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.delegation.AgentFixture;
import lk.agentpass.oauth.AccessTokenVerification.Rejected;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import lk.agentpass.oauth.AccessTokenVerifier;
import lk.agentpass.oauth.AppConsentStore;
import lk.agentpass.oauth.AuthorizationCodeStore;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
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
 * The security checklist (documentation Section 11.3) and the extra checks of Day 56, each tried the way an attacker
 * would: through HTTP, against the whole running application. Deeper tests of each defence are listed next to it in
 * docs/threat-model.md.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class SecurityChecklistTest {

    private static final String CALLBACK = "http://localhost:3000/callback";
    private static final String SECRET = "app-secret";
    private static final String PASSWORD = "correct horse battery";
    private static final List<String> SCOPES = List.of("openid", "email");
    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private AppConsentStore consents;

    @Autowired
    private AgentService agentService;

    @Autowired
    private AccessTokenVerifier verifier;

    @Autowired
    private StringRedisTemplate redis;

    private User user;
    private MockHttpSession session;
    private String app;

    @BeforeEach
    void setUp() {
        Set<String> counters = redis.keys("login-fail:*");
        if (counters != null && !counters.isEmpty()) {
            redis.delete(counters);
        }
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", PASSWORD);
        session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now().truncatedTo(ChronoUnit.SECONDS));
        app = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(app, "App", ClientSecrets.hash(SECRET), List.of(CALLBACK), SCOPES,
                List.of("authorization_code", "refresh_token")));
        consents.grant(user.getId(), app, SCOPES);
    }

    // The documentation's checklist (Section 11.3)

    @Test
    void aLoginCodeWorksOnceAndNotAfterSixtySeconds() throws Exception {
        String verifier = verifier();
        String code = code(verifier);
        token(code, verifier).andExpect(status().isOk());
        refused(token(code, verifier), "invalid_grant");

        String verifier2 = verifier();
        String code2 = code(verifier2);
        String key = AuthorizationCodeStore.redisKey(code2);
        assertThat(redis.getExpire(key)).as("a code lives 60 seconds at most").isBetween(1L, 60L);
        // Let the 60 seconds pass (Redis deletes the code by itself).
        redis.expire(key, Duration.ofSeconds(1));
        await().atMost(Duration.ofSeconds(10)).until(() -> !Boolean.TRUE.equals(redis.hasKey(key)));
        refused(token(code2, verifier2), "invalid_grant");
    }

    @Test
    void aWrongCodeVerifierIsRefused() throws Exception {
        String verifier = verifier();
        String code = code(verifier);

        refused(token(code, verifier()), "invalid_grant");
        // The attempt burned the code: the thief cannot try again, and neither can the real app.
        refused(token(code, verifier), "invalid_grant");
    }

    @Test
    void aRedirectUriThatIsNotAnExactMatchIsRefused() throws Exception {
        for (String almost : List.of(CALLBACK + "/", CALLBACK + "X", "https://localhost:3000/callback",
                "http://localhost:3000/callback?next=https://evil.example", "https://evil.example/callback")) {
            authorize(almost, challenge(verifier()))
                    .andExpect(status().isFound())
                    .andExpect(header().string(HttpHeaders.LOCATION, "/oauth/error?reason=INVALID_REDIRECT_URI"));
        }
        // At /token too: the code is bound to the exact address it was sent to.
        String verifier = verifier();
        String code = code(verifier);
        refused(mvc.perform(post("/token").with(httpBasic(app, SECRET))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "authorization_code").formField("code", code)
                .formField("redirect_uri", CALLBACK + "/other").formField("code_verifier", verifier)),
                "invalid_grant");
    }

    @Test
    void anAlgNoneTokenOrAChangedPayloadIsRefused() throws Exception {
        String accessToken = JsonPath.read(tokens(), "$.access_token");
        userinfo(accessToken).andExpect(status().isOk());
        String[] parts = accessToken.split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        String morePower = encode(payload.replace("\"openid email\"", "\"openid email payments:write\""));
        assertThat(morePower).isNotEqualTo(parts[1]);

        String unsigned = encode("{\"alg\":\"none\",\"typ\":\"at+jwt\"}") + "." + parts[1] + ".";
        String changed = parts[0] + "." + morePower + "." + parts[2];

        userinfo(unsigned).andExpect(status().isUnauthorized());
        userinfo(changed).andExpect(status().isUnauthorized());
        assertThat(verifier.verify(unsigned)).isInstanceOf(Rejected.class);
        assertThat(verifier.verify(changed)).isInstanceOf(Rejected.class);
    }

    @Test
    void aReusedRefreshTokenRevokesTheWholeFamily() throws Exception {
        String first = JsonPath.read(tokens(), "$.refresh_token");
        String second = refresh(first).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String secondRefresh = JsonPath.read(second, "$.refresh_token");
        String secondAccess = JsonPath.read(second, "$.access_token");
        userinfo(secondAccess).andExpect(status().isOk());

        // An attacker replays the first refresh token, which the real app has already used.
        refused(refresh(first), "invalid_grant");

        // The whole family is gone: the newest refresh token and the access token issued with it stop too.
        refused(refresh(secondRefresh), "invalid_grant");
        userinfo(secondAccess).andExpect(status().isUnauthorized());
    }

    @Test
    void anAgentAskingForUnconsentedScopesIsRefused() throws Exception {
        AgentFixture fixture = new AgentFixture(mvc, agentService);
        User owner = signupService.signup("owner-" + UUID.randomUUID() + "@example.com", PASSWORD);
        Registered medibot = fixture.registerMediBot(owner);
        String subject = fixture.subjectToken(AgentFixture.loggedIn(user), medibot, "openid doctors:read", "1d");
        Map<String, String> form = AgentFixture.fields(subject, fixture.actorToken(medibot));
        form.put("scope", "doctors:read medicine:order");

        fixture.exchange(medibot, form)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_scope"))
                .andExpect(jsonPath("$.access_token").doesNotExist());
    }

    @Test
    void aTokenForOneApiIsRefusedByAnother() throws Exception {
        AgentFixture fixture = new AgentFixture(mvc, agentService);
        User owner = signupService.signup("owner-" + UUID.randomUUID() + "@example.com", PASSWORD);
        Registered medibot = fixture.registerMediBot(owner);
        String subject = fixture.subjectToken(AgentFixture.loggedIn(user), medibot, "openid doctors:read", "1d");
        String forTheTools = fixture.delegatedToken(medibot, subject, "doctors:read");

        assertThat(verifier.verify(forTheTools, AgentFixture.RESOURCE)).isInstanceOf(Verified.class);
        assertThat(verifier.verify(forTheTools, "https://records.example")).isInstanceOf(Rejected.class);
        // AgentPass's own user API is another API too.
        userinfo(forTheTools).andExpect(status().is4xxClientError());
    }

    @Test
    void tooManyLoginAttemptsAreRateLimited() throws Exception {
        for (int i = 0; i < 5; i++) {
            login(new MockHttpSession(), user.getEmail(), "wrong-" + i).andExpect(status().isUnauthorized());
        }

        MockHttpSession attacker = new MockHttpSession();
        login(attacker, user.getEmail(), PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_attempts"));
        assertThat(attacker.getAttribute(SessionKeys.USER_ID)).as("even the right password logs nobody in").isNull();
    }

    // Day 56 extras

    @Test
    void aLoginWithoutTheXsrfHeaderIs403() throws Exception {
        String body = "{\"email\":\"" + user.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}";
        MockHttpSession victim = new MockHttpSession();

        mvc.perform(post("/api/auth/login").session(victim).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/login").session(victim).with(csrf().useInvalidToken())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        assertThat(victim.getAttribute(SessionKeys.USER_ID)).isNull();
    }

    @Test
    void aPlainHtmlFormPostToTheApiIs415() throws Exception {
        // A form on another site can only send form encoding; the page API reads JSON only. Even with a valid CSRF
        // token (which such a form could never have) the form is refused.
        MockHttpSession victim = new MockHttpSession();
        mvc.perform(post("/api/auth/login").session(victim).with(csrf())
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("email", user.getEmail()).formField("password", PASSWORD))
                .andExpect(status().isUnsupportedMediaType());
        assertThat(victim.getAttribute(SessionKeys.USER_ID)).isNull();
    }

    @Test
    void pagesAndApiAnswersCarryTheSecurityHeaders() throws Exception {
        for (String path : List.of("/login", "/api/auth/csrf", "/.well-known/openid-configuration")) {
            mvc.perform(get(path))
                    .andExpect(header().string("Content-Security-Policy",
                            "default-src 'self'; frame-ancestors 'none'; form-action 'self'; base-uri 'self'; "
                                    + "object-src 'none'"))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                    .andExpect(header().string("X-Frame-Options", "DENY"))
                    .andExpect(header().string("Referrer-Policy", "no-referrer"))
                    .andExpect(header().string("Cross-Origin-Opener-Policy", "same-origin"))
                    .andExpect(header().string("Cross-Origin-Resource-Policy", "same-origin"))
                    .andExpect(header().string("Permissions-Policy",
                            "camera=(), microphone=(), geolocation=(), payment=(), "
                                    + "publickey-credentials-get=(self), publickey-credentials-create=(self)"));
        }
    }

    @Test
    void tokenAnswersAreNeverCached() throws Exception {
        String verifier = verifier();
        token(code(verifier), verifier)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"));
        refused(token("no-such-code", verifier), "invalid_grant");
    }

    @Test
    void theTokenApisNeverSetACookie() throws Exception {
        String accessToken = JsonPath.read(tokens(), "$.access_token");

        // Apps and APIs use client credentials or a bearer token: no cookie of ours, not even the CSRF one.
        token("no-such-code", verifier()).andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        userinfo(accessToken).andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mvc.perform(get("/jwks.json")).andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mvc.perform(get("/.well-known/openid-configuration"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        // The pages still get their readable XSRF-TOKEN cookie: CsrfCookieTest checks that over real HTTP.
    }

    // Helpers

    private ResultActions authorize(String redirectUri, String challenge) throws Exception {
        return mvc.perform(get("/authorize").session(session)
                .queryParam("response_type", "code")
                .queryParam("client_id", app)
                .queryParam("redirect_uri", redirectUri)
                .queryParam("scope", String.join(" ", SCOPES))
                .queryParam("state", "xyz")
                .queryParam("code_challenge", challenge)
                .queryParam("code_challenge_method", "S256"));
    }

    /** A real code from /authorize. */
    private String code(String verifier) throws Exception {
        String location = authorize(CALLBACK, challenge(verifier))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(location).startsWith(CALLBACK + "?code=");
        return UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("code");
    }

    private ResultActions token(String code, String verifier) throws Exception {
        return mvc.perform(post("/token").with(httpBasic(app, SECRET))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "authorization_code")
                .formField("code", code)
                .formField("redirect_uri", CALLBACK)
                .formField("code_verifier", verifier));
    }

    /** The answer to a successful code exchange (access, ID and refresh token). */
    private String tokens() throws Exception {
        String verifier = verifier();
        return token(code(verifier), verifier).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private ResultActions refresh(String refreshToken) throws Exception {
        return mvc.perform(post("/token").with(httpBasic(app, SECRET))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "refresh_token")
                .formField("refresh_token", refreshToken));
    }

    private ResultActions userinfo(String accessToken) throws Exception {
        return mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    private ResultActions login(MockHttpSession on, String email, String password) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/auth/login").session(on).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
        return mvc.perform(request);
    }

    /** An OAuth error: the status, the code, no token, and never cached. */
    private static void refused(ResultActions result, String error) throws Exception {
        result.andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(error))
                .andExpect(jsonPath("$.access_token").doesNotExist())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"));
    }

    private static String encode(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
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
