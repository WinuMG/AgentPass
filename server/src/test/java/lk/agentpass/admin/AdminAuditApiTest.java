package lk.agentpass.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.audit.AuditService;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Searching the audit log from the console (FR-15, Day 31). Every search is narrowed to this test's own user, since
 * the log is shared by every test and can never be emptied.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class AdminAuditApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AuditService audit;

    @Autowired
    private JdbcTemplate jdbc;

    private User kasun;
    private MockHttpSession adminSession;

    @BeforeEach
    void setUp() {
        User admin = newUser("admin");
        jdbc.update("update users set is_admin = true where id = ?", admin.getId());
        adminSession = session(admin);
        kasun = newUser("kasun");
    }

    @Test
    void filtersNarrowTheLogAndRowsCarryTheEmailAndAgentName() throws Exception {
        Map<String, String> agent = registerMediBot();
        UUID agentId = UUID.fromString(agent.get("id"));
        audit.record(AuditEvent.of(AuditEventType.LOGIN_FAILURE).withUser(kasun.getId())
                .withResult(AuditResult.FAILURE).withDetails(Map.of("method", "password", "reason", "bad_password")));
        audit.record(AuditEvent.of(AuditEventType.LOGIN_SUCCESS).withUser(kasun.getId())
                .withDetails(Map.of("method", "password")));
        audit.record(AuditEvent.of(AuditEventType.TOKEN_EXCHANGE_DENIED).withUser(kasun.getId())
                .withAgent(agentId, agent.get("clientId")).withScopes(List.of("payments:write"))
                .withIp("203.0.113.7").withResult(AuditResult.DENIED)
                .withDetails(Map.of("error", "invalid_scope", "reason", "risky_scope")));

        String all = search("userId=" + kasun.getId()).andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(50))
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(all, "$.items[*].type")).as("newest first")
                .startsWith("token.exchange_denied", "login.success", "login.failure");
        assertThat(JsonPath.<List<String>>read(all, "$.items[*].userEmail")).containsOnly(kasun.getEmail());

        search("userId=" + kasun.getId() + "&agentId=" + agentId + "&result=denied")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].type").value("token.exchange_denied"))
                .andExpect(jsonPath("$.items[0].agentName").value("MediBot"))
                .andExpect(jsonPath("$.items[0].clientId").value(agent.get("clientId")))
                .andExpect(jsonPath("$.items[0].scopes[0]").value("payments:write"))
                .andExpect(jsonPath("$.items[0].ip").value("203.0.113.7"))
                .andExpect(jsonPath("$.items[0].result").value("denied"))
                .andExpect(jsonPath("$.items[0].details.reason").value("risky_scope"))
                .andExpect(jsonPath("$.items[0].time").isString());

        search("userId=" + kasun.getId() + "&type=login.failure")
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].agentName").doesNotExist())
                .andExpect(jsonPath("$.items[0].details.reason").value("bad_password"));
    }

    @Test
    void theTimeWindowIncludesBothEnds() throws Exception {
        audit.record(AuditEvent.of(AuditEventType.TOTP_ENABLED).withUser(kasun.getId()));
        Instant at = jdbc.queryForObject("select time from audit_events where user_id = ?"
                + " and event_type = 'totp.enabled'",
                java.sql.Timestamp.class, kasun.getId()).toInstant();
        String enabled = "type=totp.enabled&userId=" + kasun.getId();

        search(enabled + "&from=" + at + "&to=" + at).andExpect(jsonPath("$.total").value(1));
        search(enabled + "&from=" + at.plusMillis(1)).andExpect(jsonPath("$.total").value(0));
        search(enabled + "&to=" + at.minusMillis(1)).andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void pagesAreCappedAndCountTheWholeMatch() throws Exception {
        for (int i = 0; i < 3; i++) {
            audit.record(AuditEvent.of(AuditEventType.LOGIN_SUCCESS).withUser(kasun.getId())
                    .withDetails(Map.of("method", "passkey")));
        }

        search("userId=" + kasun.getId() + "&type=login.success&size=2&page=1")
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items.length()").value(1));
        search("userId=" + kasun.getId() + "&size=500").andExpect(jsonPath("$.size").value(100));
    }

    @Test
    void badFiltersGetFieldErrorsInsteadOfBeingIgnored() throws Exception {
        search("type=login.maybe&result=perhaps&userId=kasun&agentId=1&from=yesterday")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors.type").value("Unknown event type"))
                .andExpect(jsonPath("$.errors.result").value("Unknown result"))
                .andExpect(jsonPath("$.errors.userId").value("Not a valid id"))
                .andExpect(jsonPath("$.errors.agentId").value("Not a valid id"))
                .andExpect(jsonPath("$.errors.from").exists());

        search("from=2026-12-07T10:00:00Z&to=2026-12-07T09:00:00Z")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.to").exists());
    }

    @Test
    void theOptionsComeFromTheServer() throws Exception {
        mvc.perform(get("/admin/api/audit/options").session(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.types").value(hasItem("token.exchange_denied")))
                .andExpect(jsonPath("$.types.length()").value(AuditEventType.values().length))
                .andExpect(jsonPath("$.results[*]").value(contains("success", "failure", "denied", "blocked")));
    }

    @Test
    void onlyAdminsCanReadTheLog() throws Exception {
        mvc.perform(get("/admin/api/audit")).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/api/audit").session(session(kasun))).andExpect(status().isForbidden());
        mvc.perform(get("/admin/api/audit/options").session(session(kasun))).andExpect(status().isForbidden());
    }

    // Helpers

    private ResultActions search(String query) throws Exception {
        return mvc.perform(get("/admin/api/audit?" + query).session(adminSession));
    }

    private Map<String, String> registerMediBot() throws Exception {
        String body = mvc.perform(post("/admin/api/agents").session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"MediBot\",\"ownerUserId\":\"" + kasun.getId()
                                + "\",\"allowedScopes\":[\"doctors:read\",\"payments:write\"],"
                                + "\"riskyScopes\":[\"payments:write\"],"
                                + "\"redirectUris\":[\"http://localhost:3000/callback\"],\"expiresAt\":\""
                                + Instant.now().plus(Duration.ofDays(30))
                                + "\",\"allowedResources\":[\"https://mcp.medibot.local\"]}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return Map.of("id", JsonPath.read(body, "$.agent.id"), "clientId", JsonPath.read(body, "$.agent.clientId"));
    }

    private User newUser(String prefix) {
        return signupService.signup(prefix + "-" + UUID.randomUUID() + "@example.com", "correct horse battery");
    }

    private static MockHttpSession session(User user) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now());
        session.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");
        return session;
    }
}
