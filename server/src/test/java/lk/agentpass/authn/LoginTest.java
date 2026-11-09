package lk.agentpass.authn;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Login, logout and rate limiting against real PostgreSQL and Redis (FR-01, security checklist).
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

    /** MockMvc always calls from 127.0.0.1, so the per-IP counter must start at zero in every test. */
    @BeforeEach
    void clearRateLimitCounters() {
        Set<String> keys = redis.keys("login-fail:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void showsTheFormWithACsrfField() throws Exception {
        mvc.perform(get("/login"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"_csrf\"")));
    }

    @Test
    void showsAMessageAfterSignup() throws Exception {
        mvc.perform(get("/login").param("registered", ""))
                .andExpect(content().string(containsString("Account created, please log in")));
    }

    @Test
    void rightPasswordStartsASessionWithANewId() throws Exception {
        User user = newUser();
        MockHttpSession session = new MockHttpSession();
        String idBeforeLogin = session.getId();

        login(session, user.getEmail(), PASSWORD).andExpect(redirectedUrl("/account"));

        assertThat(session.getId()).isNotEqualTo(idBeforeLogin);
        assertThat(session.getAttribute(SessionKeys.USER_ID)).isEqualTo(user.getId());
        assertThat(session.getAttribute(SessionKeys.AUTH_TIME)).isInstanceOf(Instant.class);
        assertThat(session.getAttribute(SessionKeys.LOGIN_METHOD)).isEqualTo("password");
    }

    @Test
    void emailIsMatchedInAnyLetterCase() throws Exception {
        User user = newUser();

        login(new MockHttpSession(), "  " + user.getEmail().toUpperCase() + " ", PASSWORD)
                .andExpect(redirectedUrl("/account"));
    }

    @Test
    void wrongPasswordAndUnknownEmailGetTheSameMessage() throws Exception {
        User user = newUser();
        MockHttpSession wrongPassword = new MockHttpSession();
        MockHttpSession unknownEmail = new MockHttpSession();

        login(wrongPassword, user.getEmail(), PASSWORD + "!")
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(LoginController.INVALID_CREDENTIALS)));
        login(unknownEmail, "nobody-" + UUID.randomUUID() + "@example.com", PASSWORD)
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(LoginController.INVALID_CREDENTIALS)));

        assertThat(wrongPassword.getAttribute(SessionKeys.USER_ID)).isNull();
        assertThat(unknownEmail.getAttribute(SessionKeys.USER_ID)).isNull();
    }

    @Test
    void keepsTheEmailButNeverThePasswordOnTheErrorPage() throws Exception {
        User user = newUser();

        login(new MockHttpSession(), user.getEmail(), PASSWORD + "!")
                .andExpect(content().string(containsString("value=\"" + user.getEmail() + "\"")))
                .andExpect(content().string(not(containsString(PASSWORD))));
    }

    @Test
    void sixthAttemptIsBlockedEvenWithTheRightPassword() throws Exception {
        User user = newUser();
        for (int i = 0; i < 5; i++) {
            login(new MockHttpSession(), user.getEmail(), "wrong-password-" + i);
        }

        MockHttpSession session = new MockHttpSession();
        login(session, user.getEmail(), PASSWORD)
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(LoginController.TOO_MANY_ATTEMPTS)));

        assertThat(session.getAttribute(SessionKeys.USER_ID)).isNull();
    }

    @Test
    void successfulLoginResetsTheEmailCounter() throws Exception {
        User user = newUser();
        for (int i = 0; i < 4; i++) {
            login(new MockHttpSession(), user.getEmail(), "wrong-password-" + i);
        }
        login(new MockHttpSession(), user.getEmail(), PASSWORD).andExpect(redirectedUrl("/account"));

        // Without the reset this would be failure number 8, far past the limit of 5.
        for (int i = 0; i < 4; i++) {
            login(new MockHttpSession(), user.getEmail(), "wrong-password-" + i);
        }
        login(new MockHttpSession(), user.getEmail(), PASSWORD).andExpect(redirectedUrl("/account"));
    }

    @Test
    void oneIpAddressTryingManyEmailsIsBlocked() throws Exception {
        User user = newUser();
        for (int i = 0; i < 20; i++) {
            login(new MockHttpSession(), "victim-" + i + "-" + UUID.randomUUID() + "@example.com", "guess");
        }

        login(new MockHttpSession(), user.getEmail(), PASSWORD)
                .andExpect(content().string(containsString(LoginController.TOO_MANY_ATTEMPTS)));
    }

    @Test
    void tooLongPasswordIsRefusedWithTheNormalMessage() throws Exception {
        User user = newUser();

        login(new MockHttpSession(), user.getEmail(), "x".repeat(LoginService.MAX_PASSWORD_LENGTH + 1))
                .andExpect(content().string(containsString(LoginController.INVALID_CREDENTIALS)));
    }

    @Test
    void accountPageNeedsALogin() throws Exception {
        mvc.perform(get("/account")).andExpect(redirectedUrl("/login"));
    }

    @Test
    void accountPageShowsTheLoggedInEmail() throws Exception {
        User user = newUser();
        MockHttpSession session = new MockHttpSession();
        login(session, user.getEmail(), PASSWORD);

        mvc.perform(get("/account").session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(user.getEmail())));
    }

    @Test
    void sessionOfADeletedUserIsEnded() throws Exception {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, UUID.randomUUID());

        mvc.perform(get("/account").session(session)).andExpect(redirectedUrl("/login"));

        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void logoutEndsTheSession() throws Exception {
        User user = newUser();
        MockHttpSession session = new MockHttpSession();
        login(session, user.getEmail(), PASSWORD);

        mvc.perform(post("/logout").session(session).with(csrf()))
                .andExpect(redirectedUrl("/login?logout"));

        assertThat(session.isInvalid()).isTrue();
        mvc.perform(get("/account")).andExpect(redirectedUrl("/login"));
    }

    @Test
    void loginRequiresTheCsrfToken() throws Exception {
        User user = newUser();

        mvc.perform(post("/login").param("email", user.getEmail()).param("password", PASSWORD))
                .andExpect(status().isForbidden());
    }

    @Test
    void logoutRequiresTheCsrfToken() throws Exception {
        mvc.perform(post("/logout")).andExpect(status().isForbidden());
    }

    private ResultActions login(MockHttpSession session, String email, String password) throws Exception {
        return mvc.perform(post("/login")
                .session(session)
                .with(csrf())
                .param("email", email)
                .param("password", password));
    }

    private User newUser() {
        return signupService.signup("user-" + UUID.randomUUID() + "@example.com", PASSWORD);
    }
}
