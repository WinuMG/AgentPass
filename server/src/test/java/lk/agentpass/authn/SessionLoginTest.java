package lk.agentpass.authn;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.config.ConsoleSettings;
import lk.agentpass.web.CsrfTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * Where a login ends: back to {@code /authorize}; else, for an admin with a strong login who came from the console,
 * back to the console; else the account page. Nothing the browser sends can choose another address.
 */
class SessionLoginTest {

    private static final String CONSOLE_URL = "https://console.agentpass.example";

    private final UserRepository users = mock(UserRepository.class);
    private final SessionLogin login = new SessionLogin(mock(CsrfTokens.class), Clock.systemUTC(), users,
            new ConsoleSettings(CONSOLE_URL));
    private final UUID admin = UUID.randomUUID();
    private final UUID kasun = UUID.randomUUID();
    private final UUID disabledAdmin = UUID.randomUUID();
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        // Each user is made before it is handed to the repository mock (Mockito cannot stub inside a stubbing).
        User adminUser = user(true, false);
        User normalUser = user(false, false);
        User disabledUser = user(true, true);
        when(users.findById(admin)).thenReturn(Optional.of(adminUser));
        when(users.findById(kasun)).thenReturn(Optional.of(normalUser));
        when(users.findById(disabledAdmin)).thenReturn(Optional.of(disabledUser));
        request = new MockHttpServletRequest();
        request.getSession(true);
    }

    @Test
    void anAdminWithAStrongLoginFromTheConsoleGoesBackToTheConsole() {
        login.rememberTarget(request, "console");

        assertThat(finish(admin, SessionLogin.PASSKEY)).isEqualTo(CONSOLE_URL);
    }

    @Test
    void theTwoStepLoginKeepsTheTargetUntilTheCodeIsEntered() {
        login.rememberTarget(request, "console");
        login.beginSecondStep(request, new MockHttpServletResponse(), admin, "admin@example.com");

        assertThat(finish(admin, SessionLogin.PASSWORD_TOTP)).isEqualTo(CONSOLE_URL);
    }

    @Test
    void aWaitingAuthorizeRequestAlwaysWins() {
        request.getSession().setAttribute(SessionKeys.CONTINUE, "/authorize?client_id=app");
        login.rememberTarget(request, "console");

        assertThat(finish(admin, SessionLogin.PASSKEY)).isEqualTo("/authorize?client_id=app");
    }

    @Test
    void everyoneElseGoesToTheAccountPage() {
        login.rememberTarget(request, "console");
        assertThat(finish(admin, SessionLogin.PASSWORD)).as("password only: the console would refuse it")
                .isEqualTo("/account");

        login.rememberTarget(request, "console");
        assertThat(finish(kasun, SessionLogin.PASSKEY)).as("not an admin").isEqualTo("/account");

        login.rememberTarget(request, "console");
        assertThat(finish(disabledAdmin, SessionLogin.PASSKEY)).as("disabled").isEqualTo("/account");

        assertThat(finish(admin, SessionLogin.PASSKEY)).as("did not come from the console").isEqualTo("/account");
    }

    @Test
    void anAddressInTheRequestIsNeverFollowed() {
        for (String to : new String[] {"https://evil.example", "//evil.example", CONSOLE_URL, "Console", ""}) {
            login.rememberTarget(request, to);
            assertThat(finish(admin, SessionLogin.PASSKEY)).as(to).isEqualTo("/account");
        }
    }

    @Test
    void theTargetIsUsedOnce() {
        login.rememberTarget(request, "console");
        finish(admin, SessionLogin.PASSKEY);

        assertThat(finish(admin, SessionLogin.PASSKEY)).isEqualTo("/account");
    }

    @Test
    void theConsoleAddressFollowsTheIssuerRules() {
        assertThatThrownBy(() -> new ConsoleSettings("http://console.example"))
                .hasMessageContaining("agentpass.console.url").hasMessageContaining("https");
        assertThat(new ConsoleSettings("http://localhost:5174").url()).isEqualTo("http://localhost:5174");
    }

    private String finish(UUID userId, String method) {
        return login.login(request, new MockHttpServletResponse(), userId, method);
    }

    private static User user(boolean admin, boolean disabled) {
        User user = mock(User.class);
        when(user.isAdmin()).thenReturn(admin);
        when(user.isDisabled()).thenReturn(disabled);
        return user;
    }
}
