package lk.agentpass.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.authn.AccountStatus;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.consents.AgentConsentService;
import lk.agentpass.consents.Consent;
import lk.agentpass.consents.ConsentDuration;
import lk.agentpass.web.ApiProblems;
import lk.agentpass.web.OneTimeClaims;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The "Allow test-app to see your email?" step, for the React consent page.
 *
 * <p>The request being answered stays in the session (never in the page), so the user cannot change the app, the
 * scopes or the return address.
 *
 * <ul>
 *   <li>{@code GET /api/consent}: 200 with {@code kind} {@code "app"} (the app and scopes) or {@code "agent"} (FR-11:
 *       the agent, its owner, the scopes, the risky actions that are asked one by one, and the duration choices);
 *       401 {@code not_logged_in}; 404 {@code no_pending_request}; 409 {@code agent_unavailable}</li>
 *   <li>{@code POST /api/consent} {@code {"requestId": "...", "decision": "allow" | "deny", "duration": "1h"}}: 200
 *       {@code {"redirect": "<url>"}}; 400 {@code invalid_decision} or (agents) {@code invalid_duration}; 401; 404;
 *       409 {@code consent_changed}</li>
 * </ul>
 * An agent consent is saved in {@code consents} with an end date, never in {@code app_consents}.
 */
@RestController
public class ConsentController {

    private static final Logger LOG = LoggerFactory.getLogger(ConsentController.class);

    /** Longer than a sign-in request can wait for its answer (the session's own lifetime). */
    static final Duration PENDING_CLAIM_TTL = Duration.ofHours(1);

    static final String NO_PENDING_REQUEST = "This sign-in request has ended. Go back to the app and start again.";
    static final String CONSENT_CHANGED =
            "Another sign-in was started in this browser. Reload this page to see what is being asked.";

    private final ClientRepository clients;
    private final AppConsentStore consents;
    private final AuthorizationCodeStore codes;
    private final AuthorizeRedirects redirects;
    private final AccountStatus accounts;
    private final AgentAccess agents;
    private final AgentConsentService agentConsents;
    private final ResourceServers resources;
    private final OneTimeClaims claims;

    public ConsentController(ClientRepository clients, AppConsentStore consents, AuthorizationCodeStore codes,
            AuthorizeRedirects redirects, AccountStatus accounts, AgentAccess agents,
            AgentConsentService agentConsents, ResourceServers resources, OneTimeClaims claims) {
        this.claims = claims;
        this.accounts = accounts;
        this.clients = clients;
        this.consents = consents;
        this.codes = codes;
        this.redirects = redirects;
        this.agents = agents;
        this.agentConsents = agentConsents;
        this.resources = resources;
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
        Optional<Agent> agent = agents.agentOf(client.get().getId());
        if (agent.isPresent()) {
            if (!agents.mayAct(agent.get())) {
                return agentUnavailable();
            }
            // Offered again from the agent's current settings: an admin may have changed them since /authorize.
            List<String> offered = AgentConsentService.offer(agent.get(), pending.request().scopes());
            return ResponseEntity.ok(new AgentConsentView("agent", pending.id(), agent.get().getName(),
                    agents.ownerEmail(agent.get()), views(offered), views(agent.get().getRiskyScopes()),
                    ConsentDuration.choices()));
        }
        // A self-registered app's name was chosen by whoever registered it: the page says so, and shows where the
        // user will be sent back to, which the name cannot fake.
        boolean dynamic = client.get().isDynamic();
        // The API the token will be for (RFC 8707), so the user sees what the app may use it on.
        String resource = pending.request().resource();
        String resourceName = resource == null ? null
                : resources.find(resource).map(ResourceServers.Api::name).orElse(resource);
        return ResponseEntity.ok(new ConsentView("app", pending.id(), client.get().getName(),
                views(pending.request().scopes()), dynamic,
                dynamic ? URI.create(pending.request().redirectUri()).getAuthority() : null, resource, resourceName));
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

        PendingAuthorization taken;
        Optional<Agent> agent;
        Optional<ConsentDuration> duration;
        if (!(session.getAttribute(SessionKeys.PENDING_AUTHORIZATION) instanceof PendingAuthorization pending)) {
            return noPendingRequest();
        }
        if (!pending.id().equals(body.requestId())) {
            return ApiProblems.problem(HttpStatus.CONFLICT, "consent_changed", CONSENT_CHANGED);
        }
        agent = agents.agentOf(pending.request().clientId());
        duration = ConsentDuration.of(body.duration());
        // Checked before the request is used up, so the user can simply choose again.
        if (allow && agent.isPresent() && duration.isEmpty()) {
            return ApiProblems.problem(HttpStatus.BAD_REQUEST, "invalid_duration",
                    "Choose how long: " + String.join(", ", ConsentDuration.choices()));
        }
        // Two clicks (two requests, maybe on two server copies, each with its own copy of the session) can never
        // both use the request: only the one that claims its id goes on.
        if (!claims.claim(claimName(pending), PENDING_CLAIM_TTL)) {
            return noPendingRequest();
        }
        session.removeAttribute(SessionKeys.PENDING_AUTHORIZATION);
        taken = pending;

        // If saving the answer fails (an error, not a refusal), the request goes back into the session: the user can
        // simply click again instead of being told the sign-in has ended.
        boolean answered = false;
        try {
            ResponseEntity<?> answer = answer(user.get(), allow, agent, duration, taken.request(), request);
            answered = true;
            return answer;
        } finally {
            if (!answered) {
                putBack(session, taken);
            }
        }
    }

    private ResponseEntity<?> answer(SignedInUser signedIn, boolean allow, Optional<Agent> agent,
            Optional<ConsentDuration> duration, AuthorizationRequest authorization, HttpServletRequest request) {
        if (!allow) {
            agent.ifPresent(found -> agentConsents.denied(signedIn.userId(), found, authorization.scopes(),
                    request.getRemoteAddr()));
            return ResponseEntity.ok(new ConsentResult(redirects.error(authorization.redirectUri(),
                    "access_denied", "The user denied the request", authorization.state())));
        }
        if (agent.isPresent()) {
            return allowAgent(signedIn, agent.get(), duration.orElseThrow(), authorization, request.getRemoteAddr());
        }
        consents.grant(signedIn.userId(), authorization.clientId(), authorization.scopes());
        String code = codes.issue(AuthorizationCode.of(authorization, signedIn.userId(), signedIn.authTime()));
        return ResponseEntity.ok(new ConsentResult(redirects.code(authorization, code)));
    }

    /**
     * Puts a request back after a failed answer, unless the user has started another sign-in meanwhile, and gives
     * its claim back so the next click can use it.
     */
    private void putBack(HttpSession session, PendingAuthorization pending) {
        LOG.warn("Saving the answer to sign-in request {} failed; it was kept so the user can try again",
                pending.id());
        try {
            if (session.getAttribute(SessionKeys.PENDING_AUTHORIZATION) == null) {
                session.setAttribute(SessionKeys.PENDING_AUTHORIZATION, pending);
                claims.release(claimName(pending));
            }
        } catch (IllegalStateException e) {
            // The session ended meanwhile (logout): there is nothing to put it back into.
            LOG.debug("Session ended before sign-in request {} could be kept", pending.id());
        }
    }

    /**
     * "Allow" for an agent: checked again against the agent as it is now (it may have been suspended, or its scopes
     * changed, while the page was open), saved with an end date, and the code carries exactly what was allowed.
     */
    private ResponseEntity<?> allowAgent(SignedInUser signedIn, Agent agent, ConsentDuration duration,
            AuthorizationRequest authorization, String ip) {
        if (!agents.mayAct(agent)) {
            return ResponseEntity.ok(new ConsentResult(redirects.error(authorization.redirectUri(),
                    "unauthorized_client", "This agent may not act now", authorization.state())));
        }
        List<String> offered = AgentConsentService.offer(agent, authorization.scopes());
        if (offered.isEmpty()) {
            return ResponseEntity.ok(new ConsentResult(redirects.error(authorization.redirectUri(),
                    "invalid_scope", "These actions are approved one at a time", authorization.state())));
        }
        Consent consent;
        try {
            consent = agentConsents.grant(signedIn.userId(), agent, offered, duration, ip);
        } catch (DataIntegrityViolationException e) {
            // The same user allowed the same agent at the same moment in another tab: use that consent.
            consent = agentConsents.active(signedIn.userId(), agent.getId())
                    .filter(saved -> saved.covers(offered))
                    .orElse(null);
            if (consent == null) {
                return ApiProblems.problem(HttpStatus.CONFLICT, "consent_changed", CONSENT_CHANGED);
            }
        }
        AuthorizationRequest granted = new AuthorizationRequest(authorization.clientId(), authorization.redirectUri(),
                offered, authorization.state(), authorization.codeChallenge(), authorization.nonce(),
                authorization.resource());
        String code = codes.issue(AuthorizationCode.forConsent(granted, signedIn.userId(), signedIn.authTime(),
                consent.getId(), consent.getExpiresAt()));
        return ResponseEntity.ok(new ConsentResult(redirects.code(granted, code)));
    }

    private static String claimName(PendingAuthorization pending) {
        return "consent-request:" + pending.id();
    }

    private static List<ScopeView> views(List<String> scopes) {
        return scopes.stream().map(scope -> new ScopeView(scope, ScopeDescriptions.describe(scope))).toList();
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

    private static ResponseEntity<?> agentUnavailable() {
        return ApiProblems.problem(HttpStatus.CONFLICT, "agent_unavailable",
                "This agent may not act right now. Go back to the agent and try again later.");
    }

    /**
     * What the consent page shows for an app ({@code kind} is {@code "app"}).
     *
     * @param dynamic    the app registered itself ({@code POST /register}); nobody checked who made it
     * @param returnHost for such an app, where the user is sent back to (host and port); otherwise {@code null}
     * @param resource   the API the app's token will be for (RFC 8707), or {@code null} for the app itself
     * @param resourceName that API's name for people ("MediBot tools")
     */
    record ConsentView(String kind, String requestId, String clientName, List<ScopeView> scopes, boolean dynamic,
            String returnHost, String resource, String resourceName) {
    }

    /**
     * What the consent page shows for an AI agent ({@code kind} is {@code "agent"}).
     *
     * @param scopes      what the user is asked to allow (never a risky scope)
     * @param riskyScopes what the agent will ask about each time, never allowed here
     * @param durations   the choices, shortest first: {@code 1h}, {@code 1d}, {@code 7d}
     */
    record AgentConsentView(String kind, String requestId, String agentName, String ownerEmail,
            List<ScopeView> scopes, List<ScopeView> riskyScopes, List<String> durations) {
    }

    /** One scope with its plain-word description. */
    record ScopeView(String name, String description) {
    }

    /**
     * The user's answer.
     *
     * @param duration for an agent only: {@code 1h}, {@code 1d} or {@code 7d}
     */
    record ConsentDecision(String requestId, String decision, String duration) {
    }

    /** Where the browser goes next: back to the app. */
    record ConsentResult(String redirect) {
    }
}
