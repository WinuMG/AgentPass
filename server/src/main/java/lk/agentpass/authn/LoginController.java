package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lk.agentpass.web.ApiProblems;
import lk.agentpass.web.CsrfTokens;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Login and logout API used by the React pages. Spring Security's own login and logout are switched off: this
 * controller owns the AgentPass session (see {@link SessionKeys} and {@link SessionLogin}).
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
    public static final String TOO_MANY_ATTEMPTS = "Too many attempts, try again later";

    private final LoginService loginService;
    private final SessionLogin sessionLogin;
    private final CsrfTokens csrfTokens;

    public LoginController(LoginService loginService, SessionLogin sessionLogin, CsrfTokens csrfTokens) {
        this.loginService = loginService;
        this.sessionLogin = sessionLogin;
        this.csrfTokens = csrfTokens;
    }

    @PostMapping("/api/auth/login")
    ResponseEntity<?> login(@RequestBody LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
        LoginResult result = loginService.login(body.email(), body.password(), request.getRemoteAddr());
        return switch (result) {
            case LoginResult.Success success -> {
                sessionLogin.rememberTarget(request, body.to());
                yield ResponseEntity.ok(new LoginResponse(
                        sessionLogin.login(request, response, success.userId(), SessionLogin.PASSWORD)));
            }
            // The target waits in the session for the 2-step code (MfaController finishes the login).
            case LoginResult.SecondStepRequired secondStep -> {
                sessionLogin.rememberTarget(request, body.to());
                yield ResponseEntity.ok(new LoginResponse(sessionLogin.beginSecondStep(request, response,
                        secondStep.userId(), secondStep.normalizedEmail())));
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

    /**
     * Answer of a successful login (any method).
     *
     * @param next where the browser should go now
     */
    public record LoginResponse(String next) {
    }
}
