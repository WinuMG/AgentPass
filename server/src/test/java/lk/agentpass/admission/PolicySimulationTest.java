package lk.agentpass.admission;

import static lk.agentpass.admission.ToolCheckFixture.decision;
import static lk.agentpass.delegation.AgentFixture.loggedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import lk.agentpass.TestRoles;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.delegation.AgentFixture;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import lk.agentpass.oauth.TokenService;
import lk.agentpass.policy.PolicyDraft;
import lk.agentpass.policy.PolicyService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/** The playground says what the real check would say, and does nothing (test T08 of the v1.1 plan). */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"agentpass.introspection-clients=tools-api", "AGENTPASS_MCP_CLIENT_ID=tools-api"})
@AutoConfigureMockMvc
class PolicySimulationTest {

    private static final List<String> ACTIONS = List.of("search_doctors", "book_appointment", "pay", "order_medicine");
    private static final String SCOPES = "openid doctors:read appointments:book medicine:order payments:write";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private TokenService tokens;

    @Autowired
    private AgentAccess agents;

    @Autowired
    private AgentCallCounter calls;

    @Autowired
    private PolicyService policies;

    @Autowired
    private JdbcTemplate jdbc;

    private ToolCheckFixture tools;
    private User admin;
    private MockHttpSession session;
    private Registered medibot;
    private UUID id;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        AgentFixture fixture = new AgentFixture(mvc, agentService);
        tools = new ToolCheckFixture(mvc, tokens, agents, jdbc);
        admin = signupService.signup("playground-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        TestRoles.makeAdmin(jdbc, admin.getId());
        session = loggedIn(admin);
        session.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");
        medibot = fixture.registerMediBot(admin);
        id = medibot.agent().id();
        // As an agent whose person allowed it everything it may ask for.
        String login = fixture.subjectToken(loggedIn(admin), medibot, SCOPES, "1h");
        token = fixture.delegatedToken(medibot, login, "doctors:read appointments:book medicine:order");
        if (!clients.existsById(ToolCheckFixture.API)) {
            clients.save(Client.confidential(ToolCheckFixture.API, ToolCheckFixture.API,
                    ClientSecrets.hash(ToolCheckFixture.SECRET), List.of(), List.of(), List.of()));
        }
    }

    /** Other test classes share this database, and one policy can be for every agent. */
    @AfterEach
    void noPolicies() {
        jdbc.update("delete from policies");
    }

    @Test
    void itSaysWhatTheRealCheckSays() throws Exception {
        assertSame("without a policy");

        UUID ask = policy("ACTION_APPROVAL", "{\"actions\":[\"book_appointment\"]}", true);
        assertSame("a person must approve bookings");
        UUID open = policy("TIME_WINDOW", hours(-2, 2), true);
        assertSame("inside the allowed hours");
        UUID closed = policy("TIME_WINDOW", hours(2, 4), true);
        assertSame("outside the allowed hours");
        jdbc.update("update policies set enabled = false where id = ?", closed);
        assertSame("a policy that is switched off");
        policy("SCOPE_RESTRICTION", "{\"scopes\":[\"doctors:read\"]}", true);
        assertSame("a forbidden permission");
        jdbc.update("update policies set config = '{}' where id = ?", open);
        assertSame("a policy nobody can read");
        policies.retire(admin, ask, null);
        policies.retire(admin, open, null);
        agentService.suspend(admin, id, "Test", null);
        assertSame("a suspended agent");
    }

    @Test
    void itNamesThePolicyThatDecides() throws Exception {
        policy("ACTION_APPROVAL", "{\"actions\":[\"book_appointment\"]}", true);
        UUID forbidden = policy("SCOPE_RESTRICTION", "{\"scopes\":[\"appointments:book\"]}", true);

        simulate(id, "book_appointment", null).andExpect(jsonPath("$.decision").value("denied"))
                .andExpect(jsonPath("$.reasonCode").value("policy_scope_restriction"))
                .andExpect(jsonPath("$.policy.id").value(forbidden.toString()))
                .andExpect(jsonPath("$.policy.name").value("SCOPE RESTRICTION"));
        simulate(id, "search_doctors", null).andExpect(jsonPath("$.decision").value("allowed"))
                .andExpect(jsonPath("$.policy").value(nullValue()));
    }

    @Test
    void anotherMomentCanHaveAnotherAnswer() throws Exception {
        policy("TIME_WINDOW", "{\"actions\":[\"book_appointment\"],\"start\":\"08:00\",\"end\":\"18:00\","
                + "\"timeZone\":\"Asia/Colombo\"}", true);
        // A Monday some days ahead, while the agent is still allowed to act.
        String day = OffsetDateTime.now(ZoneOffset.ofHoursMinutes(5, 30)).plusDays(3).toLocalDate().toString();

        simulate(id, "book_appointment", day + "T10:00:00+05:30").andExpect(jsonPath("$.decision").value("allowed"));
        simulate(id, "book_appointment", day + "T18:00:00+05:30").andExpect(jsonPath("$.decision").value("denied"));

        Instant afterItsEnd = medibot.agent().expiresAt().plusSeconds(1);
        simulate(id, "search_doctors", afterItsEnd.toString())
                .andExpect(jsonPath("$.reasonCode").value("token_inactive"));
    }

    @Test
    void itDoesNothing() throws Exception {
        String approval = tools.paymentApproval(admin, medibot, "ord-1", 1450, "City Pharmacy");
        policy("ACTION_APPROVAL", "{\"actions\":[\"book_appointment\"]}", true);
        long rows = auditRows();

        for (String action : ACTIONS) {
            simulate(id, action, null).andExpect(status().isOk());
        }

        assertThat(auditRows()).as("no token, no approval, nothing written down").isEqualTo(rows);
        assertThat(calls.current(id).count()).as("the limit").isZero();
        assertThat(decision(tools.ask(approval, "pay", ToolCheckFixture.payment("ord-1", 1450, "City Pharmacy"))))
                .as("an approval that waits is still good").isEqualTo("allowed approved");
    }

    @ParameterizedTest
    @CsvSource({"action, fly_to_the_moon,", "action,,", "at, search_doctors, yesterday",
        "at, search_doctors, 2040-01-01T00:00:00Z", "at, search_doctors, -1000000000-01-01T00:00:00Z"})
    void aQuestionThatMakesNoSenseIsRefused(String field, String action, String at) throws Exception {
        simulate(id, action, at).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors." + field).exists());
    }

    @Test
    void anAgentThatIsNotThereIsNotFound() throws Exception {
        simulate(null, "pay", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.agentId").exists());
        simulate(UUID.randomUUID(), "pay", null).andExpect(status().isNotFound());
    }

    private void assertSame(String when) throws Exception {
        for (String action : List.of("search_doctors", "book_appointment", "order_medicine")) {
            assertThat(simulated(action)).as(when + ": " + action).isEqualTo(decision(tools.ask(token, action)));
        }
        // An agent never gets a payment token without an approval, so the real check is asked with one.
        String approval = tools.paymentApproval(admin, medibot, "ord-1", 1450, "City Pharmacy");
        String real = decision(tools.ask(approval, "pay", ToolCheckFixture.payment("ord-1", 1450, "City Pharmacy")));
        assertThat(simulated("pay")).as(when + ": pay")
                .isEqualTo(real.equals("allowed approved") ? "approval_required risky_scope" : real);
    }

    private String simulated(String action) throws Exception {
        return decision(simulate(id, action, null).andExpect(status().isOk()));
    }

    private ResultActions simulate(UUID agent, String action, String at) throws Exception {
        String body = "{\"agentId\":" + quoted(agent) + ",\"action\":" + quoted(action) + ",\"at\":" + quoted(at) + "}";
        return mvc.perform(post("/admin/api/policies/simulate").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String quoted(Object value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    private UUID policy(String type, String config, boolean enabled) {
        String name = type.replace('_', ' ');
        return policies.create(admin, new PolicyDraft(name, type, JsonMapper.builder().build().readTree(config), false,
                List.of(id), enabled), null).id();
    }

    /** Allowed hours for bookings, from now minus or plus so many hours. */
    private static String hours(int from, int until) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        DateTimeFormatter time = DateTimeFormatter.ofPattern("HH:mm");
        return "{\"actions\":[\"book_appointment\"],\"start\":\"" + now.plus(Duration.ofHours(from)).format(time)
                + "\",\"end\":\"" + now.plus(Duration.ofHours(until)).format(time) + "\",\"timeZone\":\"UTC\"}";
    }

    private long auditRows() {
        return jdbc.queryForObject("select count(*) from audit_events", Long.class);
    }
}
