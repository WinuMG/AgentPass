package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentRules.Registration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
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
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Kasun gives MediBot permission (FR-11, Day 25): the agent version of the consent page, the saved consent with its
 * end date, and everything that may never be allowed in advance.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "agentpass.introspection-clients=" + RevocationAndIntrospectionTest.API)
@AutoConfigureMockMvc
class AgentConsentFlowTest {

    private static final String CALLBACK = "http://localhost:3000/callback";
    private static final String API_SECRET = RevocationAndIntrospectionTest.SECRET;
    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ClientCache clientCache;

    private User owner;
    private User kasun;
    private MockHttpSession session;
    private Registered medibot;

    @BeforeEach
    void setUp() {
        owner = signupService.signup("owner-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        kasun = signupService.signup("kasun-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, kasun.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now().truncatedTo(ChronoUnit.SECONDS));
        medibot = register(Duration.ofDays(30));
        // The same introspecting client (and secret) as RevocationAndIntrospectionTest, which shares this context.
        if (!clients.existsById(RevocationAndIntrospectionTest.API)) {
            clients.save(Client.confidential(RevocationAndIntrospectionTest.API, "API",
                    ClientSecrets.hash(API_SECRET), List.of(), List.of(), List.of()));
        }
    }

    @Test
    void theConsentPageIsTheAgentVersionAndNeverOffersRiskyScopes() throws Exception {
        assertThat(authorize("openid doctors:read payments:write", challenge(verifier())).getPath())
                .isEqualTo("/consent");

        mvc.perform(get("/api/consent").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("agent"))
                .andExpect(jsonPath("$.agentName").value("MediBot"))
                .andExpect(jsonPath("$.ownerEmail").value(owner.getEmail()))
                .andExpect(jsonPath("$.scopes[*].name").value(contains("openid", "doctors:read")))
                .andExpect(jsonPath("$.riskyScopes[*].name").value(contains("payments:write")))
                .andExpect(jsonPath("$.durations").value(contains("1h", "1d", "7d")));
    }

    @Test
    void allowSavesTheConsentWithItsEndAndTheTokenHasOnlyWhatWasAllowed() throws Exception {
        String verifier = verifier();
        authorize("openid doctors:read payments:write", challenge(verifier));

        String code = allow("1d");

        Map<String, Object> row = jdbc.queryForMap(
                "select scopes::text as scopes, expires_at, revoked_at from consents"
                        + " where user_id = ? and agent_id = ?",
                kasun.getId(), medibot.agent().id());
        assertThat(row.get("scopes")).isEqualTo("{openid,doctors:read}");
        assertThat(((Timestamp) row.get("expires_at")).toInstant())
                .isCloseTo(Instant.now().plus(Duration.ofDays(1)), within(1, ChronoUnit.MINUTES));
        assertThat(row.get("revoked_at")).isNull();

        String tokens = exchange(code, verifier).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(tokens, "$.scope")).isEqualTo("openid doctors:read");
        assertThat(jdbc.queryForObject("select count(*) from app_consents where client_id = ?", Integer.class,
                medibot.agent().clientId())).as("app_consents is never used for agents").isZero();
        assertThat(jdbc.queryForObject("select details::text from audit_events where event_type = 'consent.granted'"
                + " and agent_id = ? and user_id = ?", String.class, medibot.agent().id(), kasun.getId()))
                .contains("\"duration\": \"1d\"").contains("expires_at");
    }

    @Test
    void anAgentNeverGetsARefreshTokenEvenIfItsClientWereGivenTheGrant() throws Exception {
        // A misconfiguration the Agents page cannot make: the agent's client lists refresh_token after all.
        jdbc.update("update clients set grant_types = array_append(grant_types, 'refresh_token') where id = ?",
                medibot.agent().clientId());
        clientCache.evict(medibot.agent().clientId());
        String verifier = verifier();
        authorize("openid doctors:read", challenge(verifier));

        exchange(allow("1d"), verifier).andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").exists())
                .andExpect(jsonPath("$.refresh_token").doesNotExist());
        mvc.perform(post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .header(HttpHeaders.AUTHORIZATION, "Basic " + Base64.getEncoder().encodeToString(
                                (medibot.agent().clientId() + ":" + medibot.clientSecret())
                                        .getBytes(StandardCharsets.UTF_8)))
                        .param("grant_type", "refresh_token")
                        .param("refresh_token", "anything"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("unauthorized_client"));
    }

    @Test
    void theConsentAndItsTokensNeverOutliveTheAgent() throws Exception {
        medibot = register(Duration.ofMinutes(10));
        String verifier = verifier();
        authorize("openid doctors:read", challenge(verifier));

        String code = allow("7d");

        Instant consentEnd = jdbc.queryForObject("select expires_at from consents where agent_id = ?",
                Timestamp.class, medibot.agent().id()).toInstant();
        assertThat(consentEnd).isCloseTo(medibot.agent().expiresAt(), within(1, ChronoUnit.MILLIS));
        String tokens = exchange(code, verifier).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        SignedJWT jwt = SignedJWT.parse(JsonPath.read(tokens, "$.access_token"));
        assertThat(jwt.getJWTClaimsSet().getExpirationTime().toInstant())
                .isCloseTo(medibot.agent().expiresAt(), within(1, ChronoUnit.SECONDS));
        assertThat(JsonPath.<Integer>read(tokens, "$.expires_in")).isLessThanOrEqualTo(600);
    }

    @Test
    void aBadDurationIsRefusedAndTheUserCanChooseAgain() throws Exception {
        authorize("doctors:read", challenge(verifier()));
        String requestId = JsonPath.read(mvc.perform(get("/api/consent").session(session))
                .andReturn().getResponse().getContentAsString(), "$.requestId");

        for (String duration : new String[] {"forever", "3600", ""}) {
            decide(requestId, "allow", duration)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_duration"));
        }
        decide(requestId, "allow", null).andExpect(jsonPath("$.code").value("invalid_duration"));

        decide(requestId, "allow", "1h").andExpect(status().isOk());
    }

    @Test
    void anActiveConsentSkipsThePageAndAnExpiredOneDoesNot() throws Exception {
        authorize("openid doctors:read", challenge(verifier()));
        allow("1h");

        UriComponents again = authorize("doctors:read", challenge(verifier()));
        assertThat(again.toUriString()).startsWith(CALLBACK + "?");
        assertThat(again.getQueryParams().getFirst("code")).isNotBlank();

        jdbc.update("update consents set created_at = now() - interval '3 hours',"
                + " expires_at = now() - interval '1 hour' where agent_id = ?", medibot.agent().id());
        assertThat(authorize("doctors:read", challenge(verifier())).getPath()).isEqualTo("/consent");
    }

    @Test
    void aNewConsentReplacesTheOldOne() throws Exception {
        authorize("doctors:read", challenge(verifier()));
        allow("1h");
        assertThat(authorize("doctors:read appointments:book", challenge(verifier())).getPath())
                .as("a scope not allowed yet asks again").isEqualTo("/consent");

        allow("7d");

        assertThat(jdbc.queryForObject("select count(*) from consents where agent_id = ?", Integer.class,
                medibot.agent().id())).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from consents where agent_id = ? and revoked_at is null",
                Integer.class, medibot.agent().id())).isEqualTo(1);
    }

    @Test
    void anAgentSuspendedWhileThePageIsOpenIsRefusedAtAllow() throws Exception {
        authorize("doctors:read", challenge(verifier()));
        String requestId = JsonPath.read(mvc.perform(get("/api/consent").session(session))
                .andReturn().getResponse().getContentAsString(), "$.requestId");
        agentService.suspend(owner, medibot.agent().id(), "Test", "127.0.0.1");

        String redirect = JsonPath.read(decide(requestId, "allow", "1h").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.redirect");

        assertThat(UriComponentsBuilder.fromUriString(redirect).build().getQueryParams().getFirst("error"))
                .isEqualTo("unauthorized_client");
        assertThat(jdbc.queryForObject("select count(*) from consents where agent_id = ?", Integer.class,
                medibot.agent().id())).isZero();
        assertThat(authorize("doctors:read", challenge(verifier())).getQueryParams().getFirst("error"))
                .isEqualTo("unauthorized_client");
    }

    @Test
    void onlyRiskyScopesCannotBeAllowedAtAll() throws Exception {
        assertThat(authorize("payments:write", challenge(verifier())).getQueryParams().getFirst("error"))
                .isEqualTo("invalid_scope");
    }

    @Test
    void denyIsAuditedAndGoesBackToTheAgent() throws Exception {
        authorize("doctors:read", challenge(verifier()));
        String requestId = JsonPath.read(mvc.perform(get("/api/consent").session(session))
                .andReturn().getResponse().getContentAsString(), "$.requestId");

        String redirect = JsonPath.read(decide(requestId, "deny", null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.redirect");

        assertThat(redirect).contains("error=access_denied");
        assertThat(jdbc.queryForObject("select count(*) from audit_events where event_type = 'consent.denied'"
                + " and agent_id = ?", Integer.class, medibot.agent().id())).isEqualTo(1);
    }

    @Test
    void suspendingTheAgentStopsTheTokensItAlreadyHas() throws Exception {
        String verifier = verifier();
        authorize("openid doctors:read", challenge(verifier));
        String accessToken = JsonPath.read(exchange(allow("1h"), verifier)
                .andReturn().getResponse().getContentAsString(), "$.access_token");
        introspect(accessToken).andExpect(jsonPath("$.active").value(true));

        agentService.suspend(owner, medibot.agent().id(), "Test", "127.0.0.1");

        introspect(accessToken).andExpect(jsonPath("$.active").value(false));
        mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void theOwnerAllowsHisOwnAgentAgainAfterHisConsentExpired() throws Exception {
        // The demo data of 2026-12-04, where Allow failed: Kasun owns MediBot, logged in with a passkey, and his
        // 1-hour consent from earlier has expired (still unrevoked). MediBot's real login scopes; 7 days chosen.
        medibot = agentService.register(owner, new Registration("MediBot", kasun.getId().toString(),
                List.of("openid", "email", "doctors:read", "appointments:book", "medicine:order", "records:read",
                        "payments:write"),
                List.of("payments:write"), List.of(CALLBACK), Instant.now().plus(Duration.ofDays(30)).toString(),
                List.of("https://mcp.medibot.local")), "127.0.0.1");
        session.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");
        String scope = "openid email doctors:read appointments:book medicine:order records:read";
        authorize(scope, challenge(verifier()));
        allow("1h");
        jdbc.update("update consents set created_at = now() - interval '11 hours',"
                + " expires_at = now() - interval '10 hours' where agent_id = ?", medibot.agent().id());

        String verifier = verifier();
        assertThat(authorize(scope, challenge(verifier)).getPath()).isEqualTo("/consent");
        String code = allow("7d");

        assertThat(exchange(code, verifier).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString()).contains("access_token");
        assertThat(jdbc.queryForObject("select count(*) from consents where agent_id = ? and revoked_at is null",
                Integer.class, medibot.agent().id())).isEqualTo(1);
    }

    // Helpers

    private Registered register(Duration lifetime) {
        return agentService.register(owner, new Registration("MediBot", owner.getId().toString(),
                List.of("openid", "doctors:read", "appointments:book", "payments:write"), List.of("payments:write"),
                List.of(CALLBACK), Instant.now().plus(lifetime).toString(), List.of("https://mcp.medibot.local")), "127.0.0.1");
    }

    /** GET /authorize as Kasun; the redirect it answers with. */
    private UriComponents authorize(String scope, String challenge) throws Exception {
        String location = mvc.perform(get("/authorize").session(session)
                        .queryParam("response_type", "code")
                        .queryParam("client_id", medibot.agent().clientId())
                        .queryParam("redirect_uri", CALLBACK)
                        .queryParam("scope", scope)
                        .queryParam("state", "st")
                        .queryParam("nonce", "n-1")
                        .queryParam("code_challenge", challenge)
                        .queryParam("code_challenge_method", "S256"))
                .andExpect(status().isFound())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        return UriComponentsBuilder.fromUriString(location).build();
    }

    /** "Allow" on the consent page; the code it gives. */
    private String allow(String duration) throws Exception {
        String requestId = JsonPath.read(mvc.perform(get("/api/consent").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.requestId");
        String redirect = JsonPath.read(decide(requestId, "allow", duration).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.redirect");
        String code = UriComponentsBuilder.fromUriString(redirect).build().getQueryParams().getFirst("code");
        assertThat(code).as(redirect).isNotBlank();
        return code;
    }

    private ResultActions decide(String requestId, String decision,
            String duration) throws Exception {
        String body = "{\"requestId\":\"" + requestId + "\",\"decision\":\"" + decision + "\""
                + (duration == null ? "" : ",\"duration\":\"" + duration + "\"") + "}";
        return mvc.perform(post("/api/consent").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions exchange(String code, String verifier)
            throws Exception {
        return mvc.perform(post("/token").with(httpBasic(medibot.agent().clientId(), medibot.clientSecret()))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "authorization_code")
                .formField("code", code)
                .formField("redirect_uri", CALLBACK)
                .formField("code_verifier", verifier));
    }

    private ResultActions introspect(String token) throws Exception {
        return mvc.perform(post("/introspect").with(httpBasic(RevocationAndIntrospectionTest.API, API_SECRET))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("token", token));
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
