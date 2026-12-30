package lk.agentpass.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lk.agentpass.TestRoles;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.delegation.AgentFixture;
import lk.agentpass.roles.Role;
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

/** Policies in the console: create, read, change and end them, each with its audit row (test T04 of the v1.1 plan). */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class PolicyApiTest {

    private static final String POLICIES = "/admin/api/policies";
    private static final String ASK = "{\"actions\":[\"book_appointment\"]}";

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
    private Registered medibot;

    @BeforeEach
    void setUp() {
        admin = signup();
        TestRoles.makeAdmin(jdbc, admin.getId());
        session = session(admin);
        medibot = new AgentFixture(mvc, agentService).registerMediBot(admin);
    }

    /** Other test classes share this database, and one policy can be for every agent. */
    @AfterEach
    void noPolicies() {
        jdbc.update("delete from policies");
    }

    // Create and read

    @Test
    void aNewPolicyIsSavedShownAndLogged() throws Exception {
        String id = created(body("Bookings need a yes", "ACTION_APPROVAL", ASK, medibot));

        mvc.perform(get(POLICIES + "/" + id).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Bookings need a yes"))
                .andExpect(jsonPath("$.type").value("ACTION_APPROVAL"))
                .andExpect(jsonPath("$.config.actions", contains("book_appointment")))
                .andExpect(jsonPath("$.agents[*].name", contains("MediBot")))
                .andExpect(jsonPath("$.appliesToAll").value(false))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.readable").value(true))
                .andExpect(jsonPath("$.version").value(0));
        mvc.perform(get(POLICIES).session(session)).andExpect(jsonPath("$[*].id", contains(id)));
        assertThat(rows(id)).singleElement().asString().startsWith("policy.created success")
                .contains("\"name\": \"Bookings need a yes\"", medibot.agent().id().toString(), "book_appointment");
        assertThat(jdbc.queryForObject("select created_by from policies where id = ?::uuid", UUID.class, id))
                .isEqualTo(admin.getId());
    }

    @Test
    void theFormCanOfferEveryActionAndPermission() throws Exception {
        mvc.perform(get(POLICIES + "/options").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.actions[*].name", contains("search_doctors", "book_appointment",
                        "order_medicine", "pay", "get_patient_record")))
                .andExpect(jsonPath("$.actions[?(@.canAskApproval == true)].name", contains("book_appointment")))
                .andExpect(jsonPath("$.scopes[*].name", hasItem("medicine:order")))
                .andExpect(jsonPath("$.scopes[*].name", not(hasItem("email"))));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "``             | ACTION_APPROVAL   | {\"actions\":[\"book_appointment\"]} | name",
        "<b>Night</b>   | ACTION_APPROVAL   | {\"actions\":[\"book_appointment\"]} | name",
        "Night          | AMOUNT_LIMIT      | {\"max\":5}                          | type",
        "Night          | ACTION_APPROVAL   | {\"actions\":[\"order_medicine\"]}   | actions",
        "Night          | SCOPE_RESTRICTION | {\"scopes\":[\"medicine:odrer\"]}    | scopes",
        "Night          | TIME_WINDOW       | {\"actions\":[\"bok\"],\"start\":\"08:00\",\"end\":\"09:00\","
                + "\"timeZone\":\"UTC\"} | actions",
        "Night          | TIME_WINDOW       | null                                 | config"})
    void aBadPolicyIsRefusedAndNothingIsSaved(String name, String type, String config, String field)
            throws Exception {
        create(body(name, type, config, medibot)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors." + field).exists());

        assertThat(jdbc.queryForObject("select count(*) from policies", Integer.class)).isZero();
    }

    @Test
    void whoAPolicyIsForMustBeClear() throws Exception {
        String agent = "\"" + medibot.agent().id() + "\"";
        for (String subjects : List.of("\"appliesToAll\":true,\"agentIds\":[" + agent + "]",
                "\"appliesToAll\":false,\"agentIds\":[\"" + UUID.randomUUID() + "\"]",
                "\"appliesToAll\":false,\"agentIds\":[" + agent + "," + agent + "]",
                "\"appliesToAll\":false,\"agentIds\":[null]", "\"appliesToAll\":false", "\"agentIds\":[]")) {
            create("{\"name\":\"A\",\"type\":\"ACTION_APPROVAL\",\"enabled\":true,\"config\":" + ASK + "," + subjects
                    + "}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.agentIds").exists());
        }
        create("{\"name\":\"A\",\"type\":\"ACTION_APPROVAL\",\"config\":" + ASK
                + ",\"appliesToAll\":true,\"agentIds\":[]}").andExpect(jsonPath("$.errors.enabled").exists());
    }

    // Change and end

    @Test
    void aChangeNeedsTheNewestVersionAndKeepsTheType() throws Exception {
        String id = created(body("Hours", "ACTION_APPROVAL", ASK, medibot));
        String change = "{\"name\":\"For all\",\"type\":\"ACTION_APPROVAL\",\"config\":" + ASK
                + ",\"appliesToAll\":true,\"agentIds\":[],\"enabled\":false,\"version\":0}";

        change(id, change).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.name").value("For all")).andExpect(jsonPath("$.appliesToAll").value(true))
                .andExpect(jsonPath("$.agents").isEmpty()).andExpect(jsonPath("$.enabled").value(false));
        // The other administrator still has version 0 on the screen.
        change(id, change.replace("For all", "Mine")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("policy_changed"));
        change(id, change.replace("\"version\":0", "\"version\":null")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.version").exists());
        change(id, "{\"name\":\"X\",\"type\":\"SCOPE_RESTRICTION\",\"config\":{\"scopes\":[\"doctors:read\"]},"
                + "\"appliesToAll\":true,\"agentIds\":[],\"enabled\":true,\"version\":1}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.type").exists());

        mvc.perform(get(POLICIES + "/" + id).session(session)).andExpect(jsonPath("$.name").value("For all"));
        List<String> rows = rows(id);
        assertThat(rows).hasSize(2);
        assertThat(rows.getLast()).startsWith("policy.changed success").contains("\"before\": {", "\"after\": {",
                "\"name\": \"Hours\"", "\"name\": \"For all\"");
    }

    @Test
    void twoChangesAtTheSameMomentNeverOverwriteEachOther() throws Exception {
        String id = created(body("Hours", "ACTION_APPROVAL", ASK, medibot));
        List<Future<Integer>> answers = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
            for (int i = 0; i < 6; i++) {
                String change = body("Change " + i, "ACTION_APPROVAL", ASK, medibot).replace("\"enabled\"",
                        "\"version\":0,\"enabled\"");
                answers.add(pool.submit(() -> change(id, change).andReturn().getResponse().getStatus()));
            }
        }
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> answer : answers) {
            codes.add(answer.get());
        }
        assertThat(codes).containsOnlyOnce(200).containsOnly(200, 409);
        assertThat(rows(id)).hasSize(2);
    }

    @Test
    void anEndedPolicyIsGoneFromTheConsoleButStaysInTheDatabase() throws Exception {
        String id = created(body("Hours", "ACTION_APPROVAL", ASK, medibot));

        mvc.perform(delete(POLICIES + "/" + id).session(session).with(csrf())).andExpect(status().isNoContent());

        mvc.perform(get(POLICIES).session(session)).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get(POLICIES + "/" + id).session(session)).andExpect(status().isNotFound());
        change(id, body("X", "ACTION_APPROVAL", ASK, medibot)).andExpect(status().isNotFound());
        mvc.perform(delete(POLICIES + "/" + id).session(session).with(csrf())).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select retired_at is not null from policies where id = ?::uuid",
                Boolean.class, id)).isTrue();
        assertThat(rows(id)).hasSize(2).last().asString().startsWith("policy.retired success").contains("Hours");
    }

    /** The database refuses the audit row, as it would when the disk is full: then nothing may have changed. */
    @Test
    void withoutItsAuditRowNoPolicyChanges() throws Exception {
        String id = created(body("Hours", "ACTION_APPROVAL", ASK, medibot));
        jdbc.execute("""
                create function test_no_room() returns trigger language plpgsql as $$
                begin raise exception 'no room' using errcode = 'disk_full'; end $$""");
        jdbc.execute("create trigger test_no_room before insert on audit_events for each row"
                + " when (new.event_type like 'policy.%') execute function test_no_room()");
        try {
            create(body("Another", "ACTION_APPROVAL", ASK, medibot)).andExpect(status().isServiceUnavailable());
            change(id, body("Changed", "ACTION_APPROVAL", ASK, medibot).replace("\"enabled\"",
                    "\"version\":0,\"enabled\"")).andExpect(status().isServiceUnavailable());
            mvc.perform(delete(POLICIES + "/" + id).session(session).with(csrf()))
                    .andExpect(status().isServiceUnavailable());
        } finally {
            jdbc.execute("drop function test_no_room() cascade");
        }
        mvc.perform(get(POLICIES).session(session)).andExpect(jsonPath("$[*].name", contains("Hours")))
                .andExpect(jsonPath("$[0].version").value(0));
    }

    // Who sees what

    @Test
    void anAgentsOwnerSeesItsPoliciesButNotWhoElseTheyAreFor() throws Exception {
        User kumari = signup();
        TestRoles.give(jdbc, kumari.getId(), Role.DEVELOPER);
        Registered own = new AgentFixture(mvc, agentService).registerMediBot(kumari);
        String both = body("Both", "ACTION_APPROVAL", ASK, medibot).replace("\"agentIds\":[",
                "\"agentIds\":[\"" + own.agent().id() + "\",");
        created(both);
        created(body("Not hers", "ACTION_APPROVAL", ASK, medibot));
        created("{\"name\":\"Off\",\"type\":\"SCOPE_RESTRICTION\",\"config\":{\"scopes\":[\"payments:write\"]},"
                + "\"appliesToAll\":true,\"agentIds\":[],\"enabled\":false}");

        mvc.perform(get("/admin/api/agents/" + own.agent().id()).session(session(kumari)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("MediBot"))
                .andExpect(jsonPath("$.policies[*].name", contains("Both", "Off")))
                .andExpect(jsonPath("$.policies[0].agents").doesNotExist())
                .andExpect(jsonPath("$.policies[1].enabled").value(false));
        mvc.perform(get(POLICIES).session(session(kumari))).andExpect(status().isForbidden());
    }

    @Test
    void brokenSettingsAreShownSoSomebodyCanRepairThem() throws Exception {
        String id = created(body("Hours", "ACTION_APPROVAL", ASK, medibot));
        jdbc.update("update policies set config = '{\"actions\": 5}' where id = ?::uuid", id);

        mvc.perform(get(POLICIES).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].readable").value(false)).andExpect(jsonPath("$[0].config.actions").value(5));
        change(id, body("Hours", "ACTION_APPROVAL", ASK, medibot).replace("\"enabled\"", "\"version\":0,\"enabled\""))
                .andExpect(status().isOk()).andExpect(jsonPath("$.readable").value(true));
    }

    @Test
    void aDeletedAgentLeavesAPolicyForNobodyAndNeverForEverybody() throws Exception {
        String id = created(body("Hours", "ACTION_APPROVAL", ASK, medibot));

        agentService.delete(admin, medibot.agent().id(), "127.0.0.1");

        mvc.perform(get(POLICIES + "/" + id).session(session)).andExpect(jsonPath("$.agents").isEmpty())
                .andExpect(jsonPath("$.appliesToAll").value(false));
    }

    // Helpers

    private static String body(String name, String type, String config, Registered agent) {
        return "{\"name\":\"" + name + "\",\"type\":\"" + type + "\",\"config\":" + config
                + ",\"appliesToAll\":false,\"agentIds\":[\"" + agent.agent().id() + "\"],\"enabled\":true}";
    }

    private ResultActions create(String body) throws Exception {
        return mvc.perform(post(POLICIES).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private String created(String body) throws Exception {
        return JsonPath.read(create(body).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString(), "$.id");
    }

    private ResultActions change(String id, String body) throws Exception {
        return mvc.perform(put(POLICIES + "/" + id).session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private List<String> rows(String policyId) {
        return jdbc.queryForList("select event_type || ' ' || result || ' ' || details::text from audit_events"
                + " where details->>'policy_id' = ? and user_id = ? order by id", String.class, policyId,
                admin.getId());
    }

    private User signup() {
        return signupService.signup("policy-" + UUID.randomUUID() + "@example.com", "correct horse battery");
    }

    private static MockHttpSession session(User user) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now());
        session.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");
        return session;
    }
}
