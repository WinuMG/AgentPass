package lk.agentpass.admission;

import static lk.agentpass.admission.ToolCheckFixture.decision;
import static lk.agentpass.admission.ToolCheckFixture.payment;
import static lk.agentpass.delegation.AgentFixture.loggedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jwt.SignedJWT;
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
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.ciba.PaymentDetails;
import lk.agentpass.delegation.AgentFixture;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import lk.agentpass.oauth.TokenService;
import lk.agentpass.oauth.UsedTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/** The check before every tool (ADR 0007): only a decision "allowed" lets a tool act, and it is given once. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"agentpass.introspection-clients=tools-api,other-api",
    "AGENTPASS_MCP_CLIENT_ID=tools-api"})
@AutoConfigureMockMvc
class ToolAuthorizationTest {

    private static final String PHARMACY = "City Pharmacy";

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
    private JdbcTemplate jdbc;

    @MockitoSpyBean
    private UsedTokens usedTokens;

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
        for (String api : List.of("tools-api", "other-api")) {
            if (!clients.existsById(api)) {
                clients.save(Client.confidential(api, api, ClientSecrets.hash(api + "-secret"), List.of(), List.of(),
                        List.of()));
            }
        }
    }

    private String delegated(String scope) throws Exception {
        return fixture.delegatedToken(medibot, loginToken, scope);
    }

    // The ordinary call

    @Test
    void aGoodTokenIsAllowedAndTheRowIsThereBeforeTheToolActs() throws Exception {
        String token = delegated("doctors:read");

        String correlationId = tools.ask(token, "search_doctors").andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(cookie().doesNotExist("XSRF-TOKEN"))
                .andExpect(cookie().doesNotExist("AGENTPASS_SESSION"))
                .andExpect(jsonPath("$.decision").value("allowed"))
                .andExpect(jsonPath("$.jti").value(SignedJWT.parse(token).getJWTClaimsSet().getJWTID()))
                .andExpect(jsonPath("$.correlationId").exists())
                .andReturn().getResponse().getHeader("X-Correlation-Id");

        assertThat(tools.toolRows(medibot)).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("event_type", "mcp.access_granted").containsEntry("result", "success")
                .containsEntry("tool", "search_doctors").containsEntry("scopes", "{doctors:read}")
                .containsEntry("user_id", kasun.getId()).containsEntry("client_id", medibot.agent().clientId())
                .containsEntry("reported_by", "tools-api").containsEntry("correlation_id",
                        UUID.fromString(correlationId)));
        // Not a one-time token: the next call is a new question with the same answer.
        assertThat(decision(tools.ask(token, "search_doctors"))).isEqualTo("allowed allowed");
    }

    @Test
    void theTokenMustHaveTheScopeOfTheTool() throws Exception {
        assertThat(decision(tools.ask(delegated("doctors:read"), "book_appointment")))
                .isEqualTo("denied insufficient_scope");

        assertThat(tools.toolRows(medibot)).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("event_type", "mcp.access_denied").containsEntry("result", "denied")
                .containsEntry("tool", "book_appointment").containsEntry("reason", "insufficient_scope"));
    }

    @Test
    void aToolThatIsNotInTheSettingsIsRefused() throws Exception {
        assertThat(decision(tools.ask(delegated("doctors:read"), "delete_everything")))
                .isEqualTo("denied unknown_action");
    }

    @Test
    void aTokenForAnotherAudienceIsRefused() throws Exception {
        // Kasun's own login at MediBot is for MediBot itself, not for the tools.
        assertThat(decision(tools.ask(loginToken, "search_doctors"))).isEqualTo("denied wrong_audience");
        // And the owner of the tools is the only one who may ask about them.
        String token = delegated("doctors:read");
        mvc.perform(post(ToolCheckFixture.URL).with(httpBasic("other-api", "other-api-secret"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\",\"action\":\"search_doctors\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reasonCode").value("wrong_audience"));
    }

    // A token that is no longer good

    @Test
    void theToolLearnsOnlyThatTheTokenIsDeadAndTheLogLearnsWhy() throws Exception {
        String token = delegated("doctors:read");
        jdbc.update("update agents set status = 'suspended' where id = ?", medibot.agent().id());
        assertThat(decision(tools.ask(token, "search_doctors"))).isEqualTo("denied token_inactive");
        jdbc.update("update agents set status = 'active' where id = ?", medibot.agent().id());
        jdbc.update("update users set disabled = true where id = ?", kasun.getId());
        assertThat(decision(tools.ask(token, "search_doctors"))).isEqualTo("denied token_inactive");
        jdbc.update("update users set disabled = false where id = ?", kasun.getId());
        mvc.perform(post("/revoke").with(httpBasic(medibot.agent().clientId(), medibot.clientSecret()))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).formField("token", token))
                .andExpect(status().isOk());
        assertThat(decision(tools.ask(token, "search_doctors"))).isEqualTo("denied token_inactive");

        assertThat(tools.toolRows(medibot)).extracting(row -> row.get("reason"))
                .containsExactly("agent_not_active", "account_not_active", "token_revoked");
    }

    @Test
    void aTokenThatAgentPassDidNotMakeIsRefusedAndNamesNobodyInTheLog() throws Exception {
        String token = delegated("doctors:read");
        String[] parts = token.split("\\.");
        String forged = parts[0] + "." + parts[1] + "." + "A".repeat(parts[2].length());
        long rows = jdbc.queryForObject("select count(*) from audit_events where event_type like 'mcp.%'", Long.class);

        for (String bad : List.of(forged, "not-a-token")) {
            tools.ask(bad, "search_doctors").andExpect(status().isOk())
                    .andExpect(jsonPath("$.decision").value("denied"))
                    .andExpect(jsonPath("$.reasonCode").value("token_inactive"))
                    .andExpect(jsonPath("$.jti").doesNotExist());
        }

        assertThat(jdbc.queryForObject("select count(*) from audit_events where event_type like 'mcp.%'", Long.class))
                .isEqualTo(rows);
    }

    // Payments: one approval, one payment

    @Test
    void aPaymentWithoutAnApprovalAsksForOneWhateverTheAgentWasRegisteredWith() throws Exception {
        UUID consent = jdbc.queryForObject("select id from consents where agent_id = ?", UUID.class,
                medibot.agent().id());
        String token = tokens.issueDelegatedToken(kasun.getId(),
                agents.agentOf(medibot.agent().clientId()).orElseThrow(), AgentFixture.RESOURCE,
                List.of("payments:write"), consent, null, Instant.now().plus(Duration.ofHours(1))).value();
        // As version 1.0 allowed it: an agent that may pay, and never has to ask.
        jdbc.update("update agents set risky_scopes = '{}' where id = ?", medibot.agent().id());

        assertThat(decision(tools.ask(token, "pay", payment("ord-1", 1450, PHARMACY))))
                .isEqualTo("approval_required risky_scope");
        assertThat(tools.toolRows(medibot)).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("event_type", "mcp.approval_required").containsEntry("result", "denied"));
    }

    @Test
    void anApprovalAllowsExactlyItsPaymentOnce() throws Exception {
        String token = tools.paymentApproval(kasun, medibot, "ord-1", 1450, PHARMACY);

        for (String other : List.of(payment("ord-2", 1450, PHARMACY), payment("ord-1", 14500, PHARMACY),
                payment("ord-1", 1450, "Attacker Shop"))) {
            assertThat(decision(tools.ask(token, "pay", other))).isEqualTo("denied approval_mismatch");
        }
        assertThat(decision(tools.ask(token, "pay"))).isEqualTo("denied approval_mismatch");
        // None of those used the approval up.
        assertThat(decision(tools.ask(token, "pay", payment("ord-1", 1450, PHARMACY)))).isEqualTo("allowed approved");
        assertThat(decision(tools.ask(token, "pay", payment("ord-1", 1450, PHARMACY))))
                .isEqualTo("denied approval_used");
        // Introspection says the same about it now.
        fixture.introspect(token, "tools-api", "tools-api-secret").andExpect(jsonPath("$.active").value(false));
    }

    @Test
    void anApprovalWithoutDetailsPaysNothing() throws Exception {
        String token = tools.approval(kasun, medibot, PaymentDetails.SCOPE, null);

        assertThat(decision(tools.ask(token, "pay", payment("ord-1", 1450, PHARMACY))))
                .isEqualTo("denied approval_without_details");
    }

    @Test
    void anApprovalForAPaymentIsGoodForNothingElse() throws Exception {
        String token = tools.approval(kasun, medibot, "medicine:order",
                new PaymentDetails("ord-1", 1450, "LKR", PHARMACY).asClaim());

        assertThat(decision(tools.ask(token, "order_medicine"))).isEqualTo("denied approval_mismatch");
    }

    @Test
    void aRiskyScopeWithoutDetailsStillNeedsAOneTimeApproval() throws Exception {
        jdbc.update("update agents set risky_scopes = '{medicine:order,payments:write}' where id = ?",
                medibot.agent().id());
        String token = tools.approval(kasun, medibot, "medicine:order", null);

        assertThat(decision(tools.ask(token, "order_medicine"))).isEqualTo("allowed approved");
        assertThat(decision(tools.ask(token, "order_medicine"))).isEqualTo("denied approval_used");
    }

    @Test
    void twentyUsesOfOneApprovalAtTheSameMomentAllowOnePayment() throws Exception {
        String token = tools.paymentApproval(kasun, medibot, "ord-1", 1450, PHARMACY);
        List<Future<String>> answers = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            for (int i = 0; i < 20; i++) {
                answers.add(pool.submit(() -> decision(tools.ask(token, "pay", payment("ord-1", 1450, PHARMACY)))));
            }
        }
        List<String> decisions = new ArrayList<>();
        for (Future<String> answer : answers) {
            decisions.add(answer.get());
        }

        assertThat(decisions).filteredOn("allowed approved"::equals).hasSize(1);
        assertThat(decisions).filteredOn("denied approval_used"::equals).hasSize(19);
    }

    @Test
    void whileRedisIsDownNothingIsAllowedAndTheApprovalIsKept() throws Exception {
        String token = tools.paymentApproval(kasun, medibot, "ord-1", 1450, PHARMACY);
        doThrow(new RedisConnectionFailureException("down")).when(usedTokens).useOnce(any(), any());

        tools.ask(token, "pay", payment("ord-1", 1450, PHARMACY)).andExpect(status().isServiceUnavailable())
                .andExpect(header().exists("Retry-After")).andExpect(jsonPath("$.decision").doesNotExist());
        assertThat(tools.toolRows(medibot)).isEmpty();

        reset(usedTokens);
        assertThat(decision(tools.ask(token, "pay", payment("ord-1", 1450, PHARMACY)))).isEqualTo("allowed approved");
    }

    @Test
    void withoutItsAuditRowNothingIsAllowed() throws Exception {
        String token = delegated("doctors:read");
        jdbc.execute("alter table audit_events add constraint no_rows check (event_type <> 'mcp.access_granted')"
                + " not valid");
        try {
            assertThatThrownBy(() -> tools.ask(token, "search_doctors"))
                    .hasStackTraceContaining("no_rows");
        } finally {
            jdbc.execute("alter table audit_events drop constraint no_rows");
        }
    }

    // Who may ask, and how

    @Test
    void onlyATrustedApiMayAsk() throws Exception {
        String body = "{\"token\":\"" + delegated("doctors:read") + "\",\"action\":\"search_doctors\"}";
        mvc.perform(post(ToolCheckFixture.URL).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(ToolCheckFixture.URL).with(httpBasic("tools-api", "wrong"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        // The agent itself: it must not find out what a stolen token can do.
        mvc.perform(post(ToolCheckFixture.URL)
                        .with(httpBasic(medibot.agent().clientId(), medibot.clientSecret()))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        // A person's login is worth nothing here.
        mvc.perform(post(ToolCheckFixture.URL).session(kasunSession).contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isUnauthorized());
        mvc.perform(get(ToolCheckFixture.URL).with(httpBasic("tools-api", "tools-api-secret")))
                .andExpect(result -> assertThat(result.getResponse().getStatus()).isBetween(400, 499));
        assertThat(tools.toolRows(medibot)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "[]",
        "not json",
        "{\"action\":\"pay\"}",
        "{\"token\":\"\",\"action\":\"pay\"}",
        "{\"token\":7,\"action\":\"pay\"}",
        "{\"token\":\"x\"}",
        "{\"token\":\"x\",\"action\":\"Pay Now!\"}",
        "{\"token\":\"x\",\"action\":\"pay\",\"force\":true}",
        "{\"token\":\"x\",\"action\":\"pay\",\"operation\":\"payment\"}",
        "{\"token\":\"x\",\"action\":\"pay\",\"operation\":{\"type\":\"gift\"}}",
        "{\"token\":\"x\",\"action\":\"pay\",\"operation\":{\"type\":\"payment\",\"order_id\":\"o\",\"amount\":1.5,"
                + "\"currency\":\"LKR\",\"payee\":\"A\"}}",
    })
    void aQuestionThatIsNotUnderstoodIsNoDecision(String body) throws Exception {
        tools.send(body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.decision").doesNotExist());
    }

    @Test
    void aHugeQuestionAndOneInTheAddressAreRefused() throws Exception {
        tools.send("{\"token\":\"" + "x".repeat(13_000) + "\",\"action\":\"pay\"}").andExpect(status().isBadRequest());
        mvc.perform(post(ToolCheckFixture.URL + "?token=x").with(httpBasic("tools-api", "tools-api-secret"))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void anotherWebsiteCannotReadTheAnswer() throws Exception {
        tools.ask(delegated("doctors:read"), "search_doctors")
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @Test
    void theTokenIsNeverInTheAuditLog() throws Exception {
        String token = delegated("doctors:read");
        tools.ask(token, "search_doctors");

        List<Map<String, Object>> rows = tools.toolRows(medibot);
        assertThat(rows.toString()).doesNotContain(token.split("\\.")[2]);
        assertThat(new ToolCall(token, "search_doctors", null).toString()).doesNotContain(token);
    }
}
