package lk.agentpass.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lk.agentpass.TestRoles;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.delegation.AgentFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** The Security page: every number is a number of rows in the audit log (test T08 of the v1.1 plan). */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class SecuritySummaryTest {

    /** Long ago, so the rows of other tests, which share this database, are never counted. */
    private static final Instant START = Instant.parse("2020-03-01T10:00:00Z");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private JdbcTemplate jdbc;

    private MockHttpSession session;
    private UUID medibot;
    private UUID other;
    /** Each test looks at a day of its own: rows of the audit log cannot be deleted. */
    private Instant day;

    @BeforeEach
    void setUp() {
        User admin = signupService.signup("security-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        TestRoles.makeAdmin(jdbc, admin.getId());
        session = AgentFixture.loggedIn(admin);
        session.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");
        AgentFixture fixture = new AgentFixture(mvc, agentService);
        medibot = fixture.registerMediBot(admin).agent().id();
        other = fixture.registerMediBot(admin).agent().id();
        Timestamp last = jdbc.queryForObject("select max(time) from audit_events where time < '2024-01-01'",
                Timestamp.class);
        day = last == null ? START : last.toInstant().plus(Duration.ofDays(60));
    }

    @Test
    void eachNumberIsTheNumberOfRowsInTheAuditLog() throws Exception {
        for (int i = 0; i < 3; i++) {
            event("mcp.access_denied", medibot, i);
        }
        event("mcp.access_denied", other, 4);
        event("mcp.access_denied", null, 5);
        event("agent.limit_reached", medibot, 6);
        event("agent.limit_reached", other, 7);
        event("agent.suspended", medibot, 8);
        // Not a refusal, and outside the period.
        event("mcp.access_granted", medibot, 9);
        event("mcp.approval_required", medibot, 10);
        event("mcp.access_denied", medibot, -1);
        event("mcp.access_denied", medibot, 61);

        ResultActions summary = ask("/admin/api/security/summary", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.refusedCalls").value(5))
                .andExpect(jsonPath("$.limitsReached").value(2))
                .andExpect(jsonPath("$.suspensions").value(1))
                .andExpect(jsonPath("$.agents", hasSize(2)))
                .andExpect(jsonPath("$.agents[0].agentId").value(medibot.toString()))
                .andExpect(jsonPath("$.agents[0].agentName").value("MediBot"))
                .andExpect(jsonPath("$.agents[0].count").value(3));

        assertThat(number(summary, "$.refusedCalls")).isEqualTo(inAuditLog("&type=mcp.access_denied"));
        assertThat(number(summary, "$.limitsReached")).isEqualTo(inAuditLog("&type=agent.limit_reached"));
        assertThat(number(summary, "$.suspensions")).isEqualTo(inAuditLog("&type=agent.suspended"));
        assertThat(number(summary, "$.agents[0].count"))
                .isEqualTo(inAuditLog("&type=mcp.access_denied&agentId=" + medibot));
    }

    @Test
    void theListHoldsExactlyWhatWasCountedAndEachRowOpensInTheAuditLog() throws Exception {
        event("mcp.access_denied", medibot, 1);
        event("agent.limit_reached", medibot, 2);
        event("agent.suspended", medibot, 3);
        event("mcp.access_granted", medibot, 4);

        ResultActions all = ask("/admin/api/security/events", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items[0].type").value("agent.suspended"))
                .andExpect(jsonPath("$.items[*].type",
                        containsInAnyOrder("mcp.access_denied", "agent.limit_reached", "agent.suspended")));
        ask("/admin/api/security/events", "&type=agent.limit_reached").andExpect(jsonPath("$.total").value(1));
        ask("/admin/api/security/events", "&size=1&page=1").andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].type").value("agent.limit_reached"));

        long id = number(all, "$.items[0].id");
        mvc.perform(get("/admin/api/audit?id=" + id).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value((int) id));
    }

    @Test
    void withoutAPeriodItIsTheLastDay() throws Exception {
        Instant before = Instant.now().minus(Duration.ofDays(1));

        String body = mvc.perform(get("/admin/api/security/summary").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(Instant.parse(JsonPath.read(body, "$.from")))
                .isBetween(before.minusSeconds(1), Instant.now().minus(Duration.ofDays(1)).plusSeconds(1));
        assertThat(JsonPath.<List<?>>read(body, "$.agents")).hasSizeLessThanOrEqualTo(5);
    }

    @ParameterizedTest
    @CsvSource({
        "from=2026-01-01T00:00:00Z&to=2026-01-31T00:00:00Z, 200, ",
        "from=2026-01-01T00:00:00Z&to=2026-02-01T00:00:00Z, 400, from",
        "from=2026-01-02T00:00:00Z&to=2026-01-01T00:00:00Z, 400, to",
        "from=yesterday, 400, from",
        "to=tomorrow, 400, to"})
    void aPeriodHasAtMost30Days(String query, int expected, String field) throws Exception {
        for (String path : List.of("summary", "events")) {
            ResultActions answer = mvc.perform(get("/admin/api/security/" + path + "?" + query).session(session))
                    .andExpect(status().is(expected));
            if (field != null) {
                answer.andExpect(jsonPath("$.errors." + field).exists());
            }
        }
    }

    @Test
    void theListOffersNoOtherEvent() throws Exception {
        for (String type : List.of("login.failure", "nonsense")) {
            ask("/admin/api/security/events", "&type=" + type).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.type").exists());
        }
    }

    private void event(String type, UUID agent, int minute) {
        jdbc.update("insert into audit_events (time, event_type, agent_id, result) values (?, ?, ?, 'denied')",
                Timestamp.from(day.plus(Duration.ofMinutes(minute))), type, agent);
    }

    private ResultActions ask(String path, String more) throws Exception {
        return mvc.perform(get(path + "?from=" + day + "&to=" + day.plus(Duration.ofHours(1)) + more)
                .session(session));
    }

    private long inAuditLog(String more) throws Exception {
        return number(ask("/admin/api/audit", more).andExpect(status().isOk()), "$.total");
    }

    private static long number(ResultActions answer, String path) throws Exception {
        return ((Number) JsonPath.read(answer.andReturn().getResponse().getContentAsString(), path)).longValue();
    }
}
