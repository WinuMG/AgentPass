package lk.agentpass.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.TestRoles;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.oauth.ClientSecrets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Registering and managing AI agents through the Admin API (FR-10, Day 23), and how a suspended, expired or deleted
 * agent is stopped.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class AdminAgentApiTest {

    private static final String PASSWORD = "correct horse battery";
    private static final String CALLBACK = "http://localhost:3000/callback";
    private static final String REASON = "{\"reason\": \"It books at night\"}";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private JdbcTemplate jdbc;

    private User admin;
    private User kasun;
    private MockHttpSession adminSession;

    @BeforeEach
    void setUp() {
        admin = newUser("admin");
        TestRoles.makeAdmin(jdbc, admin.getId());
        adminSession = session(admin);
        kasun = newUser("kasun");
    }

    // Registering

    @Test
    void registeringGivesTheSecretOnceAndItGetsATokenWithoutRiskyScopes() throws Exception {
        String body = register("MediBot", List.of("openid", "doctors:read", "appointments:book", "payments:write"),
                List.of("payments:write"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.agent.name").value("MediBot"))
                .andExpect(jsonPath("$.agent.ownerEmail").value(kasun.getEmail()))
                .andExpect(jsonPath("$.agent.status").value("active"))
                .andExpect(jsonPath("$.agent.riskyScopes[0]").value("payments:write"))
                .andReturn().getResponse().getContentAsString();
        String clientId = JsonPath.read(body, "$.agent.clientId");
        String secret = JsonPath.read(body, "$.clientSecret");
        assertThat(clientId).matches("agent-medibot-[a-z2-7]{4}");
        assertThat(secret).matches("[A-Za-z0-9_-]{43}");

        String list = mvc.perform(get("/admin/api/agents").session(adminSession))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String apps = mvc.perform(get("/admin/api/clients").session(adminSession))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        for (String answer : List.of(list, apps)) {
            assertThat(answer).contains(clientId).doesNotContain(secret).doesNotContain(ClientSecrets.hash(secret));
        }
        assertThat(JsonPath.<List<Boolean>>read(apps, "$[?(@.id == '" + clientId + "')].agent")).containsExactly(true);
        assertThat(JsonPath.<List<String>>read(apps, "$[?(@.id == '" + clientId + "')].grantTypes[*]"))
                .doesNotContain("refresh_token");

        // Its own token: never a risky scope, never a scope that means a person.
        machineToken(clientId, secret, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("doctors:read appointments:book"));
        machineToken(clientId, secret, "payments:write")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_scope"));
        machineToken(clientId, secret, "doctors:read")
                .andExpect(jsonPath("$.scope").value("doctors:read"));
    }

    @Test
    void cibaIsOfferedAndThePollNeedsATicket() throws Exception {
        Map<String, String> agent = registered();

        mvc.perform(post("/token").with(httpBasic(agent.get("clientId"), agent.get("secret")))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "urn:openid:params:grant-type:ciba"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
        mvc.perform(get("/.well-known/openid-configuration"))
                .andExpect(jsonPath("$.grant_types_supported").value(hasItem("urn:openid:params:grant-type:ciba")))
                .andExpect(jsonPath("$.backchannel_authentication_endpoint").value(endsWith("/bc-authorize")));
    }

    @Test
    void badRegistrationsGetFieldErrors() throws Exception {
        mvc.perform(post("/admin/api/agents").session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json("MediBot", UUID.randomUUID().toString(), List.of("doctors:read"),
                                List.of("payments:write", "openid"), List.of("http://medibot.example.com/cb"),
                                Instant.now().minusSeconds(60).toString())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors.ownerUserId").value("No such account"))
                .andExpect(jsonPath("$.errors.riskyScopes").exists())
                .andExpect(jsonPath("$.errors['redirectUris[0]']").exists())
                .andExpect(jsonPath("$.errors.expiresAt").value("Must be in the future"));

        jdbc.update("update users set disabled = true where id = ?", kasun.getId());
        register("MediBot", List.of("doctors:read"), List.of())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.ownerUserId").value("This account is disabled"));
    }

    @Test
    void theDatabaseRefusesRiskyScopesOutsideTheAllowedOnes() {
        Map<String, String> agent = registered();

        assertThatThrownBy(() -> jdbc.update(
                "update agents set risky_scopes = array['payments:write', 'records:read'] where client_id = ?",
                agent.get("clientId"))).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update agents set expires_at = null where client_id = ?",
                agent.get("clientId"))).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theFormOptionsSayWhichScopesCanBeRisky() throws Exception {
        mvc.perform(get("/admin/api/agents/options").session(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scopes[?(@.name == 'openid')].canBeRisky").value(false))
                .andExpect(jsonPath("$.scopes[?(@.name == 'payments:write')].canBeRisky").value(true))
                .andExpect(jsonPath("$.scopes[?(@.name == 'payments:write')].alwaysRisky").value(true))
                .andExpect(jsonPath("$.scopes[?(@.name == 'doctors:read')].alwaysRisky").value(false))
                .andExpect(jsonPath("$.scopes[?(@.name == 'payments:write')].description")
                        .value("Make payments for you"))
                .andExpect(jsonPath("$.resources[0].uri").value("https://mcp.medibot.local"))
                .andExpect(jsonPath("$.resources[0].name").value("MediBot tools"));
        mvc.perform(get("/admin/api/agents")).andExpect(status().isUnauthorized());
    }

    @Test
    void anAgentsApisMustBeOnesAgentPassKnows() throws Exception {
        mvc.perform(post("/admin/api/agents").session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json("MediBot", kasun.getId().toString(), List.of("doctors:read"), List.of(),
                                List.of(CALLBACK), Instant.now().plus(Duration.ofDays(30)).toString())
                                .replace("[\"https://mcp.medibot.local\"]",
                                        "[\"https://mcp.medibot.local\",\"https://unknown.example\"]")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['allowedResources[1]']")
                        .value("Not a known API: known APIs are https://mcp.medibot.local"))
                .andExpect(jsonPath("$.errors['allowedResources[0]']").doesNotExist());
    }

    // Stopping an agent

    @Test
    void aSuspendedAgentIsRefusedAtOnceAndWorksAgainWhenActivated() throws Exception {
        Map<String, String> agent = registered();
        machineToken(agent.get("clientId"), agent.get("secret"), null).andExpect(status().isOk());

        mvc.perform(post("/admin/api/agents/" + agent.get("id") + "/suspend").session(adminSession).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(REASON))
                .andExpect(status().isNoContent());
        machineToken(agent.get("clientId"), agent.get("secret"), null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_client"));
        mvc.perform(get("/admin/api/agents").session(adminSession))
                .andExpect(jsonPath("$[?(@.id == '" + agent.get("id") + "')].status").value("suspended"));

        mvc.perform(post("/admin/api/agents/" + agent.get("id") + "/activate").session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());
        machineToken(agent.get("clientId"), agent.get("secret"), null).andExpect(status().isOk());
    }

    @Test
    void suspendingNeedsAReasonAndTheSecondTimeChangesNothing() throws Exception {
        Map<String, String> agent = registered();
        String url = "/admin/api/agents/" + agent.get("id") + "/suspend";
        for (String body : List.of("{}", "{\"reason\": null}", "{\"reason\": \"   \"}",
                "{\"reason\": \"" + "x".repeat(201) + "\"}", "{\"reason\": \"one\\ntwo\"}",
                "{\"reason\": \"turned \\u202E around\"}")) {
            mvc.perform(post(url).session(adminSession).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.reason").exists());
        }
        mvc.perform(post(url).session(adminSession).with(csrf())).andExpect(status().isBadRequest());
        machineToken(agent.get("clientId"), agent.get("secret"), null).andExpect(status().isOk());

        for (int i = 0; i < 2; i++) {
            mvc.perform(post(url).session(adminSession).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content(REASON)).andExpect(status().isNoContent());
        }

        UUID id = UUID.fromString(agent.get("id"));
        assertThat(jdbc.queryForList("select details->>'reason' from audit_events where event_type = 'agent.suspended'"
                + " and agent_id = ?", String.class, id)).containsExactly("It books at night");
        assertThat(jdbc.queryForObject("select auth_generation from agents where id = ?", Long.class, id))
                .isEqualTo(2);
    }

    @Test
    void aSuspendedAgentGetsTheSameAnswerAsAWrongSecret() throws Exception {
        Map<String, String> agent = registered();
        String wrong = machineToken(agent.get("clientId"), "wrong", null)
                .andReturn().getResponse().getContentAsString();
        mvc.perform(post("/admin/api/agents/" + agent.get("id") + "/suspend").session(adminSession).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(REASON));

        String suspended = machineToken(agent.get("clientId"), agent.get("secret"), null)
                .andReturn().getResponse().getContentAsString();

        assertThat(suspended).isEqualTo(wrong);
    }

    @Test
    void anExpiredAgentIsRefusedAndCannotBeActivated() throws Exception {
        Map<String, String> agent = registered();
        jdbc.update("update agents set created_at = now() - interval '2 days', expires_at = now() - interval '1 day'"
                + " where client_id = ?", agent.get("clientId"));

        machineToken(agent.get("clientId"), agent.get("secret"), null).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/api/agents").session(adminSession))
                .andExpect(jsonPath("$[?(@.id == '" + agent.get("id") + "')].status").value("expired"));
        mvc.perform(post("/admin/api/agents/" + agent.get("id") + "/activate").session(adminSession).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("agent_expired"));
    }

    @Test
    void anAgentWhoseOwnerIsDisabledIsRefused() throws Exception {
        Map<String, String> agent = registered();
        jdbc.update("update users set disabled = true where id = ?", kasun.getId());

        machineToken(agent.get("clientId"), agent.get("secret"), null).andExpect(status().isUnauthorized());
    }

    @Test
    void deletingRemovesTheAgentItsClientAndItsConsents() throws Exception {
        Map<String, String> agent = registered();
        jdbc.update("insert into consents (user_id, agent_id, scopes, expires_at) values (?, ?, array['doctors:read'],"
                + " now() + interval '1 hour')", kasun.getId(), UUID.fromString(agent.get("id")));

        mvc.perform(delete("/admin/api/agents/" + agent.get("id")).session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("select count(*) from clients where id = ?", Integer.class,
                agent.get("clientId"))).isZero();
        assertThat(jdbc.queryForObject("select count(*) from consents where agent_id = ?", Integer.class,
                UUID.fromString(agent.get("id")))).isZero();
        machineToken(agent.get("clientId"), agent.get("secret"), null).andExpect(status().isUnauthorized());
        mvc.perform(delete("/admin/api/agents/" + agent.get("id")).session(adminSession).with(csrf()))
                .andExpect(status().isNotFound());
    }

    @Test
    void rotatingTheSecretStopsTheOldOne() throws Exception {
        Map<String, String> agent = registered();

        String body = mvc.perform(post("/admin/api/agents/" + agent.get("id") + "/secret").session(adminSession)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString();
        String newSecret = JsonPath.read(body, "$.clientSecret");

        machineToken(agent.get("clientId"), agent.get("secret"), null).andExpect(status().isUnauthorized());
        machineToken(agent.get("clientId"), newSecret, null).andExpect(status().isOk());
    }

    // The Apps page cannot get around the agent's rules

    @Test
    void theAppsApiRefusesToChangeAnAgentsClient() throws Exception {
        Map<String, String> agent = registered();
        String client = "/admin/api/clients/" + agent.get("clientId");

        mvc.perform(put(client).session(adminSession).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\",\"redirectUris\":[\"" + CALLBACK + "\"],"
                                + "\"allowedScopes\":[\"payments:write\"],\"grantTypes\":[\"client_credentials\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("agent_client"));
        mvc.perform(post(client + "/secret").session(adminSession).with(csrf()))
                .andExpect(jsonPath("$.code").value("agent_client"));
        mvc.perform(delete(client).session(adminSession).with(csrf()))
                .andExpect(jsonPath("$.code").value("agent_client"));
        mvc.perform(post("/admin/api/clients").session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"agent-fake\",\"name\":\"Fake\",\"type\":\"confidential\","
                                + "\"redirectUris\":[],\"allowedScopes\":[\"doctors:read\"],"
                                + "\"grantTypes\":[\"client_credentials\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.id").exists());
    }

    // The audit log

    @Test
    void everyChangeIsAuditedWithoutTheSecret() throws Exception {
        Map<String, String> agent = registered();
        UUID id = UUID.fromString(agent.get("id"));
        mvc.perform(post("/admin/api/agents/" + id + "/suspend").session(adminSession).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(REASON));
        mvc.perform(post("/admin/api/agents/" + id + "/activate").session(adminSession).with(csrf()));

        List<Map<String, Object>> rows = jdbc.queryForList(
                "select event_type, user_id, client_id, result, details::text as details from audit_events"
                        + " where agent_id = ? order by id", id);

        assertThat(rows).extracting(row -> row.get("event_type"))
                .containsExactly("agent.registered", "agent.suspended", "agent.activated");
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.get("user_id")).isEqualTo(admin.getId());
            assertThat(row.get("client_id")).isEqualTo(agent.get("clientId"));
            assertThat(row.get("result")).isEqualTo("success");
            assertThat((String) row.get("details")).doesNotContain(agent.get("secret"))
                    .doesNotContain(ClientSecrets.hash(agent.get("secret")));
        });
        assertThat((String) rows.getFirst().get("details")).contains("\"name\"").contains("risky_scopes")
                .contains("expires_at");
    }

    // Helpers

    private Map<String, String> registered() {
        try {
            String body = register("MediBot", List.of("openid", "doctors:read", "payments:write"),
                    List.of("payments:write")).andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString();
            return Map.of("id", JsonPath.read(body, "$.agent.id"), "clientId", JsonPath.read(body, "$.agent.clientId"),
                    "secret", JsonPath.read(body, "$.clientSecret"));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private ResultActions register(String name, List<String> allowed, List<String> risky) throws Exception {
        return mvc.perform(post("/admin/api/agents").session(adminSession).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(name, kasun.getId().toString(), allowed, risky, List.of(CALLBACK),
                        Instant.now().plus(Duration.ofDays(30)).toString())));
    }

    private ResultActions machineToken(String clientId, String secret, String scope) throws Exception {
        var request = post("/token").with(httpBasic(clientId, secret))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "client_credentials");
        if (scope != null) {
            request.formField("scope", scope);
        }
        return mvc.perform(request);
    }

    private static String json(String name, String owner, List<String> allowed, List<String> risky,
            List<String> uris, String expiresAt) {
        return "{\"name\":\"" + name + "\",\"ownerUserId\":\"" + owner + "\",\"allowedScopes\":" + array(allowed)
                + ",\"riskyScopes\":" + array(risky) + ",\"redirectUris\":" + array(uris)
                + ",\"expiresAt\":\"" + expiresAt + "\",\"allowedResources\":[\"https://mcp.medibot.local\"]}";
    }

    private static String array(List<String> values) {
        return values.stream().map(value -> "\"" + value + "\"").toList().toString().replace(", ", ",");
    }

    private User newUser(String prefix) {
        return signupService.signup(prefix + "-" + UUID.randomUUID() + "@example.com", PASSWORD);
    }

    private static MockHttpSession session(User user) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now());
        session.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");
        return session;
    }
}
