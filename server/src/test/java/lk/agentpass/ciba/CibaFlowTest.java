package lk.agentpass.ciba;

import static lk.agentpass.delegation.AgentFixture.loggedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.authn.passkey.SoftwareAuthenticator;
import lk.agentpass.delegation.AgentFixture;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import lk.agentpass.oauth.ClientCache;
import lk.agentpass.oauth.GrantTypes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * CIBA from end to end (FR-13, Days 32–34): MediBot asks for one payment, Kasun approves it with his passkey on the
 * approval page, MediBot collects a 5-minute token for it. The poll interval is 1 second here instead of 5.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"agentpass.ciba-poll-interval=1s",
    "agentpass.introspection-clients=medibot-api,other-api", "AGENTPASS_MCP_CLIENT_ID=medibot-api"})
@AutoConfigureMockMvc
class CibaFlowTest {

    private static final String MESSAGE = "Pay LKR 2,500 to City Pharmacy";
    private static final String PAYMENT_DETAILS = """
            [{"type": "payment", "order_id": "ord-7f3a", "amount": 2500, "currency": "LKR",
              "payee": "City Pharmacy"}]""";
    private static final String API = "medibot-api";
    private static final String API_SECRET = "medibot-api-secret";
    private static final Duration INTERVAL = Duration.ofMillis(1100);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ClientCache clientCache;

    private AgentFixture fixture;
    private User kasun;
    private MockHttpSession kasunSession;
    private Registered medibot;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new AgentFixture(mvc, agentService);
        User owner = newUser("owner");
        kasun = newUser("kasun");
        kasunSession = loggedIn(kasun);
        medibot = fixture.registerMediBot(owner);
        // Kasun allowed MediBot to see doctors (never payments: that is risky, asked each time).
        fixture.subjectToken(kasunSession, medibot, "openid doctors:read", "1h");
        if (!clients.existsById(API)) {
            clients.save(Client.confidential(API, "MediBot MCP", ClientSecrets.hash(API_SECRET), List.of(),
                    List.of(), List.of()));
        }
    }

    // Day 32: the agent asks

    @Test
    void theAgentGetsATicketAndOnlyItsHashIsKept() throws Exception {
        String body = ask(medibot, kasun.getEmail(), "payments:write", MESSAGE)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.expires_in").value(120))
                .andExpect(jsonPath("$.interval").value(1))
                .andReturn().getResponse().getContentAsString();
        String authReqId = JsonPath.read(body, "$.auth_req_id");

        assertThat(authReqId).matches("[A-Za-z0-9_-]{43}");
        String key = "ciba:" + ClientSecrets.hash(authReqId);
        assertThat(redis.opsForHash().entries(key)).containsEntry("status", "pending")
                .containsEntry("userId", kasun.getId().toString())
                .containsEntry("scopes", "payments:write")
                .containsEntry("resource", AgentFixture.RESOURCE)
                .containsEntry("bindingMessage", MESSAGE);
        assertThat(redis.getExpire(key)).isBetween(1L, 120L);
        assertThat(redis.keys("ciba*")).noneMatch(name -> name.contains(authReqId));
        Map<String, Object> row = jdbc.queryForMap("select result, scopes::text as scopes, details::text as details"
                + " from audit_events where event_type = 'ciba.requested' and user_id = ?", kasun.getId());
        assertThat(row.get("result")).isEqualTo("success");
        assertThat((String) row.get("details")).contains(MESSAGE).doesNotContain(authReqId);
    }

    @Test
    void anUnknownEmailAndAUserWhoNeverAllowedTheAgentGetTheSameAnswer() throws Exception {
        User nimal = newUser("nimal");
        String unknown = ask(medibot, "nobody-" + UUID.randomUUID() + "@example.com", "payments:write", MESSAGE)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("unknown_user_id"))
                .andReturn().getResponse().getContentAsString();
        String notAllowed = ask(medibot, nimal.getEmail(), "payments:write", MESSAGE)
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();

        assertThat(notAllowed).isEqualTo(unknown);
        assertThat(jdbc.queryForList("select details->>'reason' from audit_events where event_type ="
                + " 'ciba.request_denied' and client_id = ? order by id", String.class, medibot.agent().clientId()))
                .containsExactly("unknown_user", "no_consent");
        assertThat(jdbc.queryForObject("select count(*) from audit_events where details::text like '%nobody-%'",
                Long.class)).as("a typed email is never stored").isZero();
    }

    @Test
    void eachBadRequestSaysWhatIsWrong() throws Exception {
        refused(Map.of("login_hint", kasun.getEmail(), "scope", "payments:write"),
                "invalid_request", "binding_message is required");
        refused(Map.of("login_hint", kasun.getEmail(), "scope", "payments:write",
                "binding_message", "<script>Pay</script>"), "invalid_binding_message", "at most 100");
        refused(Map.of("login_hint", kasun.getEmail(), "scope", "payments:write",
                "binding_message", "Pay LKR 2,500\nand LKR 90,000"), "invalid_binding_message", "at most 100");
        refused(Map.of("login_hint", kasun.getEmail(), "binding_message", MESSAGE),
                "invalid_request", "scope is required");
        refused(Map.of("login_hint", kasun.getEmail(), "scope", "doctors:read", "binding_message", MESSAGE),
                "invalid_scope", "CIBA is for risky actions");
        refused(Map.of("login_hint", kasun.getEmail(), "scope", "email payments:write", "binding_message", MESSAGE),
                "invalid_scope", "The agent may not have: email");
        refused(Map.of("login_hint", kasun.getEmail(), "scope", "medicine:order payments:write",
                "binding_message", MESSAGE), "invalid_scope", "Not allowed by the user's consent: medicine:order");
        refused(Map.of("login_hint", kasun.getEmail(), "scope", "payments:write", "binding_message", MESSAGE,
                "resource", "https://evil.example"), "invalid_target", "may not get tokens for that resource");
        refused(Map.of("id_token_hint", "x", "scope", "payments:write", "binding_message", MESSAGE),
                "invalid_request", "Only login_hint");
        refused(Map.of("scope", "payments:write", "binding_message", MESSAGE), "invalid_request", "login_hint");
    }

    @Test
    void onlyAnAgentWithTheCibaGrantMayAsk() throws Exception {
        String app = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(app, "App", ClientSecrets.hash("s"), List.of(), List.of("payments:write"),
                List.of(GrantTypes.CLIENT_CREDENTIALS)));
        mvc.perform(post("/bc-authorize").with(httpBasic(app, "s")).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("login_hint", kasun.getEmail()).formField("scope", "payments:write")
                        .formField("binding_message", MESSAGE))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("unauthorized_client"));

        jdbc.update("update clients set grant_types = array_remove(grant_types, ?) where id = ?", GrantTypes.CIBA,
                medibot.agent().clientId());
        // Changed behind JPA's back, so the app cache is told by hand (the admin console goes through JPA).
        clientCache.evict(medibot.agent().clientId());
        ask(medibot, kasun.getEmail(), "payments:write", MESSAGE)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("unauthorized_client"));

        mvc.perform(post("/bc-authorize").with(httpBasic(medibot.agent().clientId(), "wrong"))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).formField("scope", "payments:write"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_client"));
    }

    @Test
    void atMostFiveRequestsWaitForOneUser() throws Exception {
        for (int i = 0; i < 5; i++) {
            ask(medibot, kasun.getEmail(), "payments:write", MESSAGE).andExpect(status().isOk());
        }
        ask(medibot, kasun.getEmail(), "payments:write", MESSAGE)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error_description")
                        .value("Too many approval requests are waiting for this user"));
    }

    // Day 34: polling

    @Test
    void whileKasunThinksTheAgentHearsPendingOrSlowDown() throws Exception {
        String ticket = ticket();

        Thread.sleep(INTERVAL.toMillis());
        poll(medibot, ticket).andExpect(jsonPath("$.error").value("authorization_pending"));
        poll(medibot, ticket)
                .andExpect(jsonPath("$.error").value("slow_down"))
                .andExpect(jsonPath("$.error_description").value(containsString("5 seconds longer")));

        Registered other = fixture.registerMediBot(newUser("other"));
        poll(other, ticket).andExpect(jsonPath("$.error").value("invalid_grant"));
        poll(medibot, "no-such-ticket").andExpect(jsonPath("$.error").value("expired_token"));
        mvc.perform(post("/token").with(httpBasic(medibot.agent().clientId(), medibot.clientSecret()))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", GrantTypes.CIBA))
                .andExpect(jsonPath("$.error").value("invalid_request"));
    }

    @Test
    void aDenialIsToldOnceAndNeedsNoPasskey() throws Exception {
        String ticket = ticket();
        String id = onlyApprovalId(kasunSession);

        decide(kasunSession, id, "deny").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("denied"));

        Thread.sleep(INTERVAL.toMillis());
        poll(medibot, ticket).andExpect(jsonPath("$.error").value("access_denied"));
        poll(medibot, ticket).andExpect(jsonPath("$.error").value("expired_token"));
        decide(kasunSession, id, "approve").andExpect(status().isNotFound());
        assertThat(auditCount("ciba.denied")).isEqualTo(1);
    }

    @Test
    void approvedWithAPasskeyTheAgentCollectsOneShortTokenForThatActionOnce() throws Exception {
        String ticket = ticket();
        String id = onlyApprovalId(kasunSession);
        SoftwareAuthenticator phone = addPasskey(kasunSession);

        mvc.perform(get("/api/approvals/" + id).session(kasunSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.agentName").value("MediBot"))
                .andExpect(jsonPath("$.bindingMessage").value(MESSAGE))
                .andExpect(jsonPath("$.scopes[0].name").value("payments:write"))
                .andExpect(jsonPath("$.scopes[0].risky").value(true))
                .andExpect(jsonPath("$.resource").value(AgentFixture.RESOURCE))
                .andExpect(jsonPath("$.status").value("pending"))
                .andExpect(jsonPath("$.secondsLeft").value(lessThanOrEqualTo(120)));
        confirm(kasunSession, phone).andExpect(status().isNoContent());
        decide(kasunSession, id, "approve")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("approved"));
        assertThat(redis.opsForHash().get("ciba:" + ClientSecrets.hash(ticket), "status")).isEqualTo("approved");

        Thread.sleep(INTERVAL.toMillis());
        String body = poll(medibot, ticket)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.scope").value("payments:write"))
                .andExpect(jsonPath("$.refresh_token").doesNotExist())
                .andExpect(jsonPath("$.id_token").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        JWTClaimsSet claims = SignedJWT.parse(JsonPath.<String>read(body, "$.access_token")).getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(kasun.getId().toString());
        assertThat(claims.getJSONObjectClaim("act")).containsEntry("sub", medibot.agent().clientId());
        assertThat(claims.getAudience()).containsExactly(AgentFixture.RESOURCE);
        assertThat(claims.getStringClaim("cid")).isNotBlank();
        assertThat(claims.getStringClaim("scope")).isEqualTo("payments:write");
        assertThat(Duration.between(claims.getIssueTime().toInstant(), claims.getExpirationTime().toInstant()))
                .isLessThanOrEqualTo(Duration.ofMinutes(5));

        poll(medibot, ticket).andExpect(jsonPath("$.error").value("expired_token"));
        assertThat(jdbc.queryForObject("select count(*) from audit_events where event_type = 'token.issued'"
                + " and details->>'grant_type' = ? and user_id = ?", Long.class, GrantTypes.CIBA, kasun.getId()))
                .isEqualTo(1);
        assertThat(auditCount("ciba.approved")).isEqualTo(1);
        String log = String.join("\n", jdbc.queryForList("select row_to_json(e)::text from audit_events e",
                String.class));
        assertThat(log).doesNotContain(ticket).doesNotContain("eyJ");
    }

    @Test
    void approvingNeedsAFreshConfirmationWithKasunsOwnPasskeyEachTime() throws Exception {
        ticket();
        ticket();
        List<String> ids = approvalIds(kasunSession);
        mvc.perform(post("/api/auth/passkey/confirm/start").session(kasunSession).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("no_passkey"));
        decide(kasunSession, ids.get(0), "approve")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("passkey_required"));

        SoftwareAuthenticator phone = addPasskey(kasunSession);
        User nimal = newUser("nimal");
        MockHttpSession nimalSession = loggedIn(nimal);
        SoftwareAuthenticator nimalsPhone = addPasskey(nimalSession);
        String options = confirmOptions(kasunSession);
        assertThat(options).contains(SoftwareAuthenticator.base64Url(phone.credentialId))
                .doesNotContain(SoftwareAuthenticator.base64Url(nimalsPhone.credentialId));
        finishConfirm(kasunSession, nimalsPhone.login(options))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("passkey_failed"));
        assertThat(kasunSession.getAttribute(SessionKeys.USER_ID)).isEqualTo(kasun.getId());

        kasunSession.setAttribute(SessionKeys.PASSKEY_CONFIRMED_AT, Instant.now().minus(Duration.ofMinutes(6)));
        decide(kasunSession, ids.get(0), "approve").andExpect(status().isForbidden());

        confirm(kasunSession, phone).andExpect(status().isNoContent());
        decide(kasunSession, ids.get(0), "approve").andExpect(status().isOk());
        // One confirmation, one approval.
        decide(kasunSession, ids.get(1), "approve").andExpect(status().isForbidden());
        decide(kasunSession, ids.get(0), "deny")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already_decided"));
    }

    @Test
    void approvalsAreOnlyEverKasunsOwn() throws Exception {
        ticket();
        String id = onlyApprovalId(kasunSession);
        MockHttpSession nimal = loggedIn(newUser("nimal"));

        mvc.perform(get("/api/approvals").session(nimal)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        // The Account page's overview counts the same requests the Approvals page lists.
        mvc.perform(get("/api/account").session(kasunSession))
                .andExpect(jsonPath("$.approvalsWaiting").value(1))
                .andExpect(jsonPath("$.connectedAgents").value(1))
                .andExpect(jsonPath("$.admin").value(false))
                .andExpect(jsonPath("$.consoleUrl").doesNotExist());
        mvc.perform(get("/api/account").session(nimal)).andExpect(jsonPath("$.approvalsWaiting").value(0))
                .andExpect(jsonPath("$.connectedAgents").value(0));
        mvc.perform(get("/api/approvals/" + id).session(nimal)).andExpect(status().isNotFound());
        decide(nimal, id, "deny").andExpect(status().isNotFound());
        mvc.perform(get("/api/approvals")).andExpect(status().isUnauthorized());
        decide(kasunSession, id, "maybe")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_decision"));
        mvc.perform(post("/api/approvals/" + id).session(kasunSession).contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"deny\"}")).andExpect(status().isForbidden());
    }

    @Test
    void whenKasunRevokesTheAgentNothingCanBeApprovedOrCollected() throws Exception {
        String first = ticket();
        String firstId = onlyApprovalId(kasunSession);
        SoftwareAuthenticator phone = addPasskey(kasunSession);
        confirm(kasunSession, phone).andExpect(status().isNoContent());
        decide(kasunSession, firstId, "approve").andExpect(status().isOk());
        ticket();
        String secondId = approvalIds(kasunSession).getFirst();

        String consentId = JsonPath.read(mvc.perform(get("/api/account/agents").session(kasunSession))
                .andReturn().getResponse().getContentAsString(), "$[0].consentId");
        mvc.perform(post("/api/account/agents/" + consentId + "/revoke").session(kasunSession).with(csrf()))
                .andExpect(status().isNoContent());

        Thread.sleep(INTERVAL.toMillis());
        poll(medibot, first).andExpect(jsonPath("$.error").value("access_denied"));
        assertThat(approvalIds(kasunSession)).as("no longer shown").isEmpty();
        confirm(kasunSession, phone).andExpect(status().isNoContent());
        decide(kasunSession, secondId, "approve")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("no_longer_valid"));
        mvc.perform(get("/api/approvals/" + secondId).session(kasunSession)).andExpect(status().isNotFound());
    }

    @Test
    void anExpiredTicketIsExpired() throws Exception {
        String ticket = ticket();
        redis.delete("ciba:" + ClientSecrets.hash(ticket));

        poll(medibot, ticket).andExpect(jsonPath("$.error").value("expired_token"));
        assertThat(approvalIds(kasunSession)).isEmpty();
    }

    // Day 35: one payment, one use

    @Test
    void thePaymentTokenIsActiveForItsFirstIntrospectionOnly() throws Exception {
        String token = approvedPaymentToken();
        JWTClaimsSet claims = SignedJWT.parse(token).getJWTClaimsSet();
        assertThat(claims.getBooleanClaim("single_use")).isTrue();

        introspect(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.single_use").value(true))
                .andExpect(jsonPath("$.scope").value("payments:write"))
                .andExpect(jsonPath("$.act.sub").value(medibot.agent().clientId()));
        introspect(token).andExpect(jsonPath("$.active").value(false)).andExpect(jsonPath("$.scope").doesNotExist());
        introspect(token).andExpect(jsonPath("$.active").value(false));
        assertThat(redis.getExpire("used-jti:" + claims.getJWTID())).isBetween(1L, 5L * 60 + 60);
    }

    @Test
    void anotherTrustedApiCannotUseUpAPaymentToken() throws Exception {
        if (!clients.existsById("other-api")) {
            clients.save(Client.confidential("other-api", "Another API", ClientSecrets.hash(API_SECRET), List.of(),
                    List.of(), List.of()));
        }
        String token = approvedPaymentToken();

        introspectAs("other-api", token).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));

        // Still unused: the API it was made for can carry out the payment.
        introspect(token).andExpect(jsonPath("$.active").value(true));
    }

    @Test
    void aTokenThatIsNotActiveForAnotherReasonIsNotUsedUp() throws Exception {
        String token = approvedPaymentToken();
        jdbc.update("update users set disabled = true where id = ?", kasun.getId());

        introspect(token).andExpect(jsonPath("$.active").value(false));
        assertThat(redis.hasKey("used-jti:" + SignedJWT.parse(token).getJWTClaimsSet().getJWTID())).isFalse();
    }

    @Test
    void manyPollsAndManyIntrospectionsAtTheSameMomentEachSucceedExactlyOnce() throws Exception {
        String ticket = ticket();
        String id = onlyApprovalId(kasunSession);
        confirm(kasunSession, addPasskey(kasunSession)).andExpect(status().isNoContent());
        decide(kasunSession, id, "approve").andExpect(status().isOk());
        Thread.sleep(INTERVAL.toMillis());

        List<String> polls = inParallel(8, () -> poll(medibot, ticket).andReturn().getResponse()
                .getContentAsString());
        List<String> tokens = polls.stream().filter(body -> body.contains("access_token")).toList();
        assertThat(tokens).as("one approval gives one token: " + polls).hasSize(1);

        String token = JsonPath.read(tokens.getFirst(), "$.access_token");
        List<String> answers = inParallel(8, () -> introspect(token).andReturn().getResponse()
                .getContentAsString());
        assertThat(answers.stream().filter(body -> body.contains("\"active\":true")))
                .as("a single-use token is active once: " + answers).hasSize(1);
    }

    @Test
    void exchangeTokensAreNotSingleUse() throws Exception {
        String subject = fixture.subjectToken(kasunSession, medibot, "openid doctors:read", "1h");
        String delegated = fixture.delegatedToken(medibot, subject, "doctors:read");

        assertThat(SignedJWT.parse(delegated).getJWTClaimsSet().getClaim("single_use")).isNull();
        introspect(delegated).andExpect(jsonPath("$.active").value(true));
        introspect(delegated).andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.single_use").doesNotExist());
    }

    // The approval is for one payment (RFC 9396)

    @Test
    @SuppressWarnings("unchecked")
    void aNamedPaymentIsWhatKasunSeesWhatTheTokenSaysAndWhatTheApiIsTold() throws Exception {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("login_hint", kasun.getEmail());
        form.put("scope", "payments:write");
        form.put("authorization_details", PAYMENT_DETAILS);
        // No binding_message: AgentPass writes the words from the payment itself.
        String ticket = JsonPath.read(ask(medibot, form).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.auth_req_id");

        String id = onlyApprovalId(kasunSession);
        mvc.perform(get("/api/approvals/" + id).session(kasunSession))
                .andExpect(jsonPath("$.bindingMessage").value(MESSAGE))
                .andExpect(jsonPath("$.payment.orderId").value("ord-7f3a"))
                .andExpect(jsonPath("$.payment.amount").value(2500))
                .andExpect(jsonPath("$.payment.currency").value("LKR"))
                .andExpect(jsonPath("$.payment.payee").value("City Pharmacy"));
        String token = approvedToken(ticket);

        Map<String, Object> payment = (Map<String, Object>) ((List<?>) SignedJWT.parse(token).getJWTClaimsSet()
                .getClaim("authorization_details")).getFirst();
        assertThat(payment).containsEntry("type", "payment").containsEntry("order_id", "ord-7f3a")
                .containsEntry("currency", "LKR").containsEntry("payee", "City Pharmacy");
        assertThat(((Number) payment.get("amount")).longValue()).isEqualTo(2500);
        introspect(token)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.authorization_details[0].order_id").value("ord-7f3a"))
                .andExpect(jsonPath("$.authorization_details[0].amount").value(2500))
                .andExpect(jsonPath("$.authorization_details[0].payee").value("City Pharmacy"));
        assertThat(jdbc.queryForObject("select details->>'order_id' from audit_events where event_type ="
                + " 'ciba.requested' and user_id = ?", String.class, kasun.getId())).isEqualTo("ord-7f3a");
    }

    @Test
    void theWordsMustBeExactlyThePaymentAndThePaymentNeedsItsScope() throws Exception {
        refused(Map.of("login_hint", kasun.getEmail(), "scope", "payments:write",
                        "authorization_details", PAYMENT_DETAILS, "binding_message", "Pay LKR 25 to City Pharmacy"),
                "invalid_binding_message", "must be exactly: " + MESSAGE);
        refused(Map.of("login_hint", kasun.getEmail(), "scope", "doctors:read",
                "authorization_details", PAYMENT_DETAILS), "invalid_authorization_details", "payments:write");
        refused(Map.of("login_hint", kasun.getEmail(), "scope", "payments:write",
                "authorization_details", "not json"), "invalid_authorization_details", "not valid JSON");
        // With the matching words it is accepted.
        ask(medibot, Map.of("login_hint", kasun.getEmail(), "scope", "payments:write",
                "authorization_details", PAYMENT_DETAILS, "binding_message", MESSAGE)).andExpect(status().isOk());
    }

    @Test
    void withoutPaymentDetailsNothingChanges() throws Exception {
        String token = approvedPaymentToken();

        assertThat(SignedJWT.parse(token).getJWTClaimsSet().getClaim("authorization_details")).isNull();
        introspect(token).andExpect(jsonPath("$.authorization_details").doesNotExist());
        mvc.perform(get("/api/approvals").session(kasunSession)).andExpect(status().isOk());
    }

    // Day 36: Milestone 3

    @Test
    void theWholeAgentStoryIsInTheLogInOrder() throws Exception {
        String subject = fixture.subjectToken(kasunSession, medibot, "openid doctors:read", "1h");
        fixture.delegatedToken(medibot, subject, "doctors:read");
        introspect(approvedPaymentToken()).andExpect(jsonPath("$.active").value(true));

        List<String> story = jdbc.queryForList("select case when event_type = 'token.issued' then event_type || ':'"
                + " || (details->>'grant_type') else event_type end from audit_events where agent_id = ? order by id",
                String.class, medibot.agent().id());
        List<String> wanted = List.of("agent.registered", "consent.granted", "token.exchanged", "ciba.requested",
                "ciba.approved", "token.issued:" + GrantTypes.CIBA);
        int next = 0;
        for (String event : story) {
            if (next < wanted.size() && event.equals(wanted.get(next))) {
                next++;
            }
        }
        assertThat(next).as("in this order within " + story).isEqualTo(wanted.size());
    }

    // Helpers

    /** Runs the same request on {@code copies} threads released together; returns every answer. */
    private static List<String> inParallel(int copies, Callable<String> request) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(copies)) {
            List<Future<String>> answers = new ArrayList<>();
            for (int i = 0; i < copies; i++) {
                answers.add(pool.submit(() -> {
                    start.await();
                    return request.call();
                }));
            }
            start.countDown();
            List<String> bodies = new ArrayList<>();
            for (Future<String> answer : answers) {
                bodies.add(answer.get(30, TimeUnit.SECONDS));
            }
            return bodies;
        }
    }

    /** The whole CIBA flow for one payment; returns the access token. */
    private String approvedPaymentToken() throws Exception {
        return approvedToken(ticket());
    }

    /** Kasun approves the one waiting request with his passkey; the agent collects the token for this ticket. */
    private String approvedToken(String ticket) throws Exception {
        String id = onlyApprovalId(kasunSession);
        confirm(kasunSession, addPasskey(kasunSession)).andExpect(status().isNoContent());
        decide(kasunSession, id, "approve").andExpect(status().isOk());
        Thread.sleep(INTERVAL.toMillis());
        return JsonPath.read(poll(medibot, ticket).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.access_token");
    }

    private ResultActions introspect(String token) throws Exception {
        return introspectAs(API, token);
    }

    private ResultActions introspectAs(String api, String token) throws Exception {
        return mvc.perform(post("/introspect").with(httpBasic(api, API_SECRET))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("token", token));
    }

    private ResultActions ask(Registered agent, String email, String scope, String message) throws Exception {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("login_hint", email);
        form.put("scope", scope);
        form.put("binding_message", message);
        return ask(agent, form);
    }

    private ResultActions ask(Registered agent, Map<String, String> form) throws Exception {
        var request = post("/bc-authorize").with(httpBasic(agent.agent().clientId(), agent.clientSecret()))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED);
        form.forEach(request::formField);
        return mvc.perform(request);
    }

    private void refused(Map<String, String> form, String error, String description) throws Exception {
        ask(medibot, form)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(error))
                .andExpect(jsonPath("$.error_description").value(containsString(description)));
    }

    /** A new request for one payment; returns the auth_req_id. */
    private String ticket() throws Exception {
        return JsonPath.read(ask(medibot, kasun.getEmail(), "payments:write", MESSAGE)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.auth_req_id");
    }

    private ResultActions poll(Registered agent, String authReqId) throws Exception {
        return mvc.perform(post("/token").with(httpBasic(agent.agent().clientId(), agent.clientSecret()))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", GrantTypes.CIBA)
                .formField("auth_req_id", authReqId));
    }

    private List<String> approvalIds(MockHttpSession session) throws Exception {
        return JsonPath.read(mvc.perform(get("/api/approvals").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$[*].id");
    }

    private String onlyApprovalId(MockHttpSession session) throws Exception {
        List<String> ids = approvalIds(session);
        assertThat(ids).hasSize(1);
        return ids.getFirst();
    }

    private ResultActions decide(MockHttpSession session, String id, String decision) throws Exception {
        return mvc.perform(post("/api/approvals/" + id).session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"" + decision + "\"}"));
    }

    private SoftwareAuthenticator addPasskey(MockHttpSession session) throws Exception {
        SoftwareAuthenticator device = new SoftwareAuthenticator();
        String options = mvc.perform(post("/api/auth/passkey/register/start").session(session).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        mvc.perform(post("/api/auth/passkey/register/finish").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"credential\":" + device.register(options) + "}"))
                .andExpect(status().isCreated());
        return device;
    }

    private String confirmOptions(MockHttpSession session) throws Exception {
        return mvc.perform(post("/api/auth/passkey/confirm/start").session(session).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private ResultActions finishConfirm(MockHttpSession session, String credential) throws Exception {
        return mvc.perform(post("/api/auth/passkey/confirm/finish").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"credential\":" + credential + "}"));
    }

    private ResultActions confirm(MockHttpSession session, SoftwareAuthenticator device) throws Exception {
        return finishConfirm(session, device.login(confirmOptions(session)));
    }

    private long auditCount(String type) {
        return jdbc.queryForObject("select count(*) from audit_events where event_type = ? and user_id = ?",
                Long.class, type, kasun.getId());
    }

    private User newUser(String prefix) {
        return signupService.signup(prefix + "-" + UUID.randomUUID() + "@example.com", "correct horse battery");
    }
}
