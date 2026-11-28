package lk.agentpass.authn.passkey;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.Optional;
import lk.agentpass.authn.AccountStatus;
import lk.agentpass.authn.LoginController;
import lk.agentpass.authn.LoginRateLimiter;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.User;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * "Confirm it's you" with a passkey, for a user who is already logged in: before approving a risky action (CIBA,
 * {@code /approve}). Unlike a login, it never changes who is logged in, and only a passkey of this very account
 * counts.
 *
 * <ul>
 *   <li>{@code POST /api/auth/passkey/confirm/start}: the options for {@code navigator.credentials.get}, offering
 *       only this user's passkeys; 409 {@code no_passkey} when the account has none; 401 {@code not_logged_in}.</li>
 *   <li>{@code POST /api/auth/passkey/confirm/finish}: 204 and the session remembers the moment
 *       ({@link SessionKeys#PASSKEY_CONFIRMED_AT}); 401 {@code passkey_failed} otherwise (counted per IP address,
 *       like a login); 429 when blocked.</li>
 * </ul>
 */
@RestController
public class PasskeyConfirmController {

    private final PasskeyService service;
    private final AccountStatus accounts;
    private final LoginRateLimiter rateLimiter;
    private final Clock clock;

    public PasskeyConfirmController(PasskeyService service, AccountStatus accounts, LoginRateLimiter rateLimiter,
            Clock clock) {
        this.service = service;
        this.accounts = accounts;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
    }

    @PostMapping("/api/auth/passkey/confirm/start")
    ResponseEntity<?> start(HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        if (rateLimiter.isIpBlocked(request.getRemoteAddr())) {
            return tooManyAttempts();
        }
        Optional<JsonNode> options = service.startConfirm(request.getSession(false), user.get().getId());
        if (options.isEmpty()) {
            return ApiProblems.problem(HttpStatus.CONFLICT, "no_passkey",
                    "Add a passkey to your account first");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(options.get());
    }

    @PostMapping("/api/auth/passkey/confirm/finish")
    ResponseEntity<?> finish(@RequestBody PasskeyLoginController.FinishRequest body, HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        String ip = request.getRemoteAddr();
        if (rateLimiter.isIpBlocked(ip)) {
            return tooManyAttempts();
        }
        boolean confirmed = body.credential() != null && body.credential().isObject()
                && service.finishConfirm(request.getSession(false), user.get().getId(), body.credential().toString());
        if (!confirmed) {
            rateLimiter.recordIpFailure(ip);
            return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "passkey_failed",
                    PasskeyLoginController.PASSKEY_FAILED);
        }
        request.getSession(false).setAttribute(SessionKeys.PASSKEY_CONFIRMED_AT, clock.instant());
        return ResponseEntity.noContent().build();
    }

    private static ResponseEntity<?> notLoggedIn() {
        return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "not_logged_in", "Please log in");
    }

    private static ResponseEntity<?> tooManyAttempts() {
        return ApiProblems.problem(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts",
                LoginController.TOO_MANY_ATTEMPTS);
    }
}
