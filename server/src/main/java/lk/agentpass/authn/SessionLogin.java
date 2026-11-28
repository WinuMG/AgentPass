package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.web.CsrfTokens;
import org.springframework.stereotype.Component;

/**
 * Logs a user in to this browser session, the same way for every login method (password, password + TOTP, passkey).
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

    private final CsrfTokens csrfTokens;
    private final Clock clock;

    public SessionLogin(CsrfTokens csrfTokens, Clock clock) {
        this.csrfTokens = csrfTokens;
        this.clock = clock;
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
        return nextPage(session);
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
     * Back to the {@code /authorize} request that sent the user here, else the account page. The saved value is
     * checked again so that nothing but our own {@code /authorize} can ever be the destination (no open redirect).
     */
    private static String nextPage(HttpSession session) {
        Object saved = session.getAttribute(SessionKeys.CONTINUE);
        session.removeAttribute(SessionKeys.CONTINUE);
        if (saved instanceof String path && (path.equals("/authorize") || path.startsWith("/authorize?"))) {
            return path;
        }
        return "/account";
    }
}
