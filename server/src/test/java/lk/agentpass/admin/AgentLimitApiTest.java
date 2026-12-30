package lk.agentpass.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** The limit of an agent on its page in the console (ADR 0009). */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class AgentLimitApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private JdbcTemplate jdbc;

    private User admin;
    private MockHttpSession session;
    private UUID id;

    @BeforeEach
    void setUp() {
        admin = signupService.signup("limits-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        TestRoles.makeAdmin(jdbc, admin.getId());
        session = AgentFixture.loggedIn(admin);
        session.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");
        id = new AgentFixture(mvc, agentService).registerMediBot(admin).agent().id();
    }

    @Test
    void aNewAgentShowsTheDefaultLimit() throws Exception {
        mvc.perform(get("/admin/api/agents/" + id).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("MediBot"))
                .andExpect(jsonPath("$.limit.enabled").value(true))
                .andExpect(jsonPath("$.limit.perMinute").value(60))
                .andExpect(jsonPath("$.limit.version").value(0))
                .andExpect(jsonPath("$.limit.used").value(0))
                .andExpect(jsonPath("$.limit.resetsAt").value(nullValue()));
    }

    @Test
    void aChangeIsSavedShownAndLoggedWithWhatItWasBefore() throws Exception {
        change("{\"enabled\":true,\"perMinute\":10,\"version\":0}").andExpect(status().isOk())
                .andExpect(jsonPath("$.perMinute").value(10)).andExpect(jsonPath("$.version").value(1));
        change("{\"enabled\":false,\"perMinute\":10,\"version\":1}").andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false)).andExpect(jsonPath("$.version").value(2));

        assertThat(jdbc.queryForList("""
                select concat_ws(' ', user_id, details->'before'->>'per_minute', details->'after'->>'per_minute',
                       details->'after'->>'enabled')
                from audit_events where event_type = 'agent.limit_changed' and agent_id = ? order by id""",
                String.class, id))
                .containsExactly(admin.getId() + " 60 10 true", admin.getId() + " 10 10 false");
    }

    @Test
    void aChangeBasedOnAnOldVersionIsRefused() throws Exception {
        change("{\"enabled\":true,\"perMinute\":10,\"version\":0}").andExpect(status().isOk());

        change("{\"enabled\":true,\"perMinute\":500,\"version\":0}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("limit_changed"));

        assertThat(jdbc.queryForObject("select per_minute_limit from agent_quotas where agent_id = ?", Integer.class,
                id)).isEqualTo(10);
    }

    /** There is no row to lock before the first change, so the agent's row is the one that makes them take turns. */
    @Test
    void ofTwoFirstChangesAtTheSameMomentOneWins() throws Exception {
        List<Integer> answers = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> both = new ArrayList<>();
            for (int perMinute : new int[] {5, 7}) {
                String body = "{\"enabled\":true,\"perMinute\":" + perMinute + ",\"version\":0}";
                both.add(threads.submit(() -> change(body).andReturn().getResponse().getStatus()));
            }
            for (Future<Integer> one : both) {
                answers.add(one.get());
            }
        }

        assertThat(answers).containsExactlyInAnyOrder(200, 409);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "{\"enabled\":true,\"perMinute\":0,\"version\":0}|perMinute",
        "{\"enabled\":true,\"perMinute\":10001,\"version\":0}|perMinute",
        "{\"enabled\":true,\"version\":0}|perMinute",
        "{\"perMinute\":10,\"version\":0}|enabled",
        "{\"enabled\":true,\"perMinute\":10}|version"})
    void aLimitThatMakesNoSenseIsRefused(String body, String field) throws Exception {
        change(body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors." + field).exists());

        assertThat(jdbc.queryForObject("select count(*) from agent_quotas where agent_id = ?", Integer.class, id))
                .isZero();
    }

    @Test
    void anAgentThatIsNotThereHasNoLimitToChange() throws Exception {
        id = UUID.randomUUID();

        change("{\"enabled\":true,\"perMinute\":10,\"version\":0}").andExpect(status().isNotFound());
    }

    /** The database refuses the audit row, as it would when the disk is full: then nothing may have changed. */
    @Test
    void withoutItsAuditRowTheLimitStays() throws Exception {
        jdbc.execute("""
                create function test_no_room() returns trigger language plpgsql as $$
                begin raise exception 'no room' using errcode = 'disk_full'; end $$""");
        jdbc.execute("create trigger test_no_room before insert on audit_events for each row"
                + " when (new.event_type = 'agent.limit_changed') execute function test_no_room()");
        try {
            change("{\"enabled\":false,\"perMinute\":10,\"version\":0}").andExpect(status().isServiceUnavailable());
        } finally {
            jdbc.execute("drop function test_no_room() cascade");
        }
        assertThat(jdbc.queryForObject("select count(*) from agent_quotas where agent_id = ?", Integer.class, id))
                .isZero();
    }

    private ResultActions change(String body) throws Exception {
        return mvc.perform(put("/admin/api/agents/" + id + "/limit").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
