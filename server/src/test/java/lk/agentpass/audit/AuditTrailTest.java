package lk.agentpass.audit;

import static lk.agentpass.delegation.AgentFixture.fields;
import static lk.agentpass.delegation.AgentFixture.loggedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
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
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The audit log (FR-15, Day 30): who, for whom, what, when, from where and how it ended, for every important event;
 * nothing secret in it; and nobody can change it.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "agentpass.introspection-clients=medibot-mcp")
@AutoConfigureMockMvc
class AuditTrailTest {

    private static final String PASSWORD = "correct horse battery";
    private static final String CALLBACK = "http://localhost:3000/callback";
    private static final String APP_SECRET = "app-secret-for-the-audit-test";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private AppConsentStore appConsents;

    @Autowired
    private AuditService audit;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    private User kasun;

    @BeforeEach
    void setUp() {
        kasun = signupService.signup("kasun-" + UUID.randomUUID() + "@example.com", PASSWORD);
        Set<String> keys = redis.keys("*-fail:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    // Logging in

    @Test
    void passwordLoginsAreAuditedWithTheCallersAddress() throws Exception {
        login(kasun.getEmail(), "wrong password").andExpect(status().isUnauthorized());
        String typo = "nobody-" + UUID.randomUUID() + "@example.com";
        login(typo, PASSWORD).andExpect(status().isUnauthorized());
        login(kasun.getEmail(), PASSWORD).andExpect(status().isOk());

        assertThat(rows("login.failure", kasun.getId())).singleElement().satisfies(row -> {
            assertThat(row.get("result")).isEqualTo("failure");
            assertThat(row.get("details")).asString().contains("\"reason\": \"bad_password\"");
            assertThat(row.get("ip")).isEqualTo("127.0.0.1");
        });
        assertThat(rows("login.success", kasun.getId())).singleElement()
                .satisfies(row -> assertThat(row.get("details")).asString().contains("\"method\": \"password\""));
        // An unknown account is logged without the typed address.
        assertThat(jdbc.queryForObject("select count(*) from audit_events where event_type = 'login.failure'"
                + " and user_id is null and details->>'reason' = 'unknown_account'", Integer.class)).isPositive();
        assertThat(jdbc.queryForObject("select count(*) from audit_events where details::text like ?",
                Integer.class, "%" + typo + "%")).isZero();
    }

    @Test
    void tooManyAttemptsAreLoggedAsBlocked() throws Exception {
        for (int attempt = 0; attempt < 10; attempt++) {
            if (login(kasun.getEmail(), "wrong").andReturn().getResponse().getStatus() == 429) {
                break;
            }
        }

        assertThat(rows("login.rate_limited", kasun.getId())).isNotEmpty()
                .allSatisfy(row -> assertThat(row.get("result")).isEqualTo("blocked"));
    }

    @Test
    void twoStepIsAuditedFromSetupToLogin() throws Exception {
        MockHttpSession account = session(kasun);
        String secret = JsonPath.<String>read(mvc.perform(post("/api/account/totp/start").session(account)
                        .with(csrf())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "$.secret").replace(" ", "");
        mvc.perform(post("/api/account/totp/confirm").session(account).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code(secret, 0) + "\"}"))
                .andExpect(status().isOk());

        MockHttpSession browser = new MockHttpSession();
        mvc.perform(post("/api/auth/login").session(browser).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + kasun.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk());
        mfa(browser, "000000").andExpect(status().isUnauthorized());
        mfa(browser, code(secret, 1)).andExpect(status().isOk());

        assertThat(rows("totp.enabled", kasun.getId())).hasSize(1);
        assertThat(rows("login.failure", kasun.getId())).singleElement()
                .satisfies(row -> assertThat(row.get("details")).asString()
                        .contains("\"reason\": \"bad_code\"").doesNotContain("000000"));
        assertThat(rows("login.success", kasun.getId())).singleElement().satisfies(row ->
                assertThat(row.get("details")).asString().contains("password+totp"));
        assertThat(rows("login.success", kasun.getId()).getFirst().get("details")).asString()
                .doesNotContain(secret);
    }

    // The whole story, and the golden rule

    @Test
    void theWholeStoryIsInTheLogAndNoSecretEverIs() throws Exception {
        List<String> secrets = new ArrayList<>(List.of(PASSWORD, APP_SECRET));
        // An app: code, refresh, the refresh token used twice (theft), revocation
        String app = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(app, "App", ClientSecrets.hash(APP_SECRET), List.of(CALLBACK),
                List.of("openid", "doctors:read"), List.of("authorization_code", "refresh_token")));
        appConsents.grant(kasun.getId(), app, List.of("openid", "doctors:read"));
        MockHttpSession browser = session(kasun);
        Map<String, Object> first = appTokens(browser, app, secrets);
        String refresh = (String) first.get("refresh_token");
        secrets.add(refresh);
        String next = JsonPath.read(refreshWith(app, refresh).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.refresh_token");
        secrets.add(next);
        refreshWith(app, refresh).andExpect(status().isBadRequest());
        // The reuse already stopped that login's access token too, so a second login is the one the app logs out.
        Map<String, Object> second = appTokens(browser, app, secrets);
        secrets.add((String) second.get("refresh_token"));
        mvc.perform(post("/revoke").with(httpBasic(app, APP_SECRET)).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("token", (String) second.get("access_token"))).andExpect(status().isOk());

        // An agent: Kasun's consent, its own token, an exchange, two refused exchanges, a revoked consent
        AgentFixture fixture = new AgentFixture(mvc, agentService);
        User owner = signupService.signup("owner-" + UUID.randomUUID() + "@example.com", PASSWORD);
        Registered medibot = fixture.registerMediBot(owner);
        secrets.add(medibot.clientSecret());
        String subject = fixture.subjectToken(browser, medibot, "openid doctors:read appointments:book", "1d");
        String actor = fixture.actorToken(medibot);
        secrets.add(subject);
        secrets.add(actor);
        Map<String, String> ok = fields(subject, actor);
        ok.put("scope", "doctors:read");
        secrets.add(JsonPath.read(fixture.exchange(medibot, ok).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.access_token"));
        Map<String, String> risky = fields(subject, actor);
        risky.put("scope", "payments:write");
        fixture.exchange(medibot, risky).andExpect(status().isBadRequest());
        Map<String, String> tooMuch = fields(subject, actor);
        tooMuch.put("scope", "doctors:read medicine:order");
        fixture.exchange(medibot, tooMuch).andExpect(status().isBadRequest());
        UUID consent = jdbc.queryForObject("select id from consents where user_id = ? and revoked_at is null",
                UUID.class, kasun.getId());
        mvc.perform(post("/api/account/agents/" + consent + "/revoke").session(browser).with(csrf()))
                .andExpect(status().isNoContent());

        // Kasun's trail
        List<String> types = jdbc.queryForList("select event_type from audit_events where user_id = ? order by id",
                String.class, kasun.getId());
        assertThat(types).contains("token.issued", "refresh_token.reuse_detected", "token.revoked",
                "consent.granted", "token.exchanged", "token.exchange_denied", "consent.revoked");
        assertThat(jdbc.queryForList("select details->>'grant_type' from audit_events where event_type = 'token.issued'"
                + " and client_id = ?", String.class, app))
                .containsExactly("authorization_code", "refresh_token", "authorization_code");
        assertThat(jdbc.queryForObject("select result from audit_events where event_type = "
                + "'refresh_token.reuse_detected' and user_id = ?", String.class, kasun.getId())).isEqualTo("blocked");
        // The agent's trail: its code-flow token, its own token and the exchanges carry the agent
        assertThat(jdbc.queryForList("select event_type || ':' || result || ':' || coalesce(details->>'reason', '')"
                + " from audit_events where agent_id = ? order by id", String.class, medibot.agent().id()))
                .contains("token.issued:success:", "token.exchanged:success:",
                        "token.exchange_denied:denied:risky_scope", "token.exchange_denied:denied:not_consented");

        // The golden rule: never a token (every JWT starts with eyJ), secret, password or code, in any row
        List<String> everything = jdbc.queryForList("select coalesce(details::text, '') || ' '"
                + " || coalesce(scopes::text, '') || ' ' || coalesce(client_id, '') from audit_events", String.class);
        assertThat(everything).noneMatch(row -> row.contains("eyJ"));
        for (String secret : secrets) {
            assertThat(everything).as("a secret value").noneMatch(row -> row.contains(secret));
        }
    }

    // Nobody can change what happened

    @Test
    void theLogCannotBeChangedOrEmptied() {
        audit.record(AuditEvent.of(AuditEventType.LOGIN_SUCCESS).withUser(kasun.getId())
                .withDetails(Map.of("method", "password")));

        assertThatThrownBy(() -> jdbc.update("update audit_events set result = 'denied' where user_id = ?",
                kasun.getId())).isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("delete from audit_events where user_id = ?", kasun.getId()))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.execute("truncate audit_events"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThat(rows("login.success", kasun.getId())).hasSize(1);
    }

    @Test
    void aRefusalSurvivesWhenTheWorkAroundItRollsBack() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            audit.record(AuditEvent.of(AuditEventType.TOKEN_EXCHANGE_DENIED).withResult(AuditResult.DENIED)
                    .withUser(kasun.getId()).withDetails(Map.of("error", "invalid_scope", "reason", "risky_scope")));
            audit.record(AuditEvent.of(AuditEventType.TOKEN_EXCHANGED).withUser(kasun.getId()));
            status.setRollbackOnly();
        });

        assertThat(rows("token.exchange_denied", kasun.getId())).hasSize(1);
        assertThat(rows("token.exchanged", kasun.getId())).as("success goes with the rolled-back work").isEmpty();
    }

    @Test
    void adminActionsNameTheAdmin() throws Exception {
        User admin = signupService.signup("admin-" + UUID.randomUUID() + "@example.com", PASSWORD);
        jdbc.update("update users set is_admin = true where id = ?", admin.getId());
        MockHttpSession adminSession = session(admin);
        adminSession.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");

        mvc.perform(post("/admin/api/users/" + kasun.getId() + "/disable").session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(post("/admin/api/clients").session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"audit-" + UUID.randomUUID().toString().substring(0, 8)
                                + "\",\"name\":\"A\","
                                + "\"type\":\"confidential\",\"redirectUris\":[],\"allowedScopes\":[\"doctors:read\"],"
                                + "\"grantTypes\":[\"client_credentials\"]}"))
                .andExpect(status().isCreated());

        assertThat(rows("admin.user_disabled", kasun.getId())).singleElement().satisfies(row ->
                assertThat(row.get("details")).asString().contains(admin.getId().toString()));
        assertThat(rows("admin.client_created", admin.getId())).singleElement().satisfies(row ->
                assertThat((String) row.get("client_id")).startsWith("audit-"));
    }

    // Helpers

    private List<Map<String, Object>> rows(String type, UUID userId) {
        return jdbc.queryForList("select result, details::text as details, host(ip) as ip, client_id, agent_id"
                + " from audit_events where event_type = ? and user_id = ? order by id", type, userId);
    }

    private ResultActions login(String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"));
    }

    private ResultActions mfa(MockHttpSession browser, String code) throws Exception {
        return mvc.perform(post("/api/auth/mfa/totp").session(browser).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"));
    }

    /** Kasun logs in to the app (consent given already): /authorize, then /token. Adds the code to the secrets. */
    private Map<String, Object> appTokens(MockHttpSession browser, String app, List<String> secrets)
            throws Exception {
        String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(UUID.randomUUID().toString()
                .concat(UUID.randomUUID().toString()).getBytes(StandardCharsets.US_ASCII)).substring(0, 64);
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        String location = mvc.perform(get("/authorize").session(browser)
                        .queryParam("response_type", "code").queryParam("client_id", app)
                        .queryParam("redirect_uri", CALLBACK).queryParam("scope", "openid doctors:read")
                        .queryParam("code_challenge", challenge).queryParam("code_challenge_method", "S256"))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        String code = UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("code");
        secrets.add(code);
        secrets.add(verifier);
        String body = mvc.perform(post("/token").with(httpBasic(app, APP_SECRET))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "authorization_code").formField("code", code)
                        .formField("redirect_uri", CALLBACK).formField("code_verifier", verifier))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Map<String, Object> tokens = JsonPath.read(body, "$");
        secrets.add((String) tokens.get("access_token"));
        return tokens;
    }

    private ResultActions refreshWith(String app, String refreshToken) throws Exception {
        return mvc.perform(post("/token").with(httpBasic(app, APP_SECRET))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "refresh_token").formField("refresh_token", refreshToken));
    }

    private static MockHttpSession session(User user) {
        MockHttpSession session = loggedIn(user);
        session.setAttribute(SessionKeys.LOGIN_METHOD, "password");
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now());
        return session;
    }

    /** The 2-step code for the current 30-second step plus {@code offset}. */
    private static String code(String secret, long offset) throws Exception {
        return new DefaultCodeGenerator(HashingAlgorithm.SHA1, 6).generate(secret,
                Instant.now().getEpochSecond() / 30 + offset);
    }
}
