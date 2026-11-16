package lk.agentpass.oauth;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * "Disabled" means disabled everywhere, at once: every OAuth path refuses a disabled account, including tokens and
 * sessions that existed before (FR-09).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "agentpass.introspection-clients=" + DisabledAccountTest.API)
@AutoConfigureMockMvc
class DisabledAccountTest {

    static final String API = "api-disabled-check";

    private static final String CALLBACK = "http://localhost:3000/callback";
    private static final String SECRET = "secret";
    private static final List<String> SCOPES = List.of("openid", "email", "doctors:read");
    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private AppConsentStore consents;

    @Autowired
    private JdbcTemplate jdbc;

    private User user;
    private MockHttpSession session;
    private String clientId;

    @BeforeEach
    void setUp() {
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now().truncatedTo(ChronoUnit.SECONDS));
        session.setAttribute(SessionKeys.LOGIN_METHOD, "password");
        clientId = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(clientId, "App", ClientSecrets.hash(SECRET), List.of(CALLBACK), SCOPES,
                List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN, GrantTypes.CLIENT_CREDENTIALS)));
        if (!clients.existsById(API)) {
            clients.save(Client.confidential(API, "API", ClientSecrets.hash(SECRET), List.of(), List.of(),
                    List.of()));
        }
        consents.grant(user.getId(), clientId, SCOPES);
    }

    @Test
    void anOpenSessionCannotStartAnotherLogin() throws Exception {
        disable();

        mvc.perform(authorize()).andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, "/login"));
        mvc.perform(get("/api/consent").session(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void aCodeIssuedBeforeIsRefused() throws Exception {
        String code = code();
        disable();

        exchange(code).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_grant"));
    }

    @Test
    void tokensIssuedBeforeStopWorking() throws Exception {
        Map<String, Object> tokens = JsonPath.read(exchange(code()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$");
        String accessToken = (String) tokens.get("access_token");
        introspect(accessToken).andExpect(jsonPath("$.active").value(true));
        disable();

        mvc.perform(post("/token").with(httpBasic(clientId, SECRET))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "refresh_token")
                        .formField("refresh_token", (String) tokens.get("refresh_token")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_grant"));
        mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isUnauthorized());
        introspect(accessToken).andExpect(jsonPath("$.active").value(false));
    }

    @Test
    void aMachineTokenHasNoUserToLookUp() throws Exception {
        String machineToken = JsonPath.read(mvc.perform(post("/token").with(httpBasic(clientId, SECRET))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "client_credentials").formField("scope", "doctors:read"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.access_token");

        introspect(machineToken)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.sub").value(clientId));
    }

    private void disable() {
        jdbc.update("update users set disabled = true where id = ?", user.getId());
    }

    private MockHttpServletRequestBuilder authorize() throws Exception {
        return get("/authorize").session(session)
                .queryParam("response_type", "code")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", CALLBACK)
                .queryParam("scope", String.join(" ", SCOPES))
                .queryParam("state", "xyz")
                .queryParam("code_challenge", challenge())
                .queryParam("code_challenge_method", "S256");
    }

    private String code() throws Exception {
        String location = mvc.perform(authorize()).andExpect(status().isFound())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        return UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("code");
    }

    private ResultActions exchange(String code) throws Exception {
        return mvc.perform(post("/token").with(httpBasic(clientId, SECRET))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "authorization_code")
                .formField("code", code)
                .formField("redirect_uri", CALLBACK)
                .formField("code_verifier", VERIFIER));
    }

    private ResultActions introspect(String token) throws Exception {
        return mvc.perform(post("/introspect").with(httpBasic(API, SECRET))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).formField("token", token))
                .andExpect(status().isOk());
    }

    private static String challenge() throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    }
}
