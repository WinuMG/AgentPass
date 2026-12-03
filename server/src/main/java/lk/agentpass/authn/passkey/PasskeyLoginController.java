package lk.agentpass.authn.passkey;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.LoginController;
import lk.agentpass.authn.LoginController.LoginResponse;
import lk.agentpass.authn.LoginRateLimiter;
import lk.agentpass.authn.SessionLogin;
import lk.agentpass.authn.passkey.PasskeyService.Login;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * Log in with a passkey (FR-07), for the React login page. No email is typed: the device offers the passkeys it
 * has for this site and signs the server's challenge.
 *
 * <ul>
 *   <li>{@code POST /api/auth/passkey/login/start}: the options for {@code navigator.credentials.get}.</li>
 *   <li>{@code POST /api/auth/passkey/login/finish}: 200 {@code {"next": ...}} like a password login, or 401
 *       {@code passkey_failed} (one answer for every reason, counted per IP address), or 429.</li>
 * </ul>
 */
@RestController
public class PasskeyLoginController {

    static final String PASSKEY_FAILED = "Passkey sign-in failed";

    private final PasskeyService service;
    private final SessionLogin sessionLogin;
    private final LoginRateLimiter rateLimiter;
    private final AuditService audit;

    public PasskeyLoginController(PasskeyService service, SessionLogin sessionLogin, LoginRateLimiter rateLimiter,
            AuditService audit) {
        this.service = service;
        this.sessionLogin = sessionLogin;
        this.rateLimiter = rateLimiter;
        this.audit = audit;
    }

    @PostMapping("/api/auth/passkey/login/start")
    ResponseEntity<?> start(HttpServletRequest request) {
        if (rateLimiter.isIpBlocked(request.getRemoteAddr())) {
            return tooManyAttempts();
        }
        // A session is needed to remember the challenge; login replaces its id anyway.
        return ResponseEntity.ok(service.startLogin(request.getSession(true)));
    }

    @PostMapping("/api/auth/passkey/login/finish")
    ResponseEntity<?> finish(@RequestBody FinishRequest body, HttpServletRequest request,
            HttpServletResponse response) {
        String ip = request.getRemoteAddr();
        if (rateLimiter.isIpBlocked(ip)) {
            audit.record(AuditEvent.of(AuditEventType.LOGIN_RATE_LIMITED).withResult(AuditResult.BLOCKED)
                    .withIp(ip).withDetails(Map.of("method", SessionLogin.PASSKEY)));
            return tooManyAttempts();
        }
        Login result = body.credential() == null || !body.credential().isObject()
                ? new Login.Failed("no credential")
                : service.finishLogin(request.getSession(false), body.credential().toString());
        return switch (result) {
            case Login.LoggedIn loggedIn -> {
                audit.record(AuditEvent.of(AuditEventType.LOGIN_SUCCESS).withUser(loggedIn.userId()).withIp(ip)
                        .withDetails(Map.of("method", SessionLogin.PASSKEY)));
                sessionLogin.rememberTarget(request, body.to());
                yield ResponseEntity.ok(new LoginResponse(
                        sessionLogin.login(request, response, loggedIn.userId(), SessionLogin.PASSKEY)));
            }
            case Login.Failed failed -> {
                rateLimiter.recordIpFailure(ip);
                audit.record(AuditEvent.of(AuditEventType.LOGIN_FAILURE).withResult(AuditResult.FAILURE).withIp(ip)
                        .withDetails(Map.of("method", SessionLogin.PASSKEY, "reason", "bad_passkey")));
                yield ApiProblems.problem(HttpStatus.UNAUTHORIZED, "passkey_failed", PASSKEY_FAILED);
            }
        };
    }

    private static ResponseEntity<?> tooManyAttempts() {
        return ApiProblems.problem(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts",
                LoginController.TOO_MANY_ATTEMPTS);
    }

    /**
     * The browser's answer.
     *
     * @param credential {@code PublicKeyCredential.toJSON()}
     * @param to         {@code "console"} when the login started from the admin console; otherwise absent
     */
    record FinishRequest(JsonNode credential, String to) {
    }
}
