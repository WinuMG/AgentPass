package lk.agentpass.ciba;

import static lk.agentpass.oauth.OAuthResponses.error;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.EmailAddress;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.ciba.CibaRequests.Created;
import lk.agentpass.ciba.CibaRequests.NewRequest;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.config.ResourceServers.Api;
import lk.agentpass.consents.AgentConsentService;
import lk.agentpass.consents.Consent;
import lk.agentpass.delegation.Attempt;
import lk.agentpass.delegation.ScopePolicy;
import lk.agentpass.oauth.ApiScopes;
import lk.agentpass.oauth.ApiScopes.Result.Refused;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientAuthentication.Authenticated;
import lk.agentpass.oauth.ClientAuthentication.Failed;
import lk.agentpass.oauth.ClientAuthenticator;
import lk.agentpass.oauth.GrantTypes;
import lk.agentpass.oauth.OAuthResponses;
import lk.agentpass.oauth.ScopeDescriptions;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /bc-authorize} (OpenID CIBA Core 7, poll mode; FR-13): an AI agent asks for the user's approval of
 * one risky action, such as "Pay LKR 2,500 to City Pharmacy" with {@code payments:write}.
 *
 * <p>Checked in this order, so each refusal says exactly what is wrong:
 * <ol>
 *   <li>the client: authenticated, an agent that may act, with the CIBA grant;</li>
 *   <li>the fields: {@code scope}, {@code binding_message} ({@link BindingMessages}), {@code resource} (optional
 *       when the agent has one API), {@code login_hint} (the user's email);</li>
 *   <li>the user: an active account with a consent in force for this agent. An unknown email and a user who never
 *       allowed this agent get the same {@code unknown_user_id}, so an agent cannot find out who has an
 *       account;</li>
 *   <li>the scopes: all allowed for the agent, at least one that needs an approval, because it is risky or because a
 *       policy asks for one (the rest is for Token Exchange), and every not risky scope in the user's consent;</li>
 *   <li>at most {@code agentpass.ciba-max-pending} requests waiting per user.</li>
 * </ol>
 * The answer is a ticket ({@code auth_req_id}) the agent polls {@code /token} with. Every refusal after client
 * authentication is audited as {@code ciba.request_denied}; the typed email never is.
 */
@RestController
public class CibaController {

    static final String UNKNOWN_USER = "No user can be asked with this login_hint";

    private final ClientAuthenticator clientAuthenticator;
    private final AgentAccess agents;
    private final UserRepository users;
    private final AgentConsentService consents;
    private final CibaRequests requests;
    private final AuditService audit;
    private final CibaNotifier notifier;
    private final ResourceServers resources;
    private final PolicyApprovals approvals;

    public CibaController(ClientAuthenticator clientAuthenticator, AgentAccess agents, UserRepository users,
            AgentConsentService consents, CibaRequests requests, AuditService audit, CibaNotifier notifier,
            ResourceServers resources, PolicyApprovals approvals) {
        this.clientAuthenticator = clientAuthenticator;
        this.agents = agents;
        this.users = users;
        this.consents = consents;
        this.requests = requests;
        this.audit = audit;
        this.notifier = notifier;
        this.resources = resources;
        this.approvals = approvals;
    }

    @PostMapping(path = "/bc-authorize", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<?> authorize(@RequestBody(required = false) MultiValueMap<String, String> body,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletRequest request) {
        MultiValueMap<String, String> form = OAuthResponses.formOrEmpty(body);
        Optional<ResponseEntity<?>> malformed = OAuthResponses.malformed(request, form);
        if (malformed.isPresent()) {
            return malformed.get();
        }
        Client client;
        switch (clientAuthenticator.authenticate(authorization, form)) {
            case Failed failed -> {
                return OAuthResponses.clientError(failed);
            }
            case Authenticated authenticated -> client = authenticated.client();
        }
        Set<String> requested = ScopeDescriptions.split(form.getFirst("scope"));
        Attempt attempt = Attempt.by(client.getId(), requested, request.getRemoteAddr());

        // 1. The client
        Optional<Agent> found = agents.agentOf(client.getId());
        if (found.isEmpty()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "unauthorized_client", "not_an_agent",
                    "Only AI agents may ask for approvals");
        }
        Agent agent = found.get();
        attempt = attempt.forAgent(agent);
        if (!client.getGrantTypes().contains(GrantTypes.CIBA)) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "unauthorized_client", "no_ciba_grant",
                    "This client may not use CIBA");
        }
        if (!agents.mayAct(agent)) {
            return refuse(attempt, AuditResult.BLOCKED, HttpStatus.UNAUTHORIZED, "invalid_client",
                    "agent_not_active", "Client authentication failed");
        }

        // 2. The fields
        if (form.getFirst("id_token_hint") != null || form.getFirst("login_hint_token") != null) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_request", "unsupported_hint",
                    "Only login_hint (the user's email) is supported");
        }
        if (requested.isEmpty()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_request", "missing_field", "scope is required");
        }
        Optional<String> unknown = requested.stream()
                .filter(scope -> !ScopeDescriptions.supported().contains(scope)).findFirst();
        if (unknown.isPresent()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_scope", "unknown_scope", "Unknown scope");
        }
        // The one action this approval is for (RFC 9396), when the agent names it: the user then approves exactly
        // these values, and the token carries them, to be compared with what the API is about to do.
        ApprovalDetails details = null;
        String rawDetails = form.getFirst("authorization_details");
        if (rawDetails != null) {
            switch (ApprovalDetails.parse(rawDetails)) {
                case ApprovalDetails.Parsed.Invalid invalid -> {
                    return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_authorization_details",
                            "bad_authorization_details", invalid.problem());
                }
                case ApprovalDetails.Parsed.Valid valid -> details = valid.details();
            }
            if (!requested.contains(details.scope())) {
                return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_authorization_details",
                        details.type() + "_without_scope",
                        "A " + details.type() + " needs the " + details.scope() + " scope");
            }
        }
        String rawMessage = form.getFirst("binding_message");
        Optional<String> message;
        if (rawMessage == null || rawMessage.isBlank()) {
            if (details == null) {
                return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_request", "missing_field",
                        "binding_message is required: the exact text the user will approve");
            }
            message = Optional.of(details.bindingMessage());
        } else {
            message = BindingMessages.check(rawMessage);
        }
        if (message.isEmpty()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_binding_message", "bad_binding_message",
                    "binding_message may have at most " + BindingMessages.MAX_LENGTH
                            + " letters, digits, spaces and simple punctuation (. , : ; ! ? ' ( ) - / & % + # @)");
        }
        // Words that say something else than the details would let the user approve one thing and allow another.
        if (details != null && !message.get().equals(details.bindingMessage())) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_binding_message", "binding_message_mismatch",
                    "With authorization_details, binding_message must be exactly: " + details.bindingMessage());
        }
        String resource = form.getFirst("resource");
        if (resource == null || resource.isEmpty()) {
            if (agent.getAllowedResources().size() != 1) {
                return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_target", "missing_resource",
                        "resource is required: the API the token is for");
            }
            resource = agent.getAllowedResources().getFirst();
        } else if (!agent.allowsResource(resource)) {
            // The unknown resource is not written to the log: it is the caller's text.
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_target", "resource_not_allowed",
                    "This agent may not get tokens for that resource");
        }
        Optional<Api> api = resources.find(resource);
        if (api.isEmpty()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_target", "resource_not_registered",
                    "This API is not known to AgentPass");
        }
        attempt = attempt.forResource(resource);
        String loginHint = form.getFirst("login_hint");
        if (loginHint == null || loginHint.isBlank()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_request", "missing_field",
                    "login_hint (the user's email) is required");
        }

        // 3. The user: the same answer whether the account is missing or never allowed this agent
        Optional<User> user = users.findByEmailIgnoreCase(EmailAddress.normalize(loginHint))
                .filter(account -> !account.isDisabled());
        if (user.isEmpty()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "unknown_user_id", "unknown_user", UNKNOWN_USER);
        }
        UUID userId = user.get().getId();
        attempt = attempt.forUser(userId);
        Optional<Consent> consent = consents.active(userId, agent.getId());
        if (consent.isEmpty()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "unknown_user_id", "no_consent", UNKNOWN_USER);
        }

        // 4. The scopes: what CIBA is for
        Optional<String> notForAgent = ScopePolicy.firstMissing(requested, agent.getAllowedScopes());
        if (notForAgent.isPresent()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_scope", "not_allowed_for_agent",
                    "The agent may not have: " + notForAgent.get());
        }
        if (ApiScopes.limit(api.get(), requested) instanceof Refused refused) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, refused.error(), "not_accepted_by_api",
                    refused.description());
        }
        List<String> safe = requested.stream().filter(scope -> !agent.getRiskyScopes().contains(scope)).toList();
        if (safe.size() == requested.size() && !approvals.anyNeeded(agent, api.get(), requested)) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_scope", "no_risky_scope",
                    "CIBA is for risky actions; use Token Exchange for: " + String.join(" ", requested));
        }
        Optional<String> notConsented = ScopePolicy.firstMissing(safe, consent.get().getScopes());
        if (notConsented.isPresent()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_scope", "not_consented",
                    "Not allowed by the user's consent: " + notConsented.get());
        }

        // 5. The ticket (in the agent's order of allowed scopes, like every other token)
        List<String> scopes = agent.getAllowedScopes().stream().filter(requested::contains)
                .filter(api.get().scopes()::contains).toList();
        Optional<Created> created = requests.create(new NewRequest(agent.getClientId(), agent.getId(),
                agent.getAuthGeneration(), userId, consent.get().getId(), scopes, resource, message.get(), details));
        if (created.isEmpty()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_request", "too_many_pending",
                    "Too many approval requests are waiting for this user");
        }
        CibaRequest ticket = created.get().request();
        audit.record(AuditEvent.of(AuditEventType.CIBA_REQUESTED)
                .withUser(userId)
                .withAgent(agent.getId(), agent.getClientId())
                .withScopes(scopes)
                .withIp(attempt.ip())
                .withDetails(requestedDetails(ticket, resource)));
        notifier.requested();
        return OAuthResponses.ok(new BackchannelResponse(created.get().authReqId(), created.get().expiresIn(),
                created.get().interval()));
    }

    private ResponseEntity<?> refuse(Attempt attempt, HttpStatus status, String error, String reason,
            String description) {
        return refuse(attempt, AuditResult.DENIED, status, error, reason, description);
    }

    /** The details of {@code ciba.requested}: the exact message, and the order when the agent named the payment. */
    private static Map<String, Object> requestedDetails(CibaRequest ticket, String resource) {
        Map<String, Object> details = new HashMap<>();
        details.put("request_id", ticket.requestId());
        details.put("resource", resource);
        details.put("binding_message", ticket.bindingMessage());
        details.put("expires_at", ticket.expiresAt().toString());
        if (ticket.details() instanceof PaymentDetails payment) {
            details.put("order_id", payment.orderId());
        }
        return details;
    }

    private ResponseEntity<?> refuse(Attempt attempt, AuditResult result, HttpStatus status, String error,
            String reason, String description) {
        audit.record(attempt.refused(AuditEventType.CIBA_REQUEST_DENIED, result, error, reason));
        return error(status, error, description);
    }

    /** CIBA Core 7.3. The {@code auth_req_id} is shown here once and stored only as a hash. */
    record BackchannelResponse(
            @JsonProperty("auth_req_id") String authReqId,
            @JsonProperty("expires_in") long expiresIn,
            @JsonProperty("interval") long interval) {

        @Override
        public String toString() {
            return "BackchannelResponse[expiresIn=" + expiresIn + "]";
        }
    }
}
