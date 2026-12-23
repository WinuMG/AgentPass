package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentRules.Registration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.consents.AgentConsentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * A failure while saving the user's "Allow" must not use up the sign-in request (the bug seen on 2026-12-04: the
 * first Allow failed, and every retry said "This sign-in request has ended"). The user just clicks again.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ConsentRetryTest {

    private static final String CALLBACK = "http://localhost:3000/callback";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoSpyBean
    private AgentConsentService agentConsents;

    private MockHttpSession session;
    private Registered medibot;

    @BeforeEach
    void setUp() {
        User kasun = signupService.signup("kasun-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, kasun.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now().truncatedTo(ChronoUnit.SECONDS));
        session.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");
        medibot = agentService.register(kasun, new Registration("MediBot", kasun.getId().toString(),
                List.of("openid", "doctors:read"), List.of(), List.of(CALLBACK),
                Instant.now().plus(Duration.ofDays(30)).toString(), List.of("https://mcp.medibot.local")), "127.0.0.1");
    }

    @Test
    void afterAFailedSaveTheSameAllowWorksOnTheNextClick() throws Exception {
        String requestId = pendingRequest();
        doThrow(new IllegalStateException("database briefly down")).doCallRealMethod()
                .when(agentConsents).grant(any(), any(), any(), any(), any());

        assertThatThrownBy(() -> allow(requestId)).hasRootCauseMessage("database briefly down");

        // The page still shows the same request, and the same click now goes through.
        mvc.perform(get("/api/consent").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.requestId").value(requestId));
        String redirect = JsonPath.read(allow(requestId).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.redirect");
        assertThat(redirect).startsWith(CALLBACK + "?code=");
        assertThat(jdbc.queryForObject("select count(*) from consents where agent_id = ?", Integer.class,
                medibot.agent().id())).isEqualTo(1);
    }

    @Test
    void aSuccessfulAllowStillUsesTheRequestUpSoASecondClickSavesNothing() throws Exception {
        String requestId = pendingRequest();

        allow(requestId).andExpect(status().isOk());
        allow(requestId).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("no_pending_request"));

        assertThat(jdbc.queryForObject("select count(*) from consents where agent_id = ?", Integer.class,
                medibot.agent().id())).isEqualTo(1);
    }

    @Test
    void twoCopiesOfTheSessionCanUseTheRequestOnlyOnce() throws Exception {
        // Sessions live in Redis: two clicks that reach two server copies each work on their own copy of the session,
        // and both copies still hold the request. Only one may turn it into a code.
        String requestId = pendingRequest();
        MockHttpSession copy = copyOf(session);

        allow(requestId).andExpect(status().isOk());
        mvc.perform(post("/api/consent").session(copy).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"" + requestId + "\",\"decision\":\"allow\",\"duration\":\"7d\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("no_pending_request"));

        assertThat(jdbc.queryForObject("select count(*) from consents where agent_id = ?", Integer.class,
                medibot.agent().id())).isEqualTo(1);
    }

    @Test
    void manyClicksAtTheSameMomentGiveExactlyOneCode() throws Exception {
        String requestId = pendingRequest();
        List<MockHttpSession> copies = IntStream.range(0, 8).mapToObj(i -> copyOf(session)).toList();

        List<Integer> statuses;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> answers = copies.stream().map(copy -> pool.submit(() ->
                    mvc.perform(post("/api/consent").session(copy).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"requestId\":\"" + requestId
                                    + "\",\"decision\":\"allow\",\"duration\":\"7d\"}"))
                            .andReturn().getResponse().getStatus())).toList();
            statuses = new ArrayList<>();
            for (var answer : answers) {
                statuses.add(answer.get());
            }
        }

        assertThat(statuses).containsOnlyOnce(200).filteredOn(code -> code != 200).containsOnly(404);
    }

    private static MockHttpSession copyOf(MockHttpSession original) {
        MockHttpSession copy = new MockHttpSession(original.getServletContext(), original.getId());
        Collections.list(original.getAttributeNames())
                .forEach(name -> copy.setAttribute(name, original.getAttribute(name)));
        return copy;
    }

    private String pendingRequest() throws Exception {
        String location = mvc.perform(get("/authorize").session(session)
                        .queryParam("response_type", "code")
                        .queryParam("client_id", medibot.agent().clientId())
                        .queryParam("redirect_uri", CALLBACK)
                        .queryParam("scope", "openid doctors:read")
                        .queryParam("state", "st")
                        .queryParam("nonce", "n-1")
                        .queryParam("code_challenge", "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
                        .queryParam("code_challenge_method", "S256"))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(location).isEqualTo("/consent");
        return JsonPath.read(mvc.perform(get("/api/consent").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.requestId");
    }

    private ResultActions allow(String requestId) throws Exception {
        return mvc.perform(post("/api/consent").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"requestId\":\"" + requestId + "\",\"decision\":\"allow\",\"duration\":\"7d\"}"));
    }
}
