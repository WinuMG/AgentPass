package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code /authorize} → login → consent → one-time code, against real PostgreSQL and Redis (FR-02, Days 4–5).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "agentpass.authorization-code-ttl=2s")
@AutoConfigureMockMvc
class AuthorizeFlowTest {

    private static final String CALLBACK = "http://localhost:3000/callback";
    private static final String CHALLENGE = AuthorizeRequestValidatorTest.CHALLENGE;
    private static final String PASSWORD = "correct horse battery";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AppConsentStore consents;

    @Autowired
    private AuthorizationCodeStore codes;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private JsonMapper json;

    private String clientId;
    private User user;

    @BeforeEach
    void registerAppAndUser() {
        clientId = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(clientId, "Test App", ClientSecrets.hash("test-secret"),
                List.of(CALLBACK),
                List.of("openid", "profile", "email", "doctors:read"),
                List.of("authorization_code", "refresh_token")));
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", PASSWORD);
    }

    // Day 4: the request is checked before anything else

    @Test
    void unknownAppGetsOurErrorPageNotARedirectToTheApp() throws Exception {
        mvc.perform(get("/authorize").queryParam("response_type", "code").queryParam("client_id", "no-such-app")
                        .queryParam("redirect_uri", "https://evil.example/steal"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/oauth/error?reason=UNKNOWN_CLIENT"));
    }

    @Test
    void oneLetterChangedInTheRedirectUriShowsOurErrorPage() throws Exception {
        authorize(new MockHttpSession(), "openid email", "http://localhost:3000/callbacK")
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/oauth/error?reason=INVALID_REDIRECT_URI"));
    }

    @Test
    void errorPageIsAReactPage() throws Exception {
        mvc.perform(get("/oauth/error").queryParam("reason", "UNKNOWN_CLIENT")).andExpect(status().isOk());
    }

    @Test
    void otherErrorsGoBackToTheAppWithTheState() throws Exception {
        String location = mvc.perform(get("/authorize").queryParam("response_type", "token")
                        .queryParam("client_id", clientId).queryParam("redirect_uri", CALLBACK)
                        .queryParam("state", "xyz"))
                .andExpect(status().isFound())
                .andReturn().getResponse().getHeader("Location");

        assertThat(location).startsWith(CALLBACK + "?error=unsupported_response_type&")
                .endsWith("&state=xyz&iss=http%3A%2F%2Flocalhost%3A8080");
    }

    // Day 5: login

    @Test
    void loggedOutUserIsSentToLoginAndComesBackAfterwards() throws Exception {
        MockHttpSession session = new MockHttpSession();

        String authorizePath = authorize(session, "openid email", CALLBACK)
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/login"))
                .andReturn().getRequest().getQueryString();

        String saved = (String) session.getAttribute(SessionKeys.CONTINUE);
        assertThat(saved).isEqualTo("/authorize?" + authorizePath);

        login(session)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.next").value(saved));
        assertThat(session.getAttribute(SessionKeys.CONTINUE)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://evil.example", "//evil.example/authorize", "/authorizeX", "/account?x=/authorize"})
    void loginNeverGoesToAnyOtherSavedAddress(String saved) throws Exception {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.CONTINUE, saved);

        login(session).andExpect(jsonPath("$.next").value("/account"));
    }

    // Day 5: consent

    @Test
    void firstVisitAsksForConsent() throws Exception {
        MockHttpSession session = loggedIn();

        authorize(session, "openid email", CALLBACK)
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/consent"));

        mvc.perform(get("/api/consent").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clientName").value("Test App"))
                .andExpect(jsonPath("$.requestId").isNotEmpty())
                .andExpect(jsonPath("$.scopes[0].name").value("openid"))
                .andExpect(jsonPath("$.scopes[1].description").value("See your email address"));
    }

    @Test
    void consentPageNeedsALogin() throws Exception {
        mvc.perform(get("/api/consent")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("not_logged_in"));
    }

    @Test
    void consentPageWithoutARequestSaysSo() throws Exception {
        mvc.perform(get("/api/consent").session(loggedIn())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("no_pending_request"));
    }

    @Test
    void denySendsAccessDeniedWithTheState() throws Exception {
        MockHttpSession session = loggedIn();
        String requestId = startConsent(session, "openid email");

        String redirect = decide(session, requestId, "deny").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(JsonPath.<String>read(redirect, "$.redirect")).isEqualTo(
                CALLBACK + "?error=access_denied&error_description=The+user+denied+the+request&state=xyz"
                        + "&iss=http%3A%2F%2Flocalhost%3A8080");
        assertThat(consents.grantedScopes(user.getId(), clientId)).isEmpty();
    }

    @Test
    void allowIssuesAOneTimeCodeInRedisThatExpires() throws Exception {
        MockHttpSession session = loggedIn();
        String requestId = startConsent(session, "openid email");

        String redirect = JsonPath.read(decide(session, requestId, "allow").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.redirect");

        assertThat(redirect).startsWith(CALLBACK + "?code=").endsWith("&state=xyz&iss=http%3A%2F%2Flocalhost%3A8080");
        String code = queryParam(redirect, "code");
        assertThat(code).matches("[A-Za-z0-9_-]{43}");

        String key = AuthorizationCodeStore.redisKey(code);
        assertThat(redis.hasKey(AuthorizationCodeStore.KEY_PREFIX + code)).as("only the code's hash is stored")
                .isFalse();
        AuthorizationCode saved = json.readValue(redis.opsForValue().get(key), AuthorizationCode.class);
        assertThat(saved.clientId()).isEqualTo(clientId);
        assertThat(saved.userId()).isEqualTo(user.getId());
        assertThat(saved.scopes()).containsExactly("openid", "email");
        assertThat(saved.redirectUri()).isEqualTo(CALLBACK);
        assertThat(saved.codeChallenge()).isEqualTo(CHALLENGE);
        assertThat(saved.nonce()).isEqualTo("n-1");
        assertThat(saved.authTime()).isEqualTo(session.getAttribute(SessionKeys.AUTH_TIME));
        assertThat(redis.getExpire(key)).isPositive();

        await().atMost(Duration.ofSeconds(10)).until(() -> !Boolean.TRUE.equals(redis.hasKey(key)));
    }

    @Test
    void aCodeCanBeUsedOnlyOnce() throws Exception {
        MockHttpSession session = loggedIn();
        String requestId = startConsent(session, "openid email");
        String redirect = JsonPath.read(decide(session, requestId, "allow")
                .andReturn().getResponse().getContentAsString(), "$.redirect");
        String code = queryParam(redirect, "code");

        assertThat(codes.consume(code)).isPresent();
        assertThat(codes.consume(code)).isEmpty();
    }

    @Test
    void secondVisitWithTheSameScopesSkipsTheConsentPage() throws Exception {
        MockHttpSession session = loggedIn();
        decide(session, startConsent(session, "openid email"), "allow").andExpect(status().isOk());

        String location = authorize(session, "email", CALLBACK)
                .andExpect(status().isFound())
                .andReturn().getResponse().getHeader("Location");

        assertThat(location).startsWith(CALLBACK + "?code=").endsWith("&state=xyz&iss=http%3A%2F%2Flocalhost%3A8080");
    }

    @Test
    void aNewScopeAsksAgainAndIsAddedToTheSavedOnes() throws Exception {
        MockHttpSession session = loggedIn();
        decide(session, startConsent(session, "openid email"), "allow").andExpect(status().isOk());

        authorize(session, "openid email profile", CALLBACK)
                .andExpect(header().string("Location", "/consent"));
        decide(session, currentRequestId(session), "allow").andExpect(status().isOk());

        assertThat(consents.grantedScopes(user.getId(), clientId)).containsExactlyInAnyOrder(
                "openid", "email", "profile");
    }

    @Test
    void consentAnswerNeedsTheCsrfToken() throws Exception {
        MockHttpSession session = loggedIn();
        String requestId = startConsent(session, "openid email");

        mvc.perform(post("/api/consent").session(session).contentType(MediaType.APPLICATION_JSON)
                        .content(body(requestId, "allow")))
                .andExpect(status().isForbidden());
    }

    @Test
    void anAnswerCannotBeReplayed() throws Exception {
        MockHttpSession session = loggedIn();
        String requestId = startConsent(session, "openid email");
        decide(session, requestId, "allow").andExpect(status().isOk());

        decide(session, requestId, "allow")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("no_pending_request"));
    }

    @Test
    void anAnswerForAnOlderRequestIsRefused() throws Exception {
        MockHttpSession session = loggedIn();
        String first = startConsent(session, "openid email");
        startConsent(session, "openid profile");

        decide(session, first, "allow")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("consent_changed"));
    }

    @Test
    void anUnknownDecisionIsRefused() throws Exception {
        MockHttpSession session = loggedIn();
        String requestId = startConsent(session, "openid email");

        decide(session, requestId, "maybe")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_decision"));
        // The request is still waiting for a real answer.
        decide(session, requestId, "allow").andExpect(status().isOk());
    }

    private ResultActions authorize(MockHttpSession session, String scope, String redirectUri) throws Exception {
        return mvc.perform(get("/authorize").session(session)
                .queryParam("response_type", "code")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", redirectUri)
                .queryParam("scope", scope)
                .queryParam("state", "xyz")
                .queryParam("code_challenge", CHALLENGE)
                .queryParam("code_challenge_method", "S256")
                .queryParam("nonce", "n-1"));
    }

    /** Runs /authorize up to the consent page and returns the id the page would send back. */
    private String startConsent(MockHttpSession session, String scope) throws Exception {
        authorize(session, scope, CALLBACK).andExpect(header().string("Location", "/consent"));
        return currentRequestId(session);
    }

    private String currentRequestId(MockHttpSession session) throws Exception {
        String view = mvc.perform(get("/api/consent").session(session))
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(view, "$.requestId");
    }

    private ResultActions decide(MockHttpSession session, String requestId, String decision) throws Exception {
        return mvc.perform(post("/api/consent").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(requestId, decision)));
    }

    private ResultActions login(MockHttpSession session) throws Exception {
        return mvc.perform(post("/api/auth/login").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "password": "%s"}""".formatted(user.getEmail(), PASSWORD)));
    }

    private MockHttpSession loggedIn() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now().truncatedTo(ChronoUnit.MILLIS));
        session.setAttribute(SessionKeys.LOGIN_METHOD, "password");
        return session;
    }

    private static String body(String requestId, String decision) {
        return """
                {"requestId": "%s", "decision": "%s"}""".formatted(requestId, decision);
    }

    private static String queryParam(String url, String name) {
        return UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst(name);
    }
}
