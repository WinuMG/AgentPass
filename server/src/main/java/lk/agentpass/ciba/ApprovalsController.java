package lk.agentpass.ciba;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.AccountStatus;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.User;
import lk.agentpass.ciba.CibaRequest.Status;
import lk.agentpass.consents.AgentConsentService;
import lk.agentpass.oauth.ScopeDescriptions;
import lk.agentpass.web.ApiProblems;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.WebUtils;

/**
 * The user's side of CIBA (FR-13): the requests waiting for their approval, and their decision. Used by the
 * phone-friendly {@code /approve} pages.
 *
 * <ul>
 *   <li>{@code GET /api/approvals}: the pending requests that can still be approved, newest first.</li>
 *   <li>{@code GET /api/approvals/{id}}: one request, also after it was decided.</li>
 *   <li>{@code POST /api/approvals/{id}} {@code {"decision": "approve" | "deny"}}: 200 {@code {"status": ...}}.
 *       Approving needs a passkey confirmation of this user ({@code /api/auth/passkey/confirm/*}) no older than
 *       {@code agentpass.ciba-confirm-window}, and uses it up: one confirmation, one approval (403
 *       {@code passkey_required}). Denying never needs one. 409 {@code already_decided}, or
 *       {@code no_longer_valid} when the consent or the agent ended meanwhile; 400 {@code invalid_decision}.</li>
 * </ul>
 * Every path answers 401 {@code not_logged_in} without a session, and 404 {@code not_found} for a request that is
 * missing, expired or someone else's (one answer, so ids cannot be probed).
 */
@RestController
public class ApprovalsController {

    private final AccountStatus accounts;
    private final CibaRequests requests;
    private final AgentAccess agents;
    private final AgentConsentService consents;
    private final AuditService audit;
    private final Clock clock;
    private final Duration confirmWindow;

    public ApprovalsController(AccountStatus accounts, CibaRequests requests, AgentAccess agents,
            AgentConsentService consents, AuditService audit, Clock clock,
            @Value("${agentpass.ciba-confirm-window:5m}") Duration confirmWindow) {
        this.accounts = accounts;
        this.requests = requests;
        this.agents = agents;
        this.consents = consents;
        this.audit = audit;
        this.clock = clock;
        this.confirmWindow = confirmWindow;
    }

    @GetMapping("/api/approvals")
    ResponseEntity<?> list(HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        // A request whose consent or agent has ended can no longer be approved: it is not shown.
        List<ApprovalView> pending = requests.pendingFor(user.get().getId()).stream()
                .filter(this::stillValid)
                .map(this::view)
                .flatMap(Optional::stream)
                .toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(pending);
    }

    @GetMapping("/api/approvals/{id}")
    ResponseEntity<?> one(@PathVariable String id, HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        Optional<ApprovalView> found = mine(id, user.get().getId()).flatMap(this::view);
        if (found.isEmpty()) {
            return notFound();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(found.get());
    }

    @PostMapping("/api/approvals/{id}")
    ResponseEntity<?> decide(@PathVariable String id, @RequestBody(required = false) DecisionRequest body,
            HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return notLoggedIn();
        }
        String decision = body == null ? null : body.decision();
        if (!"approve".equals(decision) && !"deny".equals(decision)) {
            return ApiProblems.problem(HttpStatus.BAD_REQUEST, "invalid_decision",
                    "decision must be \"approve\" or \"deny\"");
        }
        UUID userId = user.get().getId();
        Optional<CibaRequest> found = mine(id, userId);
        if (found.isEmpty()) {
            return notFound();
        }
        CibaRequest ticket = found.get();
        if (ticket.status() != Status.PENDING) {
            return alreadyDecided();
        }
        boolean approve = "approve".equals(decision);
        if (approve) {
            if (!useConfirmation(request.getSession(false))) {
                return ApiProblems.problem(HttpStatus.FORBIDDEN, "passkey_required",
                        "Confirm it's you with your passkey to approve");
            }
            if (!stillValid(ticket)) {
                requests.remove(ticket);
                return ApiProblems.problem(HttpStatus.CONFLICT, "no_longer_valid",
                        "This request can no longer be approved: the agent's permission has ended");
            }
        }
        return switch (requests.decide(ticket.requestId(), userId, approve)) {
            case GONE -> notFound();
            case ALREADY_DECIDED -> alreadyDecided();
            case DONE -> {
                audit.record(approve
                        ? AuditEvent.of(AuditEventType.CIBA_APPROVED)
                                .withUser(userId)
                                .withAgent(ticket.agentId(), ticket.clientId())
                                .withScopes(ticket.scopes())
                                .withDetails(Map.of("request_id", ticket.requestId(),
                                        "binding_message", ticket.bindingMessage(), "method", "passkey"))
                        : AuditEvent.of(AuditEventType.CIBA_DENIED)
                                .withUser(userId)
                                .withAgent(ticket.agentId(), ticket.clientId())
                                .withScopes(ticket.scopes())
                                .withDetails(Map.of("request_id", ticket.requestId(),
                                        "binding_message", ticket.bindingMessage())));
                yield ResponseEntity.ok(Map.of("status", approve ? "approved" : "denied"));
            }
        };
    }

    /**
     * Takes the session's passkey confirmation if it is fresh. It is removed either way: a confirmation is good for
     * one approval only.
     */
    private boolean useConfirmation(HttpSession session) {
        if (session == null) {
            return false;
        }
        synchronized (WebUtils.getSessionMutex(session)) {
            Object confirmedAt = session.getAttribute(SessionKeys.PASSKEY_CONFIRMED_AT);
            session.removeAttribute(SessionKeys.PASSKEY_CONFIRMED_AT);
            return confirmedAt instanceof Instant at && !at.isBefore(clock.instant().minus(confirmWindow));
        }
    }

    /** The agent may still act and the very consent the request stood on is still in force. */
    private boolean stillValid(CibaRequest ticket) {
        boolean agentOk = agents.agentOf(ticket.clientId())
                .filter(agent -> agent.getId().equals(ticket.agentId()) && agents.mayAct(agent)).isPresent();
        boolean consentOk = consents.active(ticket.userId(), ticket.agentId())
                .filter(consent -> consent.getId().equals(ticket.consentId())).isPresent();
        return agentOk && consentOk;
    }

    private Optional<CibaRequest> mine(String id, UUID userId) {
        return requests.find(id).filter(found -> found.userId().equals(userId));
    }

    /** A request as the page shows it; empty when its agent was deleted meanwhile. */
    private Optional<ApprovalView> view(CibaRequest ticket) {
        return agents.agentOf(ticket.clientId()).filter(agent -> agent.getId().equals(ticket.agentId()))
                .map(agent -> new ApprovalView(ticket.requestId(), agent.getName(), ticket.bindingMessage(),
                        ticket.scopes().stream().map(scope -> scopeView(agent, scope)).toList(),
                        ticket.resource(), ticket.status().value(),
                        ticket.expiresAt(),
                        Math.max(0, Duration.between(clock.instant(), ticket.expiresAt()).toSeconds()),
                        PaymentView.of(ticket.payment())));
    }

    private static ScopeView scopeView(Agent agent, String scope) {
        return new ScopeView(scope, ScopeDescriptions.describe(scope), agent.getRiskyScopes().contains(scope));
    }

    private static ResponseEntity<?> notLoggedIn() {
        return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "not_logged_in", "Please log in");
    }

    private static ResponseEntity<?> notFound() {
        return ApiProblems.problem(HttpStatus.NOT_FOUND, "not_found", "This request has ended or does not exist");
    }

    private static ResponseEntity<?> alreadyDecided() {
        return ApiProblems.problem(HttpStatus.CONFLICT, "already_decided", "This request was already decided");
    }

    record DecisionRequest(String decision) {
    }

    /**
     * One request on the approval page.
     *
     * @param bindingMessage the agent's exact words; the page shows them as plain text
     * @param secondsLeft    by the server's clock, so a phone with a wrong clock still counts down correctly
     */
    record ApprovalView(String id, String agentName, String bindingMessage, List<ScopeView> scopes, String resource,
            String status, Instant expiresAt, long secondsLeft, PaymentView payment) {
    }

    /** The one payment the request is for (RFC 9396), or {@code null} when the agent named none. */
    record PaymentView(String orderId, long amount, String currency, String payee) {

        static PaymentView of(PaymentDetails payment) {
            return payment == null ? null
                    : new PaymentView(payment.orderId(), payment.amount(), payment.currency(), payment.payee());
        }
    }

    record ScopeView(String name, String description, boolean risky) {
    }
}
