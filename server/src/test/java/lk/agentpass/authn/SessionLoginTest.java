package lk.agentpass.authn;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.config.ConsoleSettings;
import lk.agentpass.roles.Role;
import lk.agentpass.roles.UserRoles;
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
    private final UserRoles roles = mock(UserRoles.class);
    private final SessionLogin login = new SessionLogin(mock(CsrfTokens.class), Clock.systemUTC(), users, roles,
            new ConsoleSettings(CONSOLE_URL));
    private final UUID admin = UUID.randomUUID();
    private final UUID kasun = UUID.randomUUID();
    private final UUID disabledAdmin = UUID.randomUUID();
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        when(users.existsByIdAndDisabledFalse(admin)).thenReturn(true);
        when(users.existsByIdAndDisabledFalse(kasun)).thenReturn(true);
        when(roles.of(admin)).thenReturn(Set.of(Role.ADMIN));
        when(roles.of(disabledAdmin)).thenReturn(Set.of(Role.ADMIN));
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
    void anyConsoleRoleWithAStrongLoginGoesToTheConsole() {
        for (Role role : Role.values()) {
            when(roles.of(kasun)).thenReturn(Set.of(role));
            login.rememberTarget(request, "console");

            assertThat(finish(kasun, SessionLogin.PASSKEY)).as(role.name()).isEqualTo(CONSOLE_URL);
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
}
