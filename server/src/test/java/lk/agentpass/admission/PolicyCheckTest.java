package lk.agentpass.admission;

import static lk.agentpass.admission.ToolCheckFixture.decision;
import static lk.agentpass.delegation.AgentFixture.loggedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.ciba.AppointmentDetails;
import lk.agentpass.delegation.AgentFixture;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import lk.agentpass.oauth.TokenService;
import lk.agentpass.policy.PolicyDraft;
import lk.agentpass.policy.PolicyService;
import lk.agentpass.policy.PolicyService.Outcome;
import org.junit.jupiter.api.AfterEach;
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
import tools.jackson.databind.json.JsonMapper;

/** Policies in the check before every tool, and the approval for a booking (ADR 0007, second part). */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"agentpass.introspection-clients=tools-api", "AGENTPASS_MCP_CLIENT_ID=tools-api"})
@AutoConfigureMockMvc
class PolicyCheckTest {

    private static final String BOOK = "book_appointment";
    private static final String ASK = "{\"actions\":[\"book_appointment\"]}";
    private static final OffsetDateTime TEN = OffsetDateTime.parse("2027-01-11T10:00:00+05:30");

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
    private PolicyService policies;

    @Autowired
    private JdbcTemplate jdbc;

    private AgentFixture fixture;
    private ToolCheckFixture tools;
    private User kasun;
    private MockHttpSession kasunSession;
    private Registered medibot;
    private String loginToken;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new AgentFixture(mvc, agentService);
        tools = new ToolCheckFixture(mvc, tokens, agents, jdbc);
        kasun = signupService.signup("kasun-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        kasunSession = loggedIn(kasun);
        medibot = fixture.registerMediBot(kasun);
        loginToken = fixture.subjectToken(kasunSession, medibot, "openid doctors:read appointments:book", "1h");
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

    // A policy decides

    @Test
    void aForbiddenPermissionStopsTheToolAndTheLogNamesThePolicy() throws Exception {
        String token = delegated("appointments:book");
        assertThat(decision(tools.ask(token, BOOK, booking(TEN)))).isEqualTo("allowed allowed");

        UUID policy = policy("SCOPE_RESTRICTION", "{\"scopes\":[\"appointments:book\"]}");

        assertThat(decision(tools.ask(token, BOOK, booking(TEN)))).as("the very next call, with the same token")
                .isEqualTo("denied policy_scope_restriction");
        assertThat(decision(tools.ask(delegated("doctors:read"), "search_doctors"))).isEqualTo("allowed allowed");
        assertThat(jdbc.queryForList("select details->>'policy_id' from audit_events where agent_id = ?"
                + " and event_type = 'mcp.access_denied'", String.class, medibot.agent().id()))
                .containsExactly(policy.toString());
    }

    @Test
    void aChangedSwitchedOffOrEndedPolicyCountsForTheNextCall() throws Exception {
        String token = delegated("appointments:book");
        PolicyDraft on = draft("SCOPE_RESTRICTION", "{\"scopes\":[\"appointments:book\"]}", false, true);
        UUID id = policies.create(kasun, on, null).id();
        assertThat(decision(tools.ask(token, BOOK))).startsWith("denied");

        PolicyDraft off = new PolicyDraft(on.name(), on.type(), on.config(), false, on.agentIds(), false);
        assertThat(policies.change(kasun, id, 0, off, null)).isEqualTo(Outcome.DONE);
        assertThat(decision(tools.ask(token, BOOK))).startsWith("allowed");

        assertThat(policies.change(kasun, id, 1, on, null)).isEqualTo(Outcome.DONE);
        assertThat(decision(tools.ask(token, BOOK))).startsWith("denied");

        assertThat(policies.retire(kasun, id, null)).isEqualTo(Outcome.DONE);
        assertThat(decision(tools.ask(token, BOOK))).startsWith("allowed");
    }

    @Test
    void aPolicyIsForItsAgentsOrForEveryAgent() throws Exception {
        Registered other = fixture.registerMediBot(kasun);
        String otherToken = fixture.delegatedToken(other, fixture.subjectToken(kasunSession, other,
                "openid appointments:book", "1h"), "appointments:book");
        String forbidden = "{\"scopes\":[\"appointments:book\"]}";

        policy("SCOPE_RESTRICTION", forbidden);
        assertThat(decision(tools.ask(delegated("appointments:book"), BOOK))).startsWith("denied");
        assertThat(decision(tools.ask(otherToken, BOOK))).isEqualTo("allowed allowed");

        policies.create(kasun, draft("SCOPE_RESTRICTION", forbidden, true, true), null);
        assertThat(decision(tools.ask(otherToken, BOOK))).isEqualTo("denied policy_scope_restriction");
    }

    @Test
    void aPolicyNobodyCanReadStopsTheWholeAgent() throws Exception {
        String token = delegated("doctors:read");
        UUID id = policy("ACTION_APPROVAL", ASK);
        assertThat(decision(tools.ask(token, "search_doctors"))).isEqualTo("allowed allowed");

        jdbc.update("update policies set config = '{\"action\": \"book\"}' where id = ?", id);

        assertThat(decision(tools.ask(token, "search_doctors"))).isEqualTo("denied policy_unreadable");
    }

    @Test
    void noPolicyMakesAPaymentEasier() throws Exception {
        policy("ACTION_APPROVAL", ASK);
        policy("TIME_WINDOW", hours(-2, 2, "pay"));
        String payment = ToolCheckFixture.payment("ord-1", 1450, "City Pharmacy");

        assertThat(decision(tools.ask(tools.approval(kasun, medibot, "payments:write", null), "pay", payment)))
                .isEqualTo("denied approval_without_details");
        String approval = tools.paymentApproval(kasun, medibot, "ord-1", 1450, "City Pharmacy");
        assertThat(decision(tools.ask(approval, "pay", payment))).isEqualTo("allowed approved");
        assertThat(decision(tools.ask(approval, "pay", payment))).isEqualTo("denied approval_used");
    }

    // Approval for a booking

    @Test
    void aBookingWaitsForAnApprovalOfExactlyThatDoctorAndTime() throws Exception {
        policy("ACTION_APPROVAL", ASK);
        assertThat(decision(tools.ask(delegated("appointments:book"), BOOK, booking(TEN))))
                .isEqualTo("approval_required policy_action_approval");

        String approval = tools.approval(kasun, medibot, "appointments:book", perera(TEN).asClaim());
        String silva = booking(TEN).replace("dr-perera", "dr-silva").replace("Anil Perera", "Ruwan Silva");
        assertThat(decision(tools.ask(approval, BOOK, booking(TEN.plusHours(1))))).as("11:00")
                .isEqualTo("denied approval_mismatch");
        assertThat(decision(tools.ask(approval, BOOK, silva))).as("another doctor")
                .isEqualTo("denied approval_mismatch");
        assertThat(decision(tools.ask(approval, BOOK))).isEqualTo("denied approval_mismatch");

        // None of these used it up.
        assertThat(decision(tools.ask(approval, BOOK, booking(TEN)))).isEqualTo("allowed approved");
        assertThat(decision(tools.ask(approval, BOOK, booking(TEN)))).isEqualTo("denied approval_used");
    }

    @Test
    void outsideTheHoursABookingIsRefusedAlsoWithAnApproval() throws Exception {
        policy("ACTION_APPROVAL", ASK);
        String approval = tools.approval(kasun, medibot, "appointments:book", perera(TEN).asClaim());
        UUID closed = policy("TIME_WINDOW", hours(2, 4, BOOK));

        assertThat(decision(tools.ask(approval, BOOK, booking(TEN)))).isEqualTo("denied policy_time_window");
        assertThat(decision(tools.ask(delegated("appointments:book"), BOOK, booking(TEN))))
                .isEqualTo("denied policy_time_window");

        // The refusal did not use the approval up: inside the hours it still works.
        policies.retire(kasun, closed, null);
        policy("TIME_WINDOW", hours(-2, 2, BOOK));
        assertThat(decision(tools.ask(approval, BOOK, booking(TEN)))).isEqualTo("allowed approved");
    }

    @Test
    void theAgentMayAskForABookingOnlyWhenAPolicyWantsIt() throws Exception {
        String details = "[" + booking(TEN) + "]";
        askApproval("appointments:book", details).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_scope"))
                .andExpect(jsonPath("$.error_description").value(containsString("CIBA is for risky actions")));

        policy("ACTION_APPROVAL", ASK);
        askApproval("doctors:read", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_scope"));
        askApproval("payments:write", details).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_authorization_details"));
        askApproval("appointments:book", details).andExpect(status().isOk());

        mvc.perform(get("/api/approvals").session(kasunSession)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].bindingMessage").value("Book Dr. Anil Perera on 11 Jan 2027 at 10:00"))
                .andExpect(jsonPath("$[0].appointment.doctor").value("Dr. Anil Perera"))
                .andExpect(jsonPath("$[0].appointment.startsAt").value("2027-01-11T10:00:00+05:30"))
                .andExpect(jsonPath("$[0].payment").value((Object) null))
                .andExpect(jsonPath("$[0].scopes[0].risky").value(true));
    }

    /** A policy only makes things stricter: it cannot open a booking that Kasun never allowed. */
    @Test
    void anApprovalNeverReplacesTheConsent() throws Exception {
        User nimal = signupService.signup("nimal-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        fixture.subjectToken(loggedIn(nimal), medibot, "openid doctors:read", "1h");
        policy("ACTION_APPROVAL", ASK);

        ask(nimal, "appointments:book", "[" + booking(TEN) + "]").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error_description").value(containsString("Not allowed by the user's consent")));
    }

    // Helpers

    private String delegated(String scope) throws Exception {
        return fixture.delegatedToken(medibot, loginToken, scope);
    }

    private static AppointmentDetails perera(OffsetDateTime at) {
        return new AppointmentDetails("dr-perera", "Dr. Anil Perera", at);
    }

    private static String booking(OffsetDateTime at) {
        return JsonMapper.shared().writeValueAsString(perera(at).fields());
    }

    private UUID policy(String type, String config) {
        return policies.create(kasun, draft(type, config, false, true), null).id();
    }

    private PolicyDraft draft(String type, String config, boolean forAll, boolean enabled) {
        return new PolicyDraft("Test", type, JsonMapper.shared().readTree(config), forAll,
                forAll ? List.of() : List.of(medibot.agent().id()), enabled);
    }

    /** A window around or after this moment, in hours from now. */
    private static String hours(int from, int to, String action) {
        DateTimeFormatter time = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC);
        Instant now = Instant.now();
        return "{\"actions\":[\"" + action + "\"],\"start\":\"" + time.format(now.plusSeconds(from * 3600L))
                + "\",\"end\":\"" + time.format(now.plusSeconds(to * 3600L)) + "\",\"timeZone\":\"UTC\"}";
    }

    private ResultActions askApproval(String scope, String details) throws Exception {
        return ask(kasun, scope, details);
    }

    private ResultActions ask(User person, String scope, String details) throws Exception {
        Map<String, String> form = new LinkedHashMap<>(Map.of("login_hint", person.getEmail(), "scope", scope));
        if (details == null) {
            form.put("binding_message", "Something");
        } else {
            form.put("authorization_details", details);
        }
        var request = post("/bc-authorize").with(httpBasic(medibot.agent().clientId(), medibot.clientSecret()))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED);
        form.forEach(request::formField);
        return mvc.perform(request);
    }
}
