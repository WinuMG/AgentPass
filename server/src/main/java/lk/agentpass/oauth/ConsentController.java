package lk.agentpass.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.Optional;
import lk.agentpass.authn.AccountStatus;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.WebUtils;

/**
 * The "Allow test-app to see your email?" step, for the React consent page.
 *
 * <p>The request being answered stays in the session (never in the page), so the user cannot change the app, the
 * scopes or the return address.
 *
 * <ul>
 *   <li>{@code GET /api/consent}: 200 with the app and scopes; 401 {@code not_logged_in};
 *       404 {@code no_pending_request}</li>
 *   <li>{@code POST /api/consent} {@code {"requestId": "...", "decision": "allow" | "deny"}}: 200
 *       {@code {"redirect": "<url>"}}; 400 {@code invalid_decision}; 401; 404; 409 {@code consent_changed}</li>
 * </ul>
 */
@RestController
public class ConsentController {

    static final String NO_PENDING_REQUEST = "This sign-in request has ended. Go back to the app and start again.";
    static final String CONSENT_CHANGED =
            "Another sign-in was started in this browser. Reload this page to see what is being asked.";

    private final ClientRepository clients;
    private final AppConsentStore consents;
    private final AuthorizationCodeStore codes;
    private final AuthorizeRedirects redirects;
    private final AccountStatus accounts;

    public ConsentController(ClientRepository clients, AppConsentStore consents, AuthorizationCodeStore codes,
            AuthorizeRedirects redirects, AccountStatus accounts) {
        this.accounts = accounts;
        this.clients = clients;
        this.consents = consents;
        this.codes = codes;
        this.redirects = redirects;
    }

    @GetMapping("/api/consent")
    ResponseEntity<?> show(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (signedIn(session).isEmpty()) {
            return notLoggedIn();
        }
        if (!(session.getAttribute(SessionKeys.PENDING_AUTHORIZATION) instanceof PendingAuthorization pending)) {
            return noPendingRequest();
        }
        Optional<Client> client = clients.findById(pending.request().clientId());
        if (client.isEmpty()) {
            return noPendingRequest();
        }
        List<ScopeView> scopes = pending.request().scopes().stream()
                .map(scope -> new ScopeView(scope, ScopeDescriptions.describe(scope)))
                .toList();
        return ResponseEntity.ok(new ConsentView(pending.id(), client.get().getName(), scopes));
    }

    @PostMapping("/api/consent")
    ResponseEntity<?> decide(@RequestBody ConsentDecision body, HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Optional<SignedInUser> user = signedIn(session);
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        boolean allow = "allow".equals(body.decision());
        if (!allow && !"deny".equals(body.decision())) {
            return ApiProblems.problem(HttpStatus.BAD_REQUEST, "invalid_decision", "Choose Allow or Deny");
        }

        AuthorizationRequest authorization;
        // Take the pending request out under the session lock: two clicks can never use it twice.
        synchronized (WebUtils.getSessionMutex(session)) {
            if (!(session.getAttribute(SessionKeys.PENDING_AUTHORIZATION) instanceof PendingAuthorization pending)) {
                return noPendingRequest();
            }
            if (!pending.id().equals(body.requestId())) {
                return ApiProblems.problem(HttpStatus.CONFLICT, "consent_changed", CONSENT_CHANGED);
            }
            session.removeAttribute(SessionKeys.PENDING_AUTHORIZATION);
            authorization = pending.request();
        }

        if (!allow) {
            return ResponseEntity.ok(new ConsentResult(redirects.error(authorization.redirectUri(),
                    "access_denied", "The user denied the request", authorization.state())));
        }
        SignedInUser signedIn = user.get();
        consents.grant(signedIn.userId(), authorization.clientId(), authorization.scopes());
        String code = codes.issue(AuthorizationCode.of(authorization, signedIn.userId(), signedIn.authTime()));
        return ResponseEntity.ok(new ConsentResult(redirects.code(authorization, code)));
    }

    /** The session's user, only while the account may still be used (not deleted, not disabled). */
    private Optional<SignedInUser> signedIn(HttpSession session) {
        return SignedInUser.from(session).filter(user -> accounts.isActive(user.userId()));
    }

    private static ResponseEntity<?> notLoggedIn() {
        return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "not_logged_in", "Please log in");
    }

    private static ResponseEntity<?> noPendingRequest() {
        return ApiProblems.problem(HttpStatus.NOT_FOUND, "no_pending_request", NO_PENDING_REQUEST);
    }

    /** What the consent page shows. */
    record ConsentView(String requestId, String clientName, List<ScopeView> scopes) {
    }

    /** One scope with its plain-word description. */
    record ScopeView(String name, String description) {
    }

    /** The user's answer. */
    record ConsentDecision(String requestId, String decision) {
    }

    /** Where the browser goes next: back to the app. */
    record ConsentResult(String redirect) {
    }
}
