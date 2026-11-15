package lk.agentpass.authn.totp;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import lk.agentpass.authn.AccountStatus;
import lk.agentpass.authn.LoginController;
import lk.agentpass.authn.LoginController.LoginResponse;
import lk.agentpass.authn.LoginRateLimiter;
import lk.agentpass.authn.MfaPending;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SessionLogin;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.WebUtils;

/**
 * The second step of a password login (FR-08): {@code POST /api/auth/mfa/totp {"code": "123456"}}.
 *
 * <ul>
 *   <li>200 {@code {"next": ...}}: logged in, exactly like any other login (back to {@code /authorize} if that is
 *       where the user came from).</li>
 *   <li>401 {@code invalid_code}: try again; after {@link #MAX_ATTEMPTS} wrong codes in this session 401
 *       {@code mfa_restart} (log in again).</li>
 *   <li>401 {@code mfa_expired}: no second step in progress, or it is older than {@link #PENDING_TTL}.</li>
 *   <li>429 {@code too_many_attempts}: too many wrong codes for this account, whatever the session.</li>
 * </ul>
 */
@RestController
public class MfaController {

    static final int MAX_ATTEMPTS = 5;
    static final Duration PENDING_TTL = Duration.ofMinutes(5);

    private final TotpService totp;
    private final SessionLogin sessionLogin;
    private final LoginRateLimiter rateLimiter;
    private final AccountStatus accounts;
    private final Clock clock;

    public MfaController(TotpService totp, SessionLogin sessionLogin, LoginRateLimiter rateLimiter,
            AccountStatus accounts, Clock clock) {
        this.totp = totp;
        this.sessionLogin = sessionLogin;
        this.rateLimiter = rateLimiter;
        this.accounts = accounts;
        this.clock = clock;
    }

    @PostMapping("/api/auth/mfa/totp")
    ResponseEntity<?> verify(@RequestBody CodeRequest body, HttpServletRequest request, HttpServletResponse response) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return expired();
        }
        // One code at a time per session: the attempt counter must not be raced.
        synchronized (WebUtils.getSessionMutex(session)) {
            if (!(session.getAttribute(SessionKeys.MFA_PENDING) instanceof MfaPending pending)
                    || pending.started().plus(PENDING_TTL).isBefore(clock.instant())) {
                session.removeAttribute(SessionKeys.MFA_PENDING);
                return expired();
            }
            if (rateLimiter.isTotpBlocked(pending.userId())) {
                return ApiProblems.problem(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts",
                        LoginController.TOO_MANY_ATTEMPTS);
            }
            if (!accounts.isActive(pending.userId())) {
                session.removeAttribute(SessionKeys.MFA_PENDING);
                return restart();
            }
            if (totp.verifyAndUse(pending.userId(), body == null ? null : body.code())) {
                rateLimiter.clearEmail(pending.email());
                rateLimiter.clearTotp(pending.userId());
                // TODO(audit): record login.success with method password+totp (Day 30)
                return ResponseEntity.ok(new LoginResponse(
                        sessionLogin.login(request, response, pending.userId(), SessionLogin.PASSWORD_TOTP)));
            }
            rateLimiter.recordTotpFailure(pending.userId());
            MfaPending failed = pending.withFailedAttempt();
            if (failed.attempts() >= MAX_ATTEMPTS) {
                session.removeAttribute(SessionKeys.MFA_PENDING);
                return restart();
            }
            session.setAttribute(SessionKeys.MFA_PENDING, failed);
            return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "invalid_code", "That code is not right. Try again.");
        }
    }

    private static ResponseEntity<?> expired() {
        return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "mfa_expired",
                "Your sign-in expired. Please log in again.");
    }

    private static ResponseEntity<?> restart() {
        return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "mfa_restart",
                "Too many wrong codes. Please log in again.");
    }

    /**
     * @param code the 6 digits from the authenticator app
     */
    record CodeRequest(String code) {

        @Override
        public String toString() {
            return "CodeRequest[***]";
        }
    }
}
