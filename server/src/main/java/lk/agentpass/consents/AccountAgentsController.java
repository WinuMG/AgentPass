package lk.agentpass.consents;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.authn.AccountStatus;
import lk.agentpass.authn.User;
import lk.agentpass.consents.ConsentQueries.ConnectedAgent;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The user's "Connected agents" (FR-11): which AI agents may act for them now, and stopping one at any moment.
 *
 * <ul>
 *   <li>{@code GET /api/account/agents}: 200 with the consents in force; 401 {@code not_logged_in}.</li>
 *   <li>{@code POST /api/account/agents/{consentId}/revoke}: 204 (also when it was already revoked); 404 for an
 *       unknown consent or someone else's, so ids cannot be probed.</li>
 * </ul>
 */
@RestController
public class AccountAgentsController {

    private final AccountStatus accounts;
    private final ConsentQueries queries;
    private final ConsentRevocationService revocation;

    public AccountAgentsController(AccountStatus accounts, ConsentQueries queries,
            ConsentRevocationService revocation) {
        this.accounts = accounts;
        this.queries = queries;
        this.revocation = revocation;
    }

    @GetMapping("/api/account/agents")
    ResponseEntity<?> list(HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        List<ConnectedAgent> agents = queries.connectedAgents(user.get().getId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(agents);
    }

    @PostMapping("/api/account/agents/{consentId}/revoke")
    ResponseEntity<?> revoke(@PathVariable UUID consentId, HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        if (!revocation.revokeByUser(user.get().getId(), consentId, request.getRemoteAddr())) {
            return ApiProblems.problem(HttpStatus.NOT_FOUND, "not_found", "No such connected agent");
        }
        return ResponseEntity.noContent().build();
    }

    private static ResponseEntity<?> notLoggedIn() {
        return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "not_logged_in", "Please log in");
    }
}
