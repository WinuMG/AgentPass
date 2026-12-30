package lk.agentpass.admission;

import static lk.agentpass.admission.ToolCheckFixture.decision;
import static lk.agentpass.admission.ToolCheckFixture.payment;
import static lk.agentpass.delegation.AgentFixture.loggedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.agents.AgentQuotas;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.delegation.AgentFixture;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import lk.agentpass.oauth.TokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

/** How often an agent may use the tools (ADR 0009). */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"agentpass.introspection-clients=tools-api", "AGENTPASS_MCP_CLIENT_ID=tools-api"})
@AutoConfigureMockMvc
class AgentLimitTest {

    private static final String SEARCH = "search_doctors";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private AgentQuotas quotas;

    @Autowired
    private AgentCallCounter calls;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private TokenService tokens;

    @Autowired
    private AgentAccess agents;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private JdbcTemplate jdbc;

    private AgentFixture fixture;
    private ToolCheckFixture tools;
    private User kasun;
    private MockHttpSession session;
    private Registered medibot;
    private UUID id;
    private String login;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new AgentFixture(mvc, agentService);
        tools = new ToolCheckFixture(mvc, tokens, agents, jdbc);
        kasun = signupService.signup("kasun-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        session = loggedIn(kasun);
        medibot = fixture.registerMediBot(kasun);
        id = medibot.agent().id();
        login = fixture.subjectToken(session, medibot, "openid doctors:read payments:write", "1h");
        if (!clients.existsById(ToolCheckFixture.API)) {
            clients.save(Client.confidential(ToolCheckFixture.API, ToolCheckFixture.API,
                    ClientSecrets.hash(ToolCheckFixture.SECRET), List.of(), List.of(), List.of()));
        }
    }

    @Test
    void anAgentWithoutALimitOfItsOwnHasTheDefaultOne() throws Exception {
        String token = token();
        assertThat(decision(tools.ask(token, SEARCH))).isEqualTo("allowed allowed");

        assertThat(quotas.of(id).perMinute()).isEqualTo(60);
        assertThat(quotas.of(id).allows(60)).isTrue();
        assertThat(quotas.of(id).allows(61)).isFalse();
    }

    @Test
    void theCallAfterTheLastOneIsStoppedAndToldWhenToComeBack() throws Exception {
        limit(true, 2);
        String token = token();
        assertThat(decision(tools.ask(token, SEARCH))).startsWith("allowed");
        assertThat(decision(tools.ask(token, SEARCH))).startsWith("allowed");

        String wait = tools.ask(token, SEARCH).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value("rate_limited"))
                .andExpect(jsonPath("$.decision").doesNotExist())
                .andReturn().getResponse().getHeader(HttpHeaders.RETRY_AFTER);

        assertThat(Integer.parseInt(wait)).isBetween(50, 60);
        aMinuteLater();
        assertThat(decision(tools.ask(token, SEARCH))).startsWith("allowed");
    }

    @Test
    void elevenCallsAtTheSameMomentWithALimitOfTenGiveTenActions() throws Exception {
        limit(true, 10);
        String token = token();

        List<Integer> answers = atTheSameMoment(11, token);

        assertThat(answers.stream().filter(status -> status == 200)).hasSize(10);
        assertThat(answers.stream().filter(status -> status == 429)).hasSize(1);
        assertThat(tools.toolRows(medibot)).as("ten decisions").hasSize(10);
    }

    @Test
    void onlyTheFirstCallOverTheLimitIsWrittenDown() throws Exception {
        limit(true, 1);
        String token = token();

        atTheSameMoment(8, token);

        assertThat(jdbc.queryForList("""
                select result || ' ' || user_id || ' ' || client_id || ' ' || (details->>'tool') || ' '
                       || (details->>'per_minute') || ' ' || (details->>'reported_by')
                from audit_events where event_type = 'agent.limit_reached' and agent_id = ?""", String.class, id))
                .containsExactly("blocked " + kasun.getId() + " " + medibot.agent().clientId() + " " + SEARCH
                        + " 1 " + ToolCheckFixture.API);
    }

    @Test
    void aLimitMadeLowerInTheMiddleOfAMinuteIsWrittenDownToo() throws Exception {
        String token = token();
        for (int i = 0; i < 5; i++) {
            tools.ask(token, SEARCH).andExpect(status().isOk());
        }

        limit(true, 2);

        tools.ask(token, SEARCH).andExpect(status().isTooManyRequests());
        tools.ask(token, SEARCH).andExpect(status().isTooManyRequests());
        assertThat(limitRows()).isEqualTo(1);
    }

    @Test
    void refusedCallsCountToo() throws Exception {
        limit(true, 2);
        String token = token();
        assertThat(decision(tools.ask(token, "book_appointment"))).isEqualTo("denied insufficient_scope");
        assertThat(decision(tools.ask(token, "no_such_tool"))).isEqualTo("denied unknown_action");

        tools.ask(token, SEARCH).andExpect(status().isTooManyRequests());
    }

    @Test
    void aPaymentStoppedByTheLimitCanUseTheSameApprovalAMinuteLater() throws Exception {
        limit(true, 1);
        String approval = tools.paymentApproval(kasun, medibot, "ord-1", 1450, "City Pharmacy");
        String payment = payment("ord-1", 1450, "City Pharmacy");
        assertThat(decision(tools.ask(token(), SEARCH))).startsWith("allowed");
        tools.ask(approval, "pay", payment).andExpect(status().isTooManyRequests());

        aMinuteLater();

        assertThat(decision(tools.ask(approval, "pay", payment))).isEqualTo("allowed approved");
        aMinuteLater();
        assertThat(decision(tools.ask(approval, "pay", payment))).startsWith("denied");
    }

    @Test
    void oneAgentNeverUsesUpTheLimitOfAnother() throws Exception {
        limit(true, 1);
        tools.ask(token(), SEARCH).andExpect(status().isOk());
        tools.ask(token(), SEARCH).andExpect(status().isTooManyRequests());

        Registered other = fixture.registerMediBot(kasun);
        String otherToken = fixture.delegatedToken(other,
                fixture.subjectToken(session, other, "openid doctors:read", "1h"), "doctors:read");
        assertThat(decision(tools.ask(otherToken, SEARCH))).startsWith("allowed");
    }

    @Test
    void withoutALimitTheCallsAreStillCounted() throws Exception {
        limit(false, 1);
        String token = token();
        for (int i = 0; i < 3; i++) {
            tools.ask(token, SEARCH).andExpect(status().isOk());
        }

        assertThat(calls.current(id).count()).isEqualTo(3);
        assertThat(calls.current(id).timeLeft()).isPositive().isLessThanOrEqualTo(Duration.ofMinutes(1));
        assertThat(calls.current(UUID.randomUUID()).count()).isZero();
        assertThat(calls.current(UUID.randomUUID()).timeLeft()).isZero();
        assertThat(limitRows()).isZero();
    }

    @Test
    void aStoppedAgentInALoopNeitherFillsTheLogNorUsesUpItsLimit() throws Exception {
        String token = token();
        agentService.suspend(kasun, id, "It never stops", null);

        for (int i = 0; i < AgentCallCounter.MAX_DEAD_TOKEN_ROWS + 5; i++) {
            assertThat(decision(tools.ask(token, SEARCH))).isEqualTo("denied token_inactive");
        }

        assertThat(tools.toolRows(medibot)).hasSize(AgentCallCounter.MAX_DEAD_TOKEN_ROWS);
        assertThat(calls.current(id).count()).isZero();
    }

    private String token() throws Exception {
        return fixture.delegatedToken(medibot, login, "doctors:read");
    }

    private void limit(boolean enabled, int perMinute) {
        long version = quotas.of(id).version();
        assertThat(quotas.change(kasun, id, enabled, perMinute, version, null)).isEqualTo(AgentQuotas.Outcome.DONE);
    }

    /** What Redis does by itself when the minute ends. */
    private void aMinuteLater() {
        redis.delete(List.of("agent-calls:" + id, "agent-calls-over:" + id));
    }

    private long limitRows() {
        return jdbc.queryForObject("select count(*) from audit_events where event_type = 'agent.limit_reached'"
                + " and agent_id = ?", Long.class, id);
    }

    private List<Integer> atTheSameMoment(int count, String token) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> answers = Collections.synchronizedList(new ArrayList<>());
        try (ExecutorService threads = Executors.newFixedThreadPool(count)) {
            List<Future<?>> all = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                all.add(threads.submit(() -> {
                    start.await();
                    return answers.add(tools.ask(token, SEARCH).andReturn().getResponse().getStatus());
                }));
            }
            start.countDown();
            for (Future<?> one : all) {
                one.get();
            }
        }
        return answers;
    }
}
