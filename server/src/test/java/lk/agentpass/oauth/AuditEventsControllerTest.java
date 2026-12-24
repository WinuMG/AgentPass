package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.delegation.AgentFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /audit/events} (Day 41): a trusted API reports a blocked tool call, and it appears in the audit log as
 * a denied row. Nobody else may write there, and nothing but the fixed shape gets in.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "agentpass.introspection-clients=medibot-mcp")
@AutoConfigureMockMvc
class AuditEventsControllerTest {

    private static final String API = "medibot-mcp";
    private static final String API_SECRET = "api-secret";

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
    private JsonMapper json;

    private User kasun;
    private Registered mediBot;

    @BeforeEach
    void setUp() {
        if (!clients.existsById(API)) {
            clients.save(Client.confidential(API, "MediBot MCP", ClientSecrets.hash(API_SECRET), List.of(), List.of(),
                    List.of()));
        }
        kasun = signupService.signup("kasun-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        mediBot = new AgentFixture(mvc, agentService).registerMediBot(kasun);
    }

    @Test
    void aReportFromTheTrustedApiIsADeniedRowWithTheUserAgentToolAndReason() throws Exception {
        report(API, API_SECRET, event()).andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(cookie().doesNotExist("AGENTPASS_SESSION"))
                .andExpect(request().sessionAttributeDoesNotExist(SessionKeys.USER_ID));

        Map<String, Object> row = jdbc.queryForMap("""
                select result, agent_id, client_id, scopes::text as scopes, details->>'tool' as tool,
                       details->>'reason' as reason, details->>'reported_by' as reported_by
                from audit_events where event_type = 'mcp.access_denied' and user_id = ?""", kasun.getId());
        assertThat(row).containsEntry("result", "denied")
                .containsEntry("agent_id", mediBot.agent().id())
                .containsEntry("client_id", mediBot.agent().clientId())
                .containsEntry("scopes", "{records:read}")
                .containsEntry("tool", "get_patient_record")
                .containsEntry("reason", "not_own_record")
                .containsEntry("reported_by", API);
        assertThat(AuditEventType.names()).contains("mcp.access_denied");
    }

    @Test
    void theCallerCannotChooseTheResult() throws Exception {
        Map<String, Object> event = event();
        event.put("result", "success");

        report(API, API_SECRET, event).andExpect(status().isNoContent());

        assertThat(jdbc.queryForList("select result from audit_events where user_id = ?"
                + " and event_type = 'mcp.access_denied'", String.class, kasun.getId())).containsExactly("denied");
    }

    @Test
    void onlyTheTrustedApiWithItsSecretMayReport() throws Exception {
        report(API, "wrong", event()).andExpect(status().isUnauthorized());
        mvc.perform(post("/audit/events").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(event()))).andExpect(status().isUnauthorized());
        // A confidential client that is not a trusted API: the agent itself, trying to tidy up its own record.
        report(mediBot.agent().clientId(), mediBot.clientSecret(), event()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("unauthorized_client"));
        // A public client has no secret to prove anything with.
        String publicApp = "public-" + UUID.randomUUID();
        clients.save(Client.publicClient(publicApp, "Public", List.of(AgentFixture.CALLBACK), List.of("openid"),
                List.of(GrantTypes.AUTHORIZATION_CODE)));
        mvc.perform(post("/audit/events").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString(
                        (publicApp + ":").getBytes(StandardCharsets.UTF_8)))
                .content(json.writeValueAsString(event()))).andExpect(status().is4xxClientError());

        assertThat(jdbc.queryForObject("select count(*) from audit_events where user_id = ?"
                + " and event_type = 'mcp.access_denied'", Integer.class, kasun.getId())).isZero();
    }

    @Test
    void aCallerWithoutCredentialsLearnsNothingAboutItsBody() throws Exception {
        mvc.perform(post("/audit/events").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"type", "user", "agent", "tool", "reason", "scope"})
    void aFieldOfTheWrongShapeIsRefusedWithoutWritingAnything(String field) throws Exception {
        Map<String, Object> event = event();
        event.put(field, field.equals("user") ? "not-a-uuid" : "bad value\nwith a fake log line");

        report(API, API_SECRET, event).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));

        assertThat(jdbc.queryForObject("select count(*) from audit_events where user_id = ?"
                + " and event_type = 'mcp.access_denied'", Integer.class, kasun.getId())).isZero();
    }

    @Test
    void onlyApiEventsMayBeReportedAndOnlyAsJsonObjects() throws Exception {
        Map<String, Object> event = event();
        event.put("type", "login.success");
        report(API, API_SECRET, event).andExpect(status().isBadRequest());

        Map<String, Object> missing = event();
        missing.remove("reason");
        report(API, API_SECRET, missing).andExpect(status().isBadRequest());

        Map<String, Object> notText = event();
        notText.put("tool", List.of("pay"));
        report(API, API_SECRET, notText).andExpect(status().isBadRequest());

        String tooLarge = "x".repeat(AuditEventsController.MAX_BODY_LENGTH + 1);
        for (String body : List.of("[]", "null", "\"text\"", "{", tooLarge)) {
            mvc.perform(reportRequest(API, API_SECRET).content(body)).andExpect(status().isBadRequest());
        }
        mvc.perform(post("/audit/events?type=mcp.access_denied").with(httpBasic(API, API_SECRET))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(event())))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/audit/events").with(httpBasic(API, API_SECRET))).andExpect(status().is4xxClientError());
    }

    @Test
    void anUnknownAgentIsKeptAsAClientIdWithoutAnAgentRow() throws Exception {
        Map<String, Object> event = event();
        event.put("agent", "agent-that-was-deleted");
        event.remove("client");
        event.remove("scope");

        report(API, API_SECRET, event).andExpect(status().isNoContent());

        Map<String, Object> row = jdbc.queryForMap("select agent_id, client_id, scopes from audit_events"
                + " where event_type = 'mcp.access_denied' and user_id = ?", kasun.getId());
        assertThat(row.get("agent_id")).isNull();
        assertThat(row.get("scopes")).isNull();
        assertThat(row).containsEntry("client_id", "agent-that-was-deleted");
    }

    @Test
    void anAllowedCallIsASuccessRowWithTheUserAgentAndTool() throws Exception {
        report(API, API_SECRET, granted()).andExpect(status().isNoContent());

        Map<String, Object> row = jdbc.queryForMap("""
                select result, agent_id, client_id, scopes::text as scopes, details::text as details
                from audit_events where event_type = 'mcp.access_granted' and user_id = ?""", kasun.getId());
        assertThat(row).containsEntry("result", "success")
                .containsEntry("agent_id", mediBot.agent().id())
                .containsEntry("client_id", mediBot.agent().clientId())
                .containsEntry("scopes", "{records:read}");
        assertThat(json.readValue((String) row.get("details"), Map.class))
                .isEqualTo(Map.of("tool", "get_patient_record", "reported_by", API));
    }

    @Test
    void anAllowedCallHasNoReasonAndItsResultCannotBeChosen() throws Exception {
        Map<String, Object> withReason = granted();
        withReason.put("reason", "not_own_record");
        report(API, API_SECRET, withReason).andExpect(status().isBadRequest());

        Map<String, Object> withResult = granted();
        withResult.put("result", "denied");
        report(API, API_SECRET, withResult).andExpect(status().isNoContent());

        assertThat(jdbc.queryForList("select result from audit_events where user_id = ?"
                + " and event_type = 'mcp.access_granted'", String.class, kasun.getId())).containsExactly("success");
    }

    @Test
    void onlyTheTrustedApiMayReportAnAllowedCall() throws Exception {
        report(API, "wrong", granted()).andExpect(status().isUnauthorized());
        report(mediBot.agent().clientId(), mediBot.clientSecret(), granted()).andExpect(status().isForbidden());

        assertThat(jdbc.queryForObject("select count(*) from audit_events where user_id = ?"
                + " and event_type = 'mcp.access_granted'", Integer.class, kasun.getId())).isZero();
    }

    // Helpers

    private Map<String, Object> granted() {
        Map<String, Object> event = event();
        event.put("type", "mcp.access_granted");
        event.remove("reason");
        return event;
    }

    private Map<String, Object> event() {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "mcp.access_denied");
        event.put("user", kasun.getId().toString());
        event.put("agent", mediBot.agent().clientId());
        event.put("client", mediBot.agent().clientId());
        event.put("tool", "get_patient_record");
        event.put("reason", "not_own_record");
        event.put("scope", "records:read");
        return event;
    }

    private ResultActions report(String clientId, String secret, Map<String, Object> event) throws Exception {
        return mvc.perform(reportRequest(clientId, secret).content(json.writeValueAsString(event)));
    }

    private static MockHttpServletRequestBuilder reportRequest(String clientId, String secret) {
        return post("/audit/events").with(httpBasic(clientId, secret)).contentType(MediaType.APPLICATION_JSON);
    }
}
