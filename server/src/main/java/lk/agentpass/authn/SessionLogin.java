package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.UUID;
import lk.agentpass.web.CsrfTokens;
import org.springframework.stereotype.Component;

/**
 * Logs a user in to this browser session, the same way for every login method (password, passkey, later TOTP).
 */
@Component
public class SessionLogin {

    public static final String PASSWORD = "password";
    public static final String PASSKEY = "passkey";

    private final CsrfTokens csrfTokens;
    private final Clock clock;

    public SessionLogin(CsrfTokens csrfTokens, Clock clock) {
        this.csrfTokens = csrfTokens;
        this.clock = clock;
    }

    /**
     * Starts the logged-in session and returns where the browser should go now.
     *
     * @param loginMethod {@link #PASSWORD} or {@link #PASSKEY}
     */
    public String login(HttpServletRequest request, HttpServletResponse response, UUID userId, String loginMethod) {
        // A new session id at login stops session fixation: an id an attacker planted before login is now useless.
        if (request.getSession(false) != null) {
            request.changeSessionId();
        }
        HttpSession session = request.getSession(true);
        session.setAttribute(SessionKeys.USER_ID, userId);
        session.setAttribute(SessionKeys.AUTH_TIME, clock.instant());
        session.setAttribute(SessionKeys.LOGIN_METHOD, loginMethod);
        // An old CSRF token must not survive a change of who is logged in.
        csrfTokens.rotate(request, response);
        return nextPage(session);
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
