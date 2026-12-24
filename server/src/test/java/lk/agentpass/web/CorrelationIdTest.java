package lk.agentpass.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

/**
 * One id per request, made by AgentPass: in the answer, in the audit row and in the log lines.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class CorrelationIdTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private SignupService signupService;

    @Test
    void theAuditRowHasTheIdOfTheAnswerAndTheConsoleShowsIt() throws Exception {
        String email = "user-" + UUID.randomUUID() + "@example.com";
        String id = mvc.perform(post("/api/auth/signup").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "correct horse battery",
                                 "confirmPassword": "correct horse battery"}""".formatted(email)))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader(CorrelationId.HEADER);

        UUID user = jdbc.queryForObject("select id from users where email = ?", UUID.class, email);
        assertThat(jdbc.queryForObject("select correlation_id from audit_events where event_type = 'user.registered'"
                + " and user_id = ?", UUID.class, user)).hasToString(id);

        User admin = signupService.signup("admin-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        jdbc.update("update users set is_admin = true where id = ?", admin.getId());
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, admin.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now());
        session.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");
        mvc.perform(get("/admin/api/audit").param("userId", user.toString()).session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].correlationId").value(id));
    }

    @Test
    void anIdSentByTheCallerIsIgnoredAndEveryRequestGetsItsOwn() throws Exception {
        String sent = UUID.randomUUID().toString();
        String first = mvc.perform(get("/jwks.json").header(CorrelationId.HEADER, sent))
                .andExpect(header().string(CorrelationId.HEADER, not(sent)))
                .andReturn().getResponse().getHeader(CorrelationId.HEADER);
        mvc.perform(get("/jwks.json")).andExpect(header().string(CorrelationId.HEADER, not(first)));
    }

    @Test
    void outsideARequestThereIsNoId() {
        User user = signupService.signup("job-" + UUID.randomUUID() + "@example.com", "correct horse battery");

        assertThat(jdbc.queryForObject("select correlation_id from audit_events where user_id = ?", UUID.class,
                user.getId())).isNull();
    }

    @Test
    void theLogLinesOfTheRequestCarryItAndTheThreadIsCleanAfterwards() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> logged = new AtomicReference<>();

        new CorrelationId().doFilter(new MockHttpServletRequest(), response,
                (request, answer) -> logged.set(MDC.get(CorrelationId.MDC_KEY)));

        assertThat(logged.get()).isEqualTo(response.getHeader(CorrelationId.HEADER)).isNotNull();
        assertThat(MDC.get(CorrelationId.MDC_KEY)).isNull();
    }
}
