package lk.agentpass.authn.passkey;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.AccountStatus;
import lk.agentpass.authn.SessionUser;
import lk.agentpass.authn.User;
import lk.agentpass.authn.passkey.PasskeyService.Registration;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * The passkeys of the logged-in account, for the React account page (FR-07).
 *
 * <ul>
 *   <li>{@code POST /api/auth/passkey/register/start} and {@code .../finish}: add a passkey. Only with a login at
 *       most {@code agentpass.webauthn.reauth-window} old (403 {@code reauth_required}), so a stolen session
 *       cannot plant a permanent way back in.</li>
 *   <li>{@code GET /api/account/passkeys}: the list (never credential ids or keys).</li>
 *   <li>{@code DELETE /api/account/passkeys/{id}}: remove one, but never the account's last way to log in.</li>
 * </ul>
 */
@RestController
public class PasskeyRegistrationController {

    static final int MAX_NAME_LENGTH = 100;
    static final String REGISTRATION_FAILED = "The passkey could not be added. Please try again.";

    private final PasskeyService service;
    private final AuditService audit;
    private final PasskeyRepository passkeys;
    private final AccountStatus accounts;
    private final Clock clock;
    private final Duration reauthWindow;
    private final int maxPasskeys;

    public PasskeyRegistrationController(PasskeyService service, PasskeyRepository passkeys, AccountStatus accounts,
            Clock clock, AgentPassProperties properties, AuditService audit) {
        this.audit = audit;
        this.service = service;
        this.passkeys = passkeys;
        this.accounts = accounts;
        this.clock = clock;
        this.reauthWindow = properties.webauthn().reauthWindow();
        this.maxPasskeys = properties.webauthn().maxPasskeysPerUser();
    }

    @PostMapping("/api/auth/passkey/register/start")
    ResponseEntity<?> start(HttpServletRequest request) {
        Optional<SessionUser> signedIn = SessionUser.of(request);
        Optional<User> user = signedIn.flatMap(s -> accounts.signedIn(request));
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        if (signedIn.get().authTime().isBefore(clock.instant().minus(reauthWindow))) {
            return ApiProblems.problem(HttpStatus.FORBIDDEN, "reauth_required",
                    "For your security, please log in again to add a passkey");
        }
        if (!service.hasRoomForAnother(user.get().getId())) {
            return tooMany();
        }
        return ResponseEntity.ok(service.startRegistration(request.getSession(), user.get()));
    }

    @PostMapping("/api/auth/passkey/register/finish")
    ResponseEntity<?> finish(@RequestBody FinishRequest body, HttpServletRequest request) {
        Optional<SessionUser> signedIn = SessionUser.of(request);
        if (signedIn.isEmpty() || accounts.signedIn(request).isEmpty()) {
            return notLoggedIn();
        }
        String name = body.name() == null ? null : body.name().replaceAll("\\p{Cntrl}", "").strip();
        if (name != null && name.length() > MAX_NAME_LENGTH) {
            return ApiProblems.validation(Map.of("name", "At most " + MAX_NAME_LENGTH + " characters"));
        }
        if (body.credential() == null || !body.credential().isObject()) {
            return failed();
        }
        Registration result = service.finishRegistration(request.getSession(), signedIn.get().userId(),
                body.credential().toString(), name == null || name.isEmpty() ? null : name);
        return switch (result) {
            case Registration.Registered registered ->
                    ResponseEntity.status(HttpStatus.CREATED).body(PasskeyView.of(registered.passkey()));
            case Registration.AlreadyRegistered exists -> ApiProblems.problem(HttpStatus.CONFLICT, "passkey_exists",
                    "This passkey is already registered");
            case Registration.TooMany tooMany -> tooMany();
            case Registration.Failed failed -> failed();
        };
    }

    @GetMapping("/api/account/passkeys")
    ResponseEntity<?> list(HttpServletRequest request) {
        Optional<SessionUser> signedIn = SessionUser.of(request);
        if (signedIn.isEmpty() || accounts.signedIn(request).isEmpty()) {
            return notLoggedIn();
        }
        List<PasskeyView> views = passkeys.findByUserIdOrderByCreatedAt(signedIn.get().userId()).stream()
                .map(PasskeyView::of).toList();
        return ResponseEntity.ok(views);
    }

    @DeleteMapping("/api/account/passkeys/{id}")
    ResponseEntity<?> delete(@PathVariable UUID id, HttpServletRequest request) {
        Optional<SessionUser> signedIn = SessionUser.of(request);
        Optional<User> user = signedIn.flatMap(s -> accounts.signedIn(request));
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        // Someone else's passkey looks exactly like one that does not exist.
        Optional<Passkey> passkey = passkeys.findByIdAndUserId(id, user.get().getId());
        if (passkey.isEmpty()) {
            return ApiProblems.problem(HttpStatus.NOT_FOUND, "not_found", "No such passkey");
        }
        boolean otherWayIn = user.get().getPasswordHash() != null || passkeys.countByUserId(user.get().getId()) > 1;
        if (!otherWayIn) {
            return ApiProblems.problem(HttpStatus.CONFLICT, "last_login_method",
                    "This is your only way to log in, so it cannot be removed");
        }
        passkeys.delete(passkey.get());
        audit.record(AuditEvent.of(AuditEventType.PASSKEY_DELETED).withUser(user.get().getId())
                .withDetails(Map.of("name", passkey.get().getName())));
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<?> tooMany() {
        return ApiProblems.problem(HttpStatus.CONFLICT, "too_many_passkeys",
                "You already have " + maxPasskeys + " passkeys. Remove one to add another.");
    }

    private static ResponseEntity<?> failed() {
        return ApiProblems.problem(HttpStatus.BAD_REQUEST, "passkey_registration_failed", REGISTRATION_FAILED);
    }

    private static ResponseEntity<?> notLoggedIn() {
        return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "not_logged_in", "Please log in");
    }

    /**
     * The browser's answer.
     *
     * @param credential {@code PublicKeyCredential.toJSON()}
     * @param name       optional name for the passkey
     */
    record FinishRequest(JsonNode credential, String name) {
    }
}
