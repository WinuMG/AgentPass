package lk.agentpass.ciba;

import static lk.agentpass.delegation.AgentFixture.loggedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.delegation.AgentFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The {@code e2e} profile (Day 47): approving needs no passkey, so {@code tests/e2e} can run the MediBot story with
 * no phone. Without the profile the passkey is still required: {@link CibaFlowTest} proves that.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("e2e")
@AutoConfigureMockMvc
class E2eProfileTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApprovalConfirmation confirmation;

    @Test
    void theProfileSkipsThePasskeyAndTheAuditLogSaysSo() throws Exception {
        AgentFixture fixture = new AgentFixture(mvc, agentService);
        User kasun = newUser("kasun");
        MockHttpSession kasunSession = loggedIn(kasun);
        Registered medibot = fixture.registerMediBot(newUser("owner"));
        fixture.subjectToken(kasunSession, medibot, "openid doctors:read", "1h");
        mvc.perform(post("/bc-authorize").with(httpBasic(medibot.agent().clientId(), medibot.clientSecret()))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("login_hint", kasun.getEmail())
                        .formField("scope", "payments:write")
                        .formField("binding_message", "Pay LKR 1,450 to medibot-pharmacy"))
                .andExpect(status().isOk());
        List<String> ids = JsonPath.read(mvc.perform(get("/api/approvals").session(kasunSession))
                .andReturn().getResponse().getContentAsString(), "$[*].id");

        mvc.perform(post("/api/approvals/" + ids.getFirst()).session(kasunSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"approve\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("approved"));

        assertThat(confirmation).isInstanceOf(SkippedApprovalConfirmation.class);
        assertThat(jdbc.queryForObject("select details->>'method' from audit_events where event_type = 'ciba.approved'"
                + " and user_id = ?", String.class, kasun.getId())).isEqualTo(SkippedApprovalConfirmation.METHOD);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8080", "http://127.0.0.1:8091", "http://[::1]:8080"})
    void theProfileRunsWithALocalIssuer(String issuer) {
        SkippedApprovalConfirmation.requireLocal(issuer);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://id.agentpass.lk", "http://10.0.0.5:8080", "https://localhost.evil.example"})
    void theProfileRefusesToStartAnywhereElse(String issuer) {
        assertThatThrownBy(() -> SkippedApprovalConfirmation.requireLocal(issuer))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("may only run with a local issuer");
    }

    private User newUser(String prefix) {
        return signupService.signup(prefix + "-" + UUID.randomUUID() + "@example.com", "correct horse battery");
    }
}
