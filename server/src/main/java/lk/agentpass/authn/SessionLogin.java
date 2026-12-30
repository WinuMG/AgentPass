package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.config.ConsoleSettings;
import lk.agentpass.roles.UserRoles;
import lk.agentpass.web.CsrfTokens;
import org.springframework.stereotype.Component;

/**
 * Logs a user in to this browser session, the same way for every login method (password, password + TOTP, passkey).
 *
 * <p>Where the browser goes afterwards ({@link #nextPage}): back to the {@code /authorize} request that sent the
 * user here; else, for a login started from the admin console, back to the console, but only for an admin with a
 * strong login (the console accepts nothing less); else the account page.
 */
@Component
public class SessionLogin {

    public static final String PASSWORD = "password";
    public static final String PASSWORD_TOTP = "password+totp";
    public static final String PASSKEY = "passkey";

    /** Login methods with a second factor or a phishing-proof key; the admin API needs one of them. */
    private static final Set<String> STRONG = Set.of(PASSWORD_TOTP, PASSKEY);

    /** Where the browser goes for the second step. */
    public static final String MFA_PAGE = "/mfa";

    /** The one target a login request may name. */
    public static final String CONSOLE = "console";

    private final CsrfTokens csrfTokens;
    private final Clock clock;
    private final UserRepository users;
    private final UserRoles roles;
    private final ConsoleSettings console;

    public SessionLogin(CsrfTokens csrfTokens, Clock clock, UserRepository users, UserRoles roles,
            ConsoleSettings console) {
        this.csrfTokens = csrfTokens;
        this.clock = clock;
        this.users = users;
        this.roles = roles;
        this.console = console;
    }

    /**
     * Remembers where this login should end, for the step that completes it (now, or after the 2-step code).
     *
     * @param to {@link #CONSOLE}, or anything else (including {@code null}) for the default
     */
    public void rememberTarget(HttpServletRequest request, String to) {
        if (CONSOLE.equals(to)) {
            request.getSession(true).setAttribute(SessionKeys.LOGIN_TARGET, CONSOLE);
        } else if (request.getSession(false) != null) {
            request.getSession(false).removeAttribute(SessionKeys.LOGIN_TARGET);
        }
    }

    public static boolean isStrong(Object loginMethod) {
        return loginMethod instanceof String method && STRONG.contains(method);
    }

    /**
     * Starts the logged-in session and returns where the browser should go now.
     *
     * @param loginMethod {@link #PASSWORD}, {@link #PASSWORD_TOTP} or {@link #PASSKEY}
     */
    public String login(HttpServletRequest request, HttpServletResponse response, UUID userId, String loginMethod) {
        HttpSession session = freshSession(request);
        session.removeAttribute(SessionKeys.MFA_PENDING);
        forgetConfirmation(session);
        session.setAttribute(SessionKeys.USER_ID, userId);
        session.setAttribute(SessionKeys.AUTH_TIME, clock.instant());
        session.setAttribute(SessionKeys.LOGIN_METHOD, loginMethod);
        // An old CSRF token must not survive a change of who is logged in.
        csrfTokens.rotate(request, response);
        return nextPage(session, userId, loginMethod);
    }

    /**
     * The password was right but a TOTP code is still needed. The session is NOT logged in meanwhile: whoever was
     * logged in to it before is logged out now, so the password alone never opens anything.
     *
     * @return {@link #MFA_PAGE}
     */
    public String beginSecondStep(HttpServletRequest request, HttpServletResponse response, UUID userId,
            String normalizedEmail) {
        HttpSession session = freshSession(request);
        session.removeAttribute(SessionKeys.USER_ID);
        session.removeAttribute(SessionKeys.AUTH_TIME);
        session.removeAttribute(SessionKeys.LOGIN_METHOD);
        forgetConfirmation(session);
        session.setAttribute(SessionKeys.MFA_PENDING, new MfaPending(userId, normalizedEmail, clock.instant(), 0));
        csrfTokens.rotate(request, response);
        return MFA_PAGE;
    }

    /** A passkey confirmation belongs to whoever gave it; it never carries over to the next login. */
    private static void forgetConfirmation(HttpSession session) {
        session.removeAttribute(SessionKeys.PASSKEY_CONFIRM);
        session.removeAttribute(SessionKeys.PASSKEY_CONFIRMED_AT);
    }

    /** A new session id stops session fixation: an id an attacker planted before login is now useless. */
    private static HttpSession freshSession(HttpServletRequest request) {
        if (request.getSession(false) != null) {
            request.changeSessionId();
        }
        return request.getSession(true);
    }

    /**
     * Back to the {@code /authorize} request that sent the user here; else the console for someone with a console role
     * and a strong login who came from there; else the account page. The saved values are checked again, and the
     * console address comes from {@link ConsoleSettings} only, so nothing a browser sends can choose the destination
     * (no open redirect).
     */
    private String nextPage(HttpSession session, UUID userId, String loginMethod) {
        Object saved = session.getAttribute(SessionKeys.CONTINUE);
        Object target = session.getAttribute(SessionKeys.LOGIN_TARGET);
        session.removeAttribute(SessionKeys.CONTINUE);
        session.removeAttribute(SessionKeys.LOGIN_TARGET);
        if (saved instanceof String path && (path.equals("/authorize") || path.startsWith("/authorize?"))) {
            return path;
        }
        if (CONSOLE.equals(target) && isStrong(loginMethod) && mayUseConsole(userId)) {
            return console.url();
        }
        return "/account";
    }

    private boolean mayUseConsole(UUID userId) {
        return users.existsByIdAndDisabledFalse(userId) && !roles.of(userId).isEmpty();
    }
}
