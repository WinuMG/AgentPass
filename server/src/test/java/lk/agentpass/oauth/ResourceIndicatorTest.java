package lk.agentpass.oauth;

import static lk.agentpass.delegation.AgentFixture.loggedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.delegation.AgentFixture;
import lk.agentpass.oauth.AccessTokenVerification.Rejected;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * "This token is only for this server" (RFC 8707, FR-14, Day 38): an app names the API it wants a token for, and the
 * token is addressed to that API alone, with only the scopes it accepts. Two APIs are configured here: the MediBot
 * tools and a second one, so a token for one can be shown to fail at the other.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
    "agentpass.resources[0].uri=https://mcp.medibot.local",
    "agentpass.resources[0].name=MediBot tools",
    "agentpass.resources[0].scopes=doctors:read,appointments:book,medicine:order,payments:write,records:read",
    "agentpass.resources[1].uri=https://records.example.test",
    "agentpass.resources[1].name=Records",
    "agentpass.resources[1].scopes=records:read",
})
@AutoConfigureMockMvc
class ResourceIndicatorTest {

    private static final String MEDIBOT = "https://mcp.medibot.local";
    private static final String RECORDS = "https://records.example.test";
    private static final String CALLBACK = "https://app.example.com/cb";
    private static final String SECRET = "app-secret";
    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private AccessTokenVerifier verifier;

    private String app;
    private MockHttpSession kasun;

    @BeforeEach
    void setUp() {
        app = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(app, "Clinic app", ClientSecrets.hash(SECRET), List.of(CALLBACK),
                List.of("openid", "email", "doctors:read", "appointments:book", "records:read"),
                List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN, GrantTypes.CLIENT_CREDENTIALS)));
        User user = signupService.signup("kasun-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        kasun = loggedIn(user);
    }

    @Test
    void aTokenForTheMediBotToolsWorksThereAndNowhereElse() throws Exception {
        Login login = authorize("openid email doctors:read appointments:book", MEDIBOT, consent -> {
            assertThat(JsonPath.<String>read(consent, "$.resource")).isEqualTo(MEDIBOT);
            assertThat(JsonPath.<String>read(consent, "$.resourceName")).isEqualTo("MediBot tools");
        });
        String body = token(login.code(), login.verifier(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("doctors:read appointments:book"))
                .andExpect(jsonPath("$.id_token").isString())
                .andReturn().getResponse().getContentAsString();

        String accessToken = JsonPath.read(body, "$.access_token");
        JWTClaimsSet claims = SignedJWT.parse(accessToken).getJWTClaimsSet();
        assertThat(claims.getAudience()).containsExactly(MEDIBOT);
        assertThat(claims.getStringClaim("client_id")).isEqualTo(app);
        // The ID token is still for the app: it says who logged in, it opens no API.
        assertThat(SignedJWT.parse(JsonPath.<String>read(body, "$.id_token")).getJWTClaimsSet().getAudience())
                .containsExactly(app);

        assertThat(verifier.verify(accessToken, MEDIBOT)).isInstanceOf(Verified.class);
        assertThat(verifier.verify(accessToken, RECORDS)).isInstanceOf(Rejected.class);
        assertThat(verifier.verify(accessToken, app)).as("not a token for the app either")
                .isInstanceOf(Rejected.class);
    }

    @Test
    void withoutAResourceTheTokenIsForTheAppAsBefore() throws Exception {
        Login login = authorize("openid doctors:read", null);
        String body = token(login.code(), login.verifier(), null)
                .andExpect(jsonPath("$.scope").value("openid doctors:read"))
                .andReturn().getResponse().getContentAsString();

        assertThat(SignedJWT.parse(JsonPath.<String>read(body, "$.access_token")).getJWTClaimsSet().getAudience())
                .containsExactly(app);
    }

    @Test
    void anUnknownApiOrAScopeItDoesNotTakeIsRefusedNotTrimmed() throws Exception {
        authorizeError("openid doctors:read", "https://evil.example", "invalid_target");
        authorizeError("openid doctors:read records:read", RECORDS, "invalid_scope");
        authorizeError("openid email", MEDIBOT, "invalid_scope");
    }

    @Test
    void theTokenEndpointNeverWidensTheApi() throws Exception {
        Login other = authorize("doctors:read", MEDIBOT);
        token(other.code(), other.verifier(), RECORDS)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_target"));

        Login none = authorize("openid doctors:read", null);
        token(none.code(), none.verifier(), MEDIBOT)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_target"));

        Login same = authorize("doctors:read", MEDIBOT);
        token(same.code(), same.verifier(), MEDIBOT + "/").andExpect(status().isOk());
    }

    @Test
    void refreshedTokensStayForTheSameApi() throws Exception {
        Login login = authorize("openid doctors:read", MEDIBOT);
        String refresh = JsonPath.read(token(login.code(), login.verifier(), null)
                .andReturn().getResponse().getContentAsString(), "$.refresh_token");

        String body = refresh(refresh, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("doctors:read"))
                .andReturn().getResponse().getContentAsString();
        assertThat(SignedJWT.parse(JsonPath.<String>read(body, "$.access_token")).getJWTClaimsSet().getAudience())
                .containsExactly(MEDIBOT);

        String next = JsonPath.read(body, "$.refresh_token");
        refresh(next, RECORDS).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_target"));
        refresh(next, "https://evil.example").andExpect(jsonPath("$.error").value("invalid_target"));
        // The refusal came before the token was used up: the right API still works.
        refresh(next, MEDIBOT).andExpect(status().isOk());
    }

    @Test
    void aProgramsOwnTokenCanBeForOneApiToo() throws Exception {
        String body = machine("records:read", RECORDS).andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("records:read"))
                .andReturn().getResponse().getContentAsString();
        assertThat(SignedJWT.parse(JsonPath.<String>read(body, "$.access_token")).getJWTClaimsSet().getAudience())
                .containsExactly(RECORDS);

        machine(null, RECORDS).andExpect(jsonPath("$.scope").value("records:read"));
        machine("doctors:read", RECORDS).andExpect(jsonPath("$.error").value("invalid_scope"));
        machine(null, "https://evil.example").andExpect(jsonPath("$.error").value("invalid_target"));
    }

    @Test
    void anAgentCannotSkipDelegationByAskingForTheApiAtLogin() throws Exception {
        AgentFixture fixture = new AgentFixture(mvc, agentService);
        User owner = signupService.signup("owner-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        Registered medibot = fixture.registerMediBot(owner);

        String location = mvc.perform(get("/authorize").session(kasun)
                        .queryParam("response_type", "code")
                        .queryParam("client_id", medibot.agent().clientId())
                        .queryParam("redirect_uri", AgentFixture.CALLBACK)
                        .queryParam("scope", "openid doctors:read")
                        .queryParam("state", "st")
                        .queryParam("code_challenge", challenge(verifier()))
                        .queryParam("code_challenge_method", "S256")
                        .queryParam("resource", MEDIBOT))
                .andExpect(status().isFound())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);

        assertThat(location).startsWith(AgentFixture.CALLBACK).contains("error=invalid_target");
    }

    @Test
    void theResourceMayBeGivenOnlyOnce() throws Exception {
        mvc.perform(get("/authorize").session(kasun)
                        .queryParam("response_type", "code").queryParam("client_id", app)
                        .queryParam("redirect_uri", CALLBACK).queryParam("scope", "doctors:read")
                        .queryParam("state", "st")
                        .queryParam("code_challenge", challenge(verifier()))
                        .queryParam("code_challenge_method", "S256")
                        .queryParam("resource", MEDIBOT, RECORDS))
                .andExpect(status().isFound())
                .andExpect(result -> assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION))
                        .contains("error=invalid_request"));
    }

    // Helpers

    /** A finished login: the code and its PKCE verifier. */
    private record Login(String code, String verifier) {
    }

    /** Logs in through the app, allowing on the consent page when it is shown (the first time only). */
    private Login authorize(String scope, String resource) throws Exception {
        return authorize(scope, resource, null);
    }

    /** The same; {@code beforeAllow} sees the consent page's data first. */
    private Login authorize(String scope, String resource, ConsentCheck beforeAllow) throws Exception {
        String verifier = verifier();
        var request = get("/authorize").session(kasun)
                .queryParam("response_type", "code")
                .queryParam("client_id", app)
                .queryParam("redirect_uri", CALLBACK)
                .queryParam("scope", scope)
                .queryParam("state", "st")
                .queryParam("code_challenge", challenge(verifier))
                .queryParam("code_challenge_method", "S256");
        if (resource != null) {
            request.queryParam("resource", resource);
        }
        String location = mvc.perform(request).andExpect(status().isFound())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        if ("/consent".equals(location)) {
            String consent = mvc.perform(get("/api/consent").session(kasun))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            if (beforeAllow != null) {
                beforeAllow.check(consent);
            }
            location = JsonPath.read(mvc.perform(post("/api/consent").session(kasun).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"requestId\":\"" + JsonPath.read(consent, "$.requestId")
                                    + "\",\"decision\":\"allow\"}"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.redirect");
        }
        assertThat(location).startsWith(CALLBACK);
        return new Login(UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("code"),
                verifier);
    }

    @FunctionalInterface
    private interface ConsentCheck {
        void check(String consentJson);
    }

    private void authorizeError(String scope, String resource, String error) throws Exception {
        mvc.perform(get("/authorize").session(kasun)
                        .queryParam("response_type", "code").queryParam("client_id", app)
                        .queryParam("redirect_uri", CALLBACK).queryParam("scope", scope)
                        .queryParam("state", "st")
                        .queryParam("code_challenge", challenge(verifier()))
                        .queryParam("code_challenge_method", "S256")
                        .queryParam("resource", resource))
                .andExpect(status().isFound())
                .andExpect(result -> assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION))
                        .startsWith(CALLBACK).contains("error=" + error));
    }

    private ResultActions token(String code, String verifier, String resource) throws Exception {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", CALLBACK);
        form.put("code_verifier", verifier);
        if (resource != null) {
            form.put("resource", resource);
        }
        return tokenEndpoint(form);
    }

    private ResultActions refresh(String refreshToken, String resource) throws Exception {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("refresh_token", refreshToken);
        if (resource != null) {
            form.put("resource", resource);
        }
        return tokenEndpoint(form);
    }

    private ResultActions machine(String scope, String resource) throws Exception {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "client_credentials");
        if (scope != null) {
            form.put("scope", scope);
        }
        form.put("resource", resource);
        return tokenEndpoint(form);
    }

    private ResultActions tokenEndpoint(Map<String, String> form) throws Exception {
        var request = post("/token")
                .with(httpBasic(app, SECRET)).contentType(MediaType.APPLICATION_FORM_URLENCODED);
        form.forEach(request::formField);
        return mvc.perform(request);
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
