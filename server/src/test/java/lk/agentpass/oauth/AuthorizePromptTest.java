package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * OpenID Connect's {@code prompt} and {@code max_age} at {@code /authorize}, and {@code POST /authorize} (Day 50,
 * OIDC Core 3.1.2.1). An app uses them to ask for a new login (before showing something sensitive), or to check
 * silently whether the user is still logged in ({@code prompt=none}) without ever showing a page.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class AuthorizePromptTest {

    private static final String CALLBACK = "http://localhost:3000/callback";
    private static final String ISS = "&iss=http%3A%2F%2Flocalhost%3A8080";
    private static final String PASSWORD = "correct horse battery";
    private static final List<String> SCOPES = List.of("openid", "email");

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

    private String clientId;
    private User user;

    @BeforeEach
    void registerAppAndUser() {
        clientId = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(clientId, "Test App", ClientSecrets.hash("test-secret"),
                List.of(CALLBACK), SCOPES, List.of("authorization_code")));
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", PASSWORD);
    }

    // prompt=none: never a page

    @Test
    void promptNoneWhenLoggedOutAnswersLoginRequiredWithTheState() throws Exception {
        MockHttpSession session = new MockHttpSession();

        assertThat(location(authorize(session).queryParam("prompt", "none")))
                .startsWith(CALLBACK + "?error=login_required&")
                .endsWith("&state=xyz" + ISS);
        assertThat(session.getAttribute(SessionKeys.CONTINUE)).isNull();
    }

    @Test
    void promptNoneWithoutConsentAnswersConsentRequired() throws Exception {
        MockHttpSession session = loggedIn(now());

        assertThat(location(authorize(session).queryParam("prompt", "none")))
                .startsWith(CALLBACK + "?error=consent_required&")
                .endsWith("&state=xyz" + ISS);
        assertThat(session.getAttribute(SessionKeys.PENDING_AUTHORIZATION)).isNull();
    }

    @Test
    void promptNoneWhenLoggedInAndAllowedGivesTheCodeAtOnce() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);

        assertThat(location(authorize(loggedIn(now())).queryParam("prompt", "none")))
                .startsWith(CALLBACK + "?code=");
    }

    @Test
    void promptNoneWithALoginOlderThanMaxAgeAnswersLoginRequired() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);
        MockHttpSession session = loggedIn(now().minusSeconds(120));

        assertThat(location(authorize(session).queryParam("prompt", "none").queryParam("max_age", "60")))
                .startsWith(CALLBACK + "?error=login_required&");
    }

    // prompt=login: a new login, once

    @Test
    void promptLoginSendsALoggedInUserToLogInAgainAndThenGivesTheCode() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);
        MockHttpSession session = loggedIn(now().minusSeconds(5));

        assertThat(location(authorize(session).queryParam("prompt", "login"))).isEqualTo("/login");
        String next = logIn(session);
        assertThat(next).startsWith("/authorize?").contains("prompt=login");

        // Back with the same request: the new login counts, so this is not another trip to the login page.
        String code = location(get(URI.create(next)).session(session));
        assertThat(code).startsWith(CALLBACK + "?code=");
        AuthorizationCode issued = codes.consume(queryParam(code, "code")).orElseThrow();
        assertThat(issued.authTime()).isCloseTo((Instant) session.getAttribute(SessionKeys.AUTH_TIME),
                within(1, ChronoUnit.MILLIS));
    }

    @Test
    void theLoginAPromptLoginWaitedForDoesNotSatisfyTheNextPromptLogin() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);
        MockHttpSession session = loggedIn(now());
        location(authorize(session).queryParam("prompt", "login"));
        location(get(URI.create(logIn(session))).session(session));

        assertThat(location(authorize(session).queryParam("prompt", "login"))).isEqualTo("/login");
    }

    @Test
    void abandoningALoginDoesNotLetTheOldLoginThrough() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);
        MockHttpSession session = loggedIn(now().minusSeconds(5));
        location(authorize(session).queryParam("prompt", "login"));

        // The user never logs in, and the app (or someone else) sends the same request again.
        assertThat(location(authorize(session).queryParam("prompt", "login"))).isEqualTo("/login");
    }

    // max_age

    @Test
    void aLoginOlderThanMaxAgeMustBeDoneAgain() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);
        MockHttpSession session = loggedIn(now().minusSeconds(120));

        assertThat(location(authorize(session).queryParam("max_age", "60"))).isEqualTo("/login");
        String code = location(get(URI.create(logIn(session))).session(session));

        assertThat(code).startsWith(CALLBACK + "?code=");
    }

    @Test
    void aLoginWithinMaxAgeIsEnough() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);
        Instant loggedInAt = now().minusSeconds(30);

        String code = location(authorize(loggedIn(loggedInAt)).queryParam("max_age", "60"));

        assertThat(code).startsWith(CALLBACK + "?code=");
        // auth_time (in the ID token) is the login time, so the app can check max_age itself.
        assertThat(codes.consume(queryParam(code, "code")).orElseThrow().authTime()).isEqualTo(loggedInAt);
    }

    @Test
    void maxAgeZeroIsSatisfiedByTheLoginItAskedFor() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);
        MockHttpSession session = loggedIn(now().minusSeconds(1));

        assertThat(location(authorize(session).queryParam("max_age", "0"))).isEqualTo("/login");
        assertThat(location(get(URI.create(logIn(session))).session(session))).startsWith(CALLBACK + "?code=");
    }

    // prompt=consent

    @Test
    void promptConsentAsksAgainEvenWhenAllowedBefore() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);

        assertThat(location(authorize(loggedIn(now())).queryParam("prompt", "consent"))).isEqualTo("/consent");
    }

    @Test
    void promptSelectAccountGoesOnAsUsual() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);

        assertThat(location(authorize(loggedIn(now())).queryParam("prompt", "select_account")))
                .startsWith(CALLBACK + "?code=");
    }

    // POST /authorize

    @Test
    void theRequestMayBePostedAsAForm() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);

        String code = location(post("/authorize").session(loggedIn(now()))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("response_type", "code")
                .formField("client_id", clientId)
                .formField("redirect_uri", CALLBACK)
                .formField("scope", "openid email")
                .formField("state", "a b&c")
                .formField("code_challenge", AuthorizeRequestValidatorTest.CHALLENGE)
                .formField("code_challenge_method", "S256"));

        assertThat(code).startsWith(CALLBACK + "?code=").contains("&state=a+b%26c&");
    }

    @Test
    void aPostedRequestComesBackAfterLoginAsTheSameRequest() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);
        MockHttpSession session = new MockHttpSession();

        assertThat(location(post("/authorize").session(session)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("response_type", "code")
                .formField("client_id", clientId)
                .formField("redirect_uri", CALLBACK)
                .formField("scope", "openid email")
                .formField("state", "a b&c")
                .formField("code_challenge", AuthorizeRequestValidatorTest.CHALLENGE)
                .formField("code_challenge_method", "S256"))).isEqualTo("/login");

        String code = location(get(URI.create(logIn(session))).session(session));
        assertThat(code).startsWith(CALLBACK + "?code=").contains("&state=a+b%26c&");
    }

    @Test
    void aPostedErrorStillGoesBackToTheAppWithTheState() throws Exception {
        assertThat(location(post("/authorize").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("response_type", "code")
                .formField("client_id", clientId)
                .formField("redirect_uri", CALLBACK)
                .formField("scope", "openid email")
                .formField("state", "xyz")
                .formField("code_challenge", AuthorizeRequestValidatorTest.CHALLENGE)
                .formField("code_challenge_method", "S256")
                .formField("request", "eyJhbGciOiJub25lIn0.e30.")))
                .startsWith(CALLBACK + "?error=request_not_supported&")
                .endsWith("&state=xyz" + ISS);
    }

    private MockHttpServletRequestBuilder authorize(MockHttpSession session) {
        return get("/authorize").session(session)
                .queryParam("response_type", "code")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", CALLBACK)
                .queryParam("scope", "openid email")
                .queryParam("state", "xyz")
                .queryParam("code_challenge", AuthorizeRequestValidatorTest.CHALLENGE)
                .queryParam("code_challenge_method", "S256");
    }

    private String location(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
    }

    /** A real password login in this session; returns where the login page would go next. */
    private String logIn(MockHttpSession session) throws Exception {
        String body = mvc.perform(post("/api/auth/login").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s"}""".formatted(user.getEmail(), PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.next").exists())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.next");
    }

    private MockHttpSession loggedIn(Instant at) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, at);
        session.setAttribute(SessionKeys.LOGIN_METHOD, "password");
        return session;
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }

    private static String queryParam(String url, String name) {
        return UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst(name);
    }
}
