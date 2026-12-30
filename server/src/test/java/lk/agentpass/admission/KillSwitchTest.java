package lk.agentpass.admission;

import static lk.agentpass.admission.ToolCheckFixture.decision;
import static lk.agentpass.admission.ToolCheckFixture.payment;
import static lk.agentpass.delegation.AgentFixture.fields;
import static lk.agentpass.delegation.AgentFixture.loggedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Outcome;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.ciba.CibaRequests;
import lk.agentpass.delegation.AgentFixture;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import lk.agentpass.oauth.GrantTypes;
import lk.agentpass.oauth.TokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

/** Suspending an agent (ADR 0008): what it held before never works again, also after it is activated. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"agentpass.introspection-clients=tools-api,other-api",
    "AGENTPASS_MCP_CLIENT_ID=tools-api", "agentpass.ciba-poll-interval=1s"})
@AutoConfigureMockMvc
class KillSwitchTest {

    private static final String PHARMACY = "City Pharmacy";
    private static final String SCOPES = "openid doctors:read appointments:book";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private AgentAccess agents;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private TokenService tokens;

    @Autowired
    private CibaRequests approvals;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private JdbcTemplate jdbc;

    private AgentFixture fixture;
    private ToolCheckFixture tools;
    private User kasun;
    private MockHttpSession kasunSession;
    private Registered medibot;
    private String login;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new AgentFixture(mvc, agentService);
        tools = new ToolCheckFixture(mvc, tokens, agents, jdbc);
        kasun = signupService.signup("kasun-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        kasunSession = loggedIn(kasun);
        medibot = fixture.registerMediBot(kasun);
        login = fixture.subjectToken(kasunSession, medibot, SCOPES, "1h");
        if (!clients.existsById("tools-api")) {
            clients.save(Client.confidential("tools-api", "Tools", ClientSecrets.hash("tools-api-secret"), List.of(),
                    List.of(), List.of()));
        }
    }

    private void suspend() {
        assertThat(agentService.suspend(kasun, medibot.agent().id(), "It books at night", "127.0.0.1"))
                .isEqualTo(Outcome.DONE);
    }

    private void activate() {
        assertThat(agentService.activate(kasun, medibot.agent().id(), "127.0.0.1")).isEqualTo(Outcome.DONE);
    }

    @Test
    void everyTokenFromBeforeStaysDeadAlsoAfterTheAgentIsActivatedAgain() throws Exception {
        String actor = fixture.actorToken(medibot);
        String small = fixture.delegatedToken(medibot, login, "doctors:read");
        String approved = tools.paymentApproval(kasun, medibot, "ord-1", 1450, PHARMACY);
        assertThat(decision(tools.ask(small, "search_doctors"))).isEqualTo("allowed allowed");

        suspend();
        assertAllDead(actor, small, approved);
        activate();
        assertAllDead(actor, small, approved);

        // Kasun logs in to MediBot again; the permission given before still counts.
        String again = fixture.subjectToken(kasunSession, medibot, SCOPES, "1h");
        assertThat(decision(tools.ask(fixture.delegatedToken(medibot, again, "doctors:read"), "search_doctors")))
                .isEqualTo("allowed allowed");
        // His old login is not good for a new small token, even together with the agent's new one.
        fixture.exchange(medibot, fields(login, fixture.actorToken(medibot)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_grant"));
        fixture.exchange(medibot, fields(again, actor))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_grant"));
    }

    private void assertAllDead(String actor, String small, String approved) throws Exception {
        assertThat(decision(tools.ask(small, "search_doctors"))).isEqualTo("denied token_inactive");
        assertThat(decision(tools.ask(approved, "pay", payment("ord-1", 1450, PHARMACY))))
                .isEqualTo("denied token_inactive");
        for (String token : List.of(login, actor, small, approved)) {
            fixture.introspect(token, "tools-api", "tools-api-secret")
                    .andExpect(jsonPath("$.active").value(false));
        }
        mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + login))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void anApprovalAskedForBeforeCanNoLongerBeGivenOrCollected() throws Exception {
        String waiting = askApproval();
        String waitingId = onlyRequest();
        suspend();
        activate();

        // Not on Kasun's phone, and not approved if the phone still shows it.
        mvc.perform(get("/api/approvals").session(kasunSession)).andExpect(jsonPath("$.length()").value(0));
        Thread.sleep(1100);
        approve(waitingId);
        assertThat(collect(waiting)).isEqualTo("access_denied");

        // Approved in time, but not collected before the suspension.
        String approvedInTime = askApproval();
        approve(onlyRequest());
        suspend();
        activate();
        Thread.sleep(1100);
        assertThat(collect(approvedInTime)).isEqualTo("access_denied");
        assertThat(jdbc.queryForObject("select count(*) from audit_events where event_type = 'token.issued' and"
                + " agent_id = ? and details->>'grant_type' = 'ciba'", Long.class, medibot.agent().id())).isZero();
    }

    private String askApproval() throws Exception {
        return JsonPath.read(mvc.perform(post("/bc-authorize")
                        .with(httpBasic(medibot.agent().clientId(), medibot.clientSecret()))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("login_hint", kasun.getEmail()).formField("scope", "payments:write")
                        .formField("authorization_details", "[" + payment("ord-1", 1450, PHARMACY) + "]"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.auth_req_id");
    }

    private String onlyRequest() {
        return approvals.pendingFor(kasun.getId()).stream().filter(ticket -> agents.agentOf(ticket.clientId())
                .orElseThrow().getAuthGeneration() == ticket.agentGeneration()).findFirst().orElseThrow().requestId();
    }

    /** The decision as it is stored, past the page's own checks: collecting it must be refused by itself. */
    private void approve(String requestId) {
        String hash = redis.opsForValue().get("ciba-request:" + requestId);
        if (hash != null) {
            redis.opsForHash().put("ciba:" + hash, "status", "approved");
        }
    }

    private String collect(String authReqId) throws Exception {
        return JsonPath.read(mvc.perform(post("/token")
                        .with(httpBasic(medibot.agent().clientId(), medibot.clientSecret()))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", GrantTypes.CIBA).formField("auth_req_id", authReqId))
                .andReturn().getResponse().getContentAsString(), "$.error");
    }

    @Test
    void aTokenMadeWhileTheSwitchWasPressedNeverComesAlive() throws Exception {
        // The request read the agent just before, and signs the token just after.
        Agent before = agents.agentOf(medibot.agent().clientId()).orElseThrow();
        UUID consent = jdbc.queryForObject("select id from consents where agent_id = ?", UUID.class, before.getId());
        suspend();
        String late = tokens.issueDelegatedToken(kasun.getId(), before, AgentFixture.RESOURCE,
                List.of("doctors:read"), consent, null, Instant.now().plus(Duration.ofHours(1))).value();

        assertThat(decision(tools.ask(late, "search_doctors"))).isEqualTo("denied token_inactive");
        activate();
        assertThat(decision(tools.ask(late, "search_doctors"))).isEqualTo("denied token_inactive");
    }

    @Test
    void anAgentTokenFromVersion10IsRefused() throws Exception {
        String old = tokens.issueAccessToken(kasun.getId().toString(), medibot.agent().clientId(),
                List.of("doctors:read"), Instant.now(), AgentFixture.RESOURCE, null).value();

        assertThat(decision(tools.ask(old, "search_doctors"))).isEqualTo("denied token_inactive");
        assertThat(tools.toolRows(medibot)).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("reason", "old_agent_token"));
    }

    @Test
    void anotherAgentGoesOnWorking() throws Exception {
        Registered other = fixture.registerMediBot(kasun);
        String otherLogin = fixture.subjectToken(kasunSession, other, SCOPES, "1h");
        String small = fixture.delegatedToken(other, otherLogin, "doctors:read");

        suspend();

        assertThat(decision(tools.ask(small, "search_doctors"))).isEqualTo("allowed allowed");
    }

    @Test
    void twentyPressesAtTheSameMomentCountOnce() throws Exception {
        List<Future<Outcome>> presses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            for (int i = 0; i < 20; i++) {
                presses.add(pool.submit(() -> agentService.suspend(kasun, medibot.agent().id(), "Now", "127.0.0.1")));
            }
        }
        for (Future<Outcome> press : presses) {
            assertThat(press.get()).isEqualTo(Outcome.DONE);
        }

        Map<String, Object> row = jdbc.queryForMap("select auth_generation, (select count(*) from audit_events e"
                + " where e.agent_id = a.id and event_type = 'agent.suspended') as rows from agents a where id = ?",
                medibot.agent().id());
        assertThat(row).containsEntry("auth_generation", 2L).containsEntry("rows", 1L);
    }
}
