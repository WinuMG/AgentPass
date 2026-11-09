package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.UUID;
import lk.agentpass.web.ApiProblems;
import lk.agentpass.web.CsrfTokens;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Login and logout API used by the React pages. Spring Security's own login and logout are switched off: this
 * controller owns the AgentPass session (see {@link SessionKeys}).
 *
 * <ul>
 *   <li>{@code POST /api/auth/login}: 200 {@code {"next": "/account"}} (or the {@code /authorize} request that
 *       sent the user here), 401 {@code invalid_credentials},
 *       429 {@code too_many_attempts}</li>
 *   <li>{@code POST /api/auth/logout}: 204</li>
 * </ul>
 */
@RestController
public class LoginController {

    static final String INVALID_CREDENTIALS = "Email or password is wrong";
    static final String TOO_MANY_ATTEMPTS = "Too many attempts, try again later";

    private final LoginService loginService;
    private final CsrfTokens csrfTokens;
    private final Clock clock;

    public LoginController(LoginService loginService, CsrfTokens csrfTokens, Clock clock) {
        this.loginService = loginService;
        this.csrfTokens = csrfTokens;
        this.clock = clock;
    }

    @PostMapping("/api/auth/login")
    ResponseEntity<?> login(@RequestBody LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
        LoginResult result = loginService.login(body.email(), body.password(), request.getRemoteAddr());
        return switch (result) {
            case LoginResult.Success success -> {
                startSession(request, success.userId());
                csrfTokens.rotate(request, response);
                yield ResponseEntity.ok(new LoginResponse(nextPage(request.getSession())));
            }
            case LoginResult.InvalidCredentials invalid ->
                    ApiProblems.problem(HttpStatus.UNAUTHORIZED, "invalid_credentials", INVALID_CREDENTIALS);
            case LoginResult.Blocked blocked ->
                    ApiProblems.problem(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts", TOO_MANY_ATTEMPTS);
        };
    }

    @PostMapping("/api/auth/logout")
    ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        csrfTokens.rotate(request, response);
        return ResponseEntity.noContent().build();
    }

    private void startSession(HttpServletRequest request, UUID userId) {
        // A new session id at login stops session fixation: an id an attacker planted before login is now useless.
        if (request.getSession(false) != null) {
            request.changeSessionId();
        }
        HttpSession session = request.getSession(true);
        session.setAttribute(SessionKeys.USER_ID, userId);
        session.setAttribute(SessionKeys.AUTH_TIME, clock.instant());
        session.setAttribute(SessionKeys.LOGIN_METHOD, "password");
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

    /**
     * Answer of a successful login.
     *
     * @param next where the browser should go now
     */
    record LoginResponse(String next) {
    }
}
