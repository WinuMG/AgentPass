package lk.agentpass.authn.totp;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.AccountStatus;
import lk.agentpass.authn.LoginController;
import lk.agentpass.authn.LoginRateLimiter;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SessionLogin;
import lk.agentpass.authn.SessionUser;
import lk.agentpass.authn.User;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.web.ApiProblems;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Turning two-step login (TOTP, FR-08) on and off, for the React account pages.
 *
 * <ul>
 *   <li>{@code POST /api/account/totp/start}: a new secret, kept only in this server session until confirmed.
 *       Needs a recent login (403 {@code reauth_required}), like adding a passkey.</li>
 *   <li>{@code GET /api/account/totp/qr}: the QR code as a PNG (a real URL: the page's CSP forbids {@code data:}).</li>
 *   <li>{@code POST /api/account/totp/confirm {"code"}}: the first code from the app turns two-step login on.</li>
 *   <li>{@code POST /api/account/totp/disable {"code"}}: a current code turns it off.</li>
 * </ul>
 */
@RestController
public class TotpSetupController {

    static final Duration SETUP_TTL = Duration.ofMinutes(10);
    static final int MAX_SETUP_ATTEMPTS = 5;

    private final TotpService totp;
    private final AuditService audit;
    private final AccountStatus accounts;
    private final LoginRateLimiter rateLimiter;
    private final Clock clock;
    private final Duration reauthWindow;

    public TotpSetupController(TotpService totp, AccountStatus accounts, LoginRateLimiter rateLimiter, Clock clock,
            AgentPassProperties properties, AuditService audit) {
        this.totp = totp;
        this.accounts = accounts;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
        this.reauthWindow = properties.webauthn().reauthWindow();
        this.audit = audit;
    }

    @PostMapping("/api/account/totp/start")
    ResponseEntity<?> start(HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        Optional<SessionUser> session = SessionUser.of(request);
        if (session.isEmpty() || session.get().authTime().isBefore(clock.instant().minus(reauthWindow))) {
            return ApiProblems.problem(HttpStatus.FORBIDDEN, "reauth_required",
                    "For your security, please log in again to turn on 2-step verification");
        }
        if (totp.isEnabled(user.get().getId())) {
            return alreadyEnabled();
        }
        String secret = totp.newSecret();
        request.getSession().setAttribute(SessionKeys.TOTP_PENDING,
                new PendingTotpSetup(totp.sealPending(user.get().getId(), secret), clock.instant(), 0));
        return noStore(ResponseEntity.ok()).body(new SetupView(grouped(secret),
                totp.otpauthUri(user.get().getEmail(), secret)));
    }

    @GetMapping("/api/account/totp/qr")
    ResponseEntity<?> qr(HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        Optional<PendingTotpSetup> pending = pending(request.getSession(false));
        if (pending.isEmpty()) {
            return ApiProblems.problem(HttpStatus.NOT_FOUND, "no_setup", "Start the setup again");
        }
        // The picture IS the secret: never cached anywhere.
        String secret = totp.openPending(user.get().getId(), pending.get().sealedSecret());
        return noStore(ResponseEntity.ok()).contentType(MediaType.IMAGE_PNG)
                .body(totp.qrPng(user.get().getEmail(), secret));
    }

    @PostMapping("/api/account/totp/confirm")
    ResponseEntity<?> confirm(@RequestBody MfaController.CodeRequest body, HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        HttpSession session = request.getSession();
        // No session lock (sessions live in Redis; each request has its own copy). Two codes sent at the same moment
        // may count as one wrong attempt here; turning two-step login on twice is stopped by the database (one row
        // per user), and only the account's own logged-in user can be here at all.
        Optional<PendingTotpSetup> pending = pending(session);
        if (pending.isEmpty()) {
            return setupExpired();
        }
        String secret = totp.openPending(user.get().getId(), pending.get().sealedSecret());
        OptionalLong step = totp.matchingStep(secret, body == null ? null : body.code());
        if (step.isEmpty()) {
            PendingTotpSetup failed = pending.get().withFailedAttempt();
            if (failed.attempts() >= MAX_SETUP_ATTEMPTS) {
                session.removeAttribute(SessionKeys.TOTP_PENDING);
                return setupExpired();
            }
            session.setAttribute(SessionKeys.TOTP_PENDING, failed);
            return invalidCode();
        }
        try {
            totp.enable(user.get().getId(), secret, step.getAsLong());
        } catch (DataIntegrityViolationException e) {
            // Turned on at the same moment from another session.
            session.removeAttribute(SessionKeys.TOTP_PENDING);
            return alreadyEnabled();
        }
        session.removeAttribute(SessionKeys.TOTP_PENDING);
        // This session has now shown both the password and a code.
        if (SessionLogin.PASSWORD.equals(session.getAttribute(SessionKeys.LOGIN_METHOD))) {
            session.setAttribute(SessionKeys.LOGIN_METHOD, SessionLogin.PASSWORD_TOTP);
        }
        // There are no recovery codes: an admin resets two-step login for someone who lost their phone.
        return ResponseEntity.ok(Map.of("totpEnabled", true));
    }

    @PostMapping("/api/account/totp/disable")
    ResponseEntity<?> disable(@RequestBody MfaController.CodeRequest body, HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        if (!totp.isEnabled(user.get().getId())) {
            return ApiProblems.problem(HttpStatus.CONFLICT, "totp_not_enabled", "2-step verification is not on");
        }
        if (rateLimiter.isTotpBlocked(user.get().getId())) {
            notDisabled(user.get(), AuditResult.BLOCKED, "too_many_attempts");
            return ApiProblems.problem(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts",
                    LoginController.TOO_MANY_ATTEMPTS);
        }
        if (!totp.verifyAndUse(user.get().getId(), body == null ? null : body.code())) {
            rateLimiter.recordTotpFailure(user.get().getId());
            notDisabled(user.get(), AuditResult.FAILURE, "bad_code");
            return invalidCode();
        }
        totp.disableOwn(user.get().getId());
        return ResponseEntity.noContent().build();
    }

    /** Someone at a logged-in browser who cannot give a code may not be the owner: keep a record of each try. */
    private void notDisabled(User user, AuditResult result, String reason) {
        audit.record(AuditEvent.of(AuditEventType.TOTP_DISABLED).withUser(user.getId()).withResult(result)
                .withDetails(Map.of("reason", reason)));
    }

    private Optional<PendingTotpSetup> pending(HttpSession session) {
        if (session == null || !(session.getAttribute(SessionKeys.TOTP_PENDING) instanceof PendingTotpSetup pending)) {
            return Optional.empty();
        }
        if (pending.started().plus(SETUP_TTL).isBefore(clock.instant())) {
            session.removeAttribute(SessionKeys.TOTP_PENDING);
            return Optional.empty();
        }
        return Optional.of(pending);
    }

    /** "ABCD EFGH ..." is easier to type into a phone than 32 letters in a row. */
    static String grouped(String secret) {
        return secret.replaceAll("(.{4})(?!$)", "$1 ");
    }

    private static ResponseEntity.BodyBuilder noStore(ResponseEntity.BodyBuilder builder) {
        return builder.cacheControl(CacheControl.noStore());
    }

    private static ResponseEntity<?> notLoggedIn() {
        return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "not_logged_in", "Please log in");
    }

    private static ResponseEntity<?> alreadyEnabled() {
        return ApiProblems.problem(HttpStatus.CONFLICT, "totp_already_enabled", "2-step verification is already on");
    }

    private static ResponseEntity<?> setupExpired() {
        return ApiProblems.problem(HttpStatus.BAD_REQUEST, "setup_expired",
                "The setup expired. Please start again and scan the new QR code.");
    }

    private static ResponseEntity<?> invalidCode() {
        return ApiProblems.problem(HttpStatus.BAD_REQUEST, "invalid_code", "That code is not right. Try again.");
    }

    /**
     * @param secret     the secret in groups of four, for typing by hand
     * @param otpauthUri the link the QR code carries
     */
    record SetupView(String secret, String otpauthUri) {

        @Override
        public String toString() {
            return "SetupView[***]";
        }
    }
}
