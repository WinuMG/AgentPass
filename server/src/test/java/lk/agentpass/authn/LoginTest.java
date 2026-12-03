package lk.agentpass.authn;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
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
 * Login, logout, account and rate limiting against real PostgreSQL and Redis (FR-01, security checklist).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class LoginTest {

    private static final String PASSWORD = "correct horse battery";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private JdbcTemplate jdbc;

    /** MockMvc always calls from 127.0.0.1, so the per-IP counter must start at zero in every test. */
    @BeforeEach
    void clearRateLimitCounters() {
        Set<String> keys = redis.keys("login-fail:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void rightPasswordStartsASessionWithANewId() throws Exception {
        User user = newUser();
        MockHttpSession session = new MockHttpSession();
        String idBeforeLogin = session.getId();

        login(session, user.getEmail(), PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.next").value("/account"));

        assertThat(session.getId()).isNotEqualTo(idBeforeLogin);
        assertThat(session.getAttribute(SessionKeys.USER_ID)).isEqualTo(user.getId());
        assertThat(session.getAttribute(SessionKeys.AUTH_TIME)).isInstanceOf(Instant.class);
        assertThat(session.getAttribute(SessionKeys.LOGIN_METHOD)).isEqualTo("password");
    }

    @Test
    void loginIssuesAFreshCsrfToken() throws Exception {
        User user = newUser();

        login(new MockHttpSession(), user.getEmail(), PASSWORD)
                .andExpect(cookie().exists("XSRF-TOKEN"));
    }

    @Test
    void emailIsMatchedInAnyLetterCase() throws Exception {
        User user = newUser();

        login(new MockHttpSession(), "  " + user.getEmail().toUpperCase() + " ", PASSWORD)
                .andExpect(status().isOk());
    }

    @Test
    void wrongPasswordAndUnknownEmailGetTheSameAnswer() throws Exception {
        User user = newUser();
        MockHttpSession wrongPassword = new MockHttpSession();
        MockHttpSession unknownEmail = new MockHttpSession();

        String wrongPasswordBody = login(wrongPassword, user.getEmail(), PASSWORD + "!")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_credentials"))
                .andExpect(jsonPath("$.detail").value(LoginController.INVALID_CREDENTIALS))
                .andReturn().getResponse().getContentAsString();
        String unknownEmailBody = login(unknownEmail, "nobody-" + UUID.randomUUID() + "@example.com", PASSWORD)
                .andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();

        assertThat(unknownEmailBody).isEqualTo(wrongPasswordBody);
        assertThat(wrongPassword.getAttribute(SessionKeys.USER_ID)).isNull();
        assertThat(unknownEmail.getAttribute(SessionKeys.USER_ID)).isNull();
    }

    @Test
    void neverEchoesThePassword() throws Exception {
        User user = newUser();

        login(new MockHttpSession(), user.getEmail(), PASSWORD + "!")
                .andExpect(content().string(not(containsString(PASSWORD))));
    }

    @Test
    void sixthAttemptIsBlockedEvenWithTheRightPassword() throws Exception {
        User user = newUser();
        for (int i = 0; i < 5; i++) {
            login(new MockHttpSession(), user.getEmail(), "wrong-password-" + i).andExpect(status().isUnauthorized());
        }

        MockHttpSession session = new MockHttpSession();
        login(session, user.getEmail(), PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_attempts"))
                .andExpect(jsonPath("$.detail").value(LoginController.TOO_MANY_ATTEMPTS));

        assertThat(session.getAttribute(SessionKeys.USER_ID)).isNull();
    }

    @Test
    void successfulLoginResetsTheEmailCounter() throws Exception {
        User user = newUser();
        for (int i = 0; i < 4; i++) {
            login(new MockHttpSession(), user.getEmail(), "wrong-password-" + i);
        }
        login(new MockHttpSession(), user.getEmail(), PASSWORD).andExpect(status().isOk());

        // Without the reset this would be failure number 8, far past the limit of 5.
        for (int i = 0; i < 4; i++) {
            login(new MockHttpSession(), user.getEmail(), "wrong-password-" + i);
        }
        login(new MockHttpSession(), user.getEmail(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void oneIpAddressTryingManyEmailsIsBlocked() throws Exception {
        User user = newUser();
        for (int i = 0; i < 20; i++) {
            login(new MockHttpSession(), "victim-" + i + "-" + UUID.randomUUID() + "@example.com", "guess");
        }

        login(new MockHttpSession(), user.getEmail(), PASSWORD).andExpect(status().isTooManyRequests());
    }

    @Test
    void tooLongPasswordIsRefusedWithTheNormalAnswer() throws Exception {
        User user = newUser();

        login(new MockHttpSession(), user.getEmail(), "x".repeat(LoginService.MAX_PASSWORD_LENGTH + 1))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_credentials"));
    }

    @Test
    void accountNeedsALogin() throws Exception {
        mvc.perform(get("/api/account"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("not_logged_in"));
    }

    @Test
    void accountShowsTheLoggedInUser() throws Exception {
        User user = newUser();
        MockHttpSession session = new MockHttpSession();
        login(session, user.getEmail(), PASSWORD);

        mvc.perform(get("/api/account").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(user.getEmail()))
                .andExpect(jsonPath("$.loginMethod").value("password"))
                .andExpect(jsonPath("$.authTime").isNotEmpty())
                .andExpect(jsonPath("$.admin").value(false))
                .andExpect(jsonPath("$.consoleUrl").doesNotExist());

        // An admin's Account page links to the console (its address comes from the server's settings).
        jdbc.update("update users set is_admin = true where id = ?", user.getId());
        mvc.perform(get("/api/account").session(session))
                .andExpect(jsonPath("$.admin").value(true))
                .andExpect(jsonPath("$.consoleUrl").value("http://localhost:5174"));
    }

    @Test
    void sessionOfADeletedUserIsEnded() throws Exception {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, UUID.randomUUID());

        mvc.perform(get("/api/account").session(session)).andExpect(status().isUnauthorized());

        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void logoutEndsTheSession() throws Exception {
        User user = newUser();
        MockHttpSession session = new MockHttpSession();
        login(session, user.getEmail(), PASSWORD);

        mvc.perform(post("/api/auth/logout").session(session).with(csrf()))
                .andExpect(status().isNoContent());

        assertThat(session.isInvalid()).isTrue();
        mvc.perform(get("/api/account")).andExpect(status().isUnauthorized());
    }

    @Test
    void loginRequiresTheCsrfToken() throws Exception {
        User user = newUser();

        mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(user.getEmail(), PASSWORD)))
                .andExpect(status().isForbidden());
    }

    @Test
    void logoutRequiresTheCsrfToken() throws Exception {
        mvc.perform(post("/api/auth/logout")).andExpect(status().isForbidden());
    }

    private ResultActions login(MockHttpSession session, String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login")
                .session(session)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(email, password)));
    }

    private static String json(String email, String password) {
        return """
                {"email": "%s", "password": "%s"}""".formatted(email, password);
    }

    private User newUser() {
        return signupService.signup("user-" + UUID.randomUUID() + "@example.com", PASSWORD);
    }
}
