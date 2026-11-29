package lk.agentpass.delegation;

import static lk.agentpass.oauth.OAuthResponses.error;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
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
import lk.agentpass.authn.UserRepository;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.config.ResourceServers.Api;
import lk.agentpass.consents.AgentConsentService;
import lk.agentpass.consents.Consent;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import lk.agentpass.oauth.AccessTokenVerifier;
import lk.agentpass.oauth.ApiScopes;
import lk.agentpass.oauth.ApiScopes.Result.Refused;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.OAuthResponses;
import lk.agentpass.oauth.ScopeDescriptions;
import lk.agentpass.oauth.TokenService;
import lk.agentpass.oauth.TokenService.AccessToken;
import lk.agentpass.oauth.VerifiedAccessToken;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.MultiValueMap;

/**
 * Token Exchange (RFC 8693, FR-12): an AI agent swaps the user's token (the subject: for whom) and its own token
 * (the actor: who acts) for a small, short-lived token that acts for the user at one API.
 *
 * <p>Checked in this order, so each refusal says exactly what is wrong:
 * <ol>
 *   <li>the client is an agent that may act ({@code unauthorized_client} / {@code invalid_client});</li>
 *   <li>every field is there and the token types are access tokens ({@code invalid_request});</li>
 *   <li>the resource is one of the agent's APIs ({@code invalid_target});</li>
 *   <li>the actor token is this agent's own token ({@code invalid_grant});</li>
 *   <li>the subject token is a person's token given to this agent ({@code invalid_grant});</li>
 *   <li>the person's consent is in force ({@code invalid_grant});</li>
 *   <li>the golden rule: consent ∩ agent's scopes ∩ asked, never a risky scope, and asking for a scope the user
 *       or the admin did not allow is refused, not trimmed ({@code invalid_scope}).</li>
 * </ol>
 * Every refusal is written to the audit log as {@code token.exchange_denied}.
 */
@Component
public class TokenExchangeHandler {

    public static final String ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";

    private final AccessTokenVerifier verifier;
    private final AgentAccess agents;
    private final AgentConsentService consents;
    private final UserRepository users;
    private final TokenService tokens;
    private final AuditService audit;
    private final Clock clock;
    private final ResourceServers resources;

    public TokenExchangeHandler(AccessTokenVerifier verifier, AgentAccess agents, AgentConsentService consents,
            UserRepository users, TokenService tokens, AuditService audit, Clock clock, ResourceServers resources) {
        this.verifier = verifier;
        this.agents = agents;
        this.consents = consents;
        this.users = users;
        this.tokens = tokens;
        this.audit = audit;
        this.clock = clock;
        this.resources = resources;
    }

    /**
     * @param client the authenticated client ({@code /token} already checked it may use this grant)
     * @param ip     the caller's address, for the audit log
     */
    @Transactional
    public ResponseEntity<?> exchange(Client client, MultiValueMap<String, String> form, String ip) {
        Set<String> requested = scopes(form.getFirst("scope"));

        // 1. The client
        Optional<Agent> found = agents.agentOf(client.getId());
        if (found.isEmpty()) {
            return refuse(new Attempt(null, client.getId(), null, requested, null, ip), AuditResult.DENIED,
                    HttpStatus.BAD_REQUEST, "unauthorized_client", "not_an_agent",
                    "Only AI agents may exchange tokens");
        }
        Agent agent = found.get();
        Attempt attempt = new Attempt(agent, agent.getClientId(), null, requested, null, ip);
        if (!agents.mayAct(agent)) {
            return refuse(attempt, AuditResult.BLOCKED, HttpStatus.UNAUTHORIZED, "invalid_client",
                    "agent_not_active", "Client authentication failed");
        }

        // 2. The fields
        String subjectToken = form.getFirst("subject_token");
        String actorToken = form.getFirst("actor_token");
        String resource = form.getFirst("resource");
        for (String name : List.of("subject_token", "subject_token_type", "actor_token", "actor_token_type",
                "resource")) {
            String value = form.getFirst(name);
            if (value == null || value.isEmpty()) {
                return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_request", "missing_field",
                        name + " is required");
            }
        }
        for (String name : List.of("subject_token_type", "actor_token_type", "requested_token_type")) {
            String value = form.getFirst(name);
            if (value != null && !ACCESS_TOKEN_TYPE.equals(value)) {
                return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_request", "unsupported_token_type",
                        "Unsupported token type in " + name + "; only " + ACCESS_TOKEN_TYPE);
            }
        }

        // 3. The API the new token is for
        if (form.getFirst("audience") != null) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_target", "audience_not_supported",
                    "Use resource; audience is not supported");
        }
        if (!agent.allowsResource(resource)) {
            // The unknown resource is not written to the log: it is the caller's text.
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_target", "resource_not_allowed",
                    "This agent may not get tokens for that resource");
        }
        Optional<Api> api = resources.find(resource);
        if (api.isEmpty()) {
            // Registered for the agent before agentpass.resources listed its APIs, or since removed from it.
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_target", "resource_not_registered",
                    "This API is not known to AgentPass");
        }
        attempt = attempt.forResource(resource);

        // 4. The actor: this agent's own token, never another agent's, never a delegated one
        if (!(verifier.verify(actorToken) instanceof Verified actorVerified)) {
            return refuse(attempt, "invalid_grant", "bad_actor_token", "The actor token is not valid");
        }
        VerifiedAccessToken actor = actorVerified.token();
        if (actor.isDelegated() || !actor.isMachine() || !actor.clientId().equals(agent.getClientId())) {
            return refuse(attempt, "invalid_grant", "actor_not_this_agent",
                    "The actor token must be this agent's own token");
        }

        // 5. The subject: a person's token that this agent got when the person logged in to it
        if (!(verifier.verify(subjectToken) instanceof Verified subjectVerified)) {
            return refuse(attempt, "invalid_grant", "bad_subject_token", "The subject token is not valid");
        }
        VerifiedAccessToken subject = subjectVerified.token();
        if (subject.isDelegated()) {
            return refuse(attempt, "invalid_grant", "subject_delegated",
                    "A delegated token cannot be exchanged again");
        }
        Optional<UUID> userId = personOf(subject);
        if (userId.isEmpty() || !users.existsByIdAndDisabledFalse(userId.get())) {
            return refuse(attempt, "invalid_grant", "subject_not_a_person",
                    "The subject token must belong to a person");
        }
        attempt = attempt.forUser(userId.get());
        if (!subject.clientId().equals(agent.getClientId())) {
            return refuse(attempt, "invalid_grant", "subject_not_for_agent",
                    "The subject token was not given to this agent");
        }

        // 6. The person's consent
        Optional<Consent> consent = consents.active(userId.get(), agent.getId());
        if (consent.isEmpty()) {
            return refuse(attempt, "invalid_grant", "no_consent",
                    "No consent: the user has not allowed this agent, or the permission has ended");
        }

        // 7. The golden rule: only what the user AND the admin allow; asking for more is refused, not trimmed
        Optional<String> risky = ScopePolicy.riskyAsked(requested, agent.getRiskyScopes());
        if (risky.isPresent()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_scope", "risky_scope",
                    "use CIBA for " + risky.get());
        }
        Optional<String> notConsented = ScopePolicy.firstMissing(requested, consent.get().getScopes());
        if (notConsented.isPresent()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_scope", "not_consented",
                    "Not allowed by the user's consent: " + notConsented.get());
        }
        Optional<String> notForAgent = ScopePolicy.firstMissing(requested, agent.getAllowedScopes());
        if (notForAgent.isPresent()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_scope", "not_allowed_for_agent",
                    "The agent may not have: " + notForAgent.get());
        }
        if (!requested.isEmpty() && ApiScopes.limit(api.get(), requested) instanceof Refused refused) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, refused.error(), "not_accepted_by_api",
                    refused.description());
        }
        // Only what the API accepts: the login scopes (openid, profile, email) never go into a token for an API.
        List<String> granted = ScopePolicy.intersect(consent.get().getScopes(), agent.getAllowedScopes(), requested)
                .stream().filter(api.get().scopes()::contains).toList();
        if (granted.isEmpty()) {
            return refuse(attempt, HttpStatus.BAD_REQUEST, "invalid_scope", "no_scope_left",
                    "Nothing the user allowed is still allowed for this agent");
        }

        // 8. The new token: never longer than the consent, the agent, or the user's own token
        Instant notAfter = earliest(consent.get().getExpiresAt(), agent.getExpiresAt(), subject.expiresAt());
        if (!tokens.isStillValid(notAfter)) {
            return refuse(attempt, "invalid_grant", "permission_ended", "The permission has just ended");
        }
        AccessToken token = tokens.issueDelegatedToken(userId.get(), agent.getClientId(), resource, granted,
                consent.get().getId(), null, notAfter);
        audit.record(AuditEvent.of(AuditEventType.TOKEN_EXCHANGED)
                .withUser(userId.get())
                .withAgent(agent.getId(), agent.getClientId())
                .withScopes(granted)
                .withIp(ip)
                .withDetails(Map.of("consent_id", consent.get().getId().toString(), "resource", resource,
                        "expires_at", clock.instant().plusSeconds(token.expiresIn()).toString())));
        return OAuthResponses.ok(new ExchangeResponse(token.value(), ACCESS_TOKEN_TYPE, "Bearer",
                token.expiresIn(), token.scope()));
    }

    /** An {@code invalid_grant}-style refusal (400, result denied). */
    private ResponseEntity<?> refuse(Attempt attempt, String error, String reason, String description) {
        return refuse(attempt, AuditResult.DENIED, HttpStatus.BAD_REQUEST, error, reason, description);
    }

    private ResponseEntity<?> refuse(Attempt attempt, HttpStatus status, String error, String reason,
            String description) {
        return refuse(attempt, AuditResult.DENIED, status, error, reason, description);
    }

    /**
     * Writes {@code token.exchange_denied} (in a transaction of its own, see {@link AuditService}) and answers the
     * OAuth error. Only fixed words, known scope names and an allowed resource go to the log, never the tokens.
     */
    private ResponseEntity<?> refuse(Attempt attempt, AuditResult result, HttpStatus status, String error,
            String reason, String description) {
        Map<String, Object> details = new HashMap<>();
        details.put("error", error);
        details.put("reason", reason);
        if (attempt.resource() != null) {
            details.put("resource", attempt.resource());
        }
        audit.record(AuditEvent.of(AuditEventType.TOKEN_EXCHANGE_DENIED)
                .withResult(result)
                .withUser(attempt.userId())
                .withAgent(attempt.agent() == null ? null : attempt.agent().getId(), attempt.clientId())
                .withScopes(attempt.requested().stream().filter(ScopeDescriptions.supported()::contains).toList())
                .withIp(attempt.ip())
                .withDetails(details));
        return error(status, error, description);
    }

    /** What is known about the request so far, for the audit row of a refusal. */
    private record Attempt(Agent agent, String clientId, UUID userId, Set<String> requested, String resource,
            String ip) {

        Attempt forUser(UUID user) {
            return new Attempt(agent, clientId, user, requested, resource, ip);
        }

        Attempt forResource(String api) {
            return new Attempt(agent, clientId, userId, requested, api, ip);
        }
    }

    private static Optional<UUID> personOf(VerifiedAccessToken token) {
        if (token.isMachine()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(token.subject()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static Set<String> scopes(String scope) {
        Set<String> scopes = new LinkedHashSet<>();
        if (scope != null) {
            Arrays.stream(scope.split(" ")).filter(part -> !part.isEmpty()).forEach(scopes::add);
        }
        return scopes;
    }

    private static Instant earliest(Instant first, Instant... others) {
        Instant earliest = first;
        for (Instant other : others) {
            if (other.isBefore(earliest)) {
                earliest = other;
            }
        }
        return earliest;
    }

    private static ResponseEntity<?> invalidGrant(String description) {
        return error(HttpStatus.BAD_REQUEST, "invalid_grant", description);
    }

    /** RFC 8693, Section 2.2.1. No refresh token: the agent exchanges again while the consent lasts. */
    record ExchangeResponse(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("issued_token_type") String issuedTokenType,
            @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") long expiresIn,
            @JsonProperty("scope") String scope) {

        @Override
        public String toString() {
            return "ExchangeResponse[" + scope + "]";
        }
    }
}
