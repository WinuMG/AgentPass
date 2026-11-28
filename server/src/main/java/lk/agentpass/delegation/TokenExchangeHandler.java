package lk.agentpass.delegation;

import static lk.agentpass.oauth.OAuthResponses.error;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditService;
import lk.agentpass.audit.AuditType;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.consents.AgentConsentService;
import lk.agentpass.consents.Consent;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import lk.agentpass.oauth.AccessTokenVerifier;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.OAuthResponses;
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
 *   <li>the golden rule: consent ∩ agent's scopes ∩ asked, never a risky scope ({@code invalid_scope}).</li>
 * </ol>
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

    public TokenExchangeHandler(AccessTokenVerifier verifier, AgentAccess agents, AgentConsentService consents,
            UserRepository users, TokenService tokens, AuditService audit, Clock clock) {
        this.verifier = verifier;
        this.agents = agents;
        this.consents = consents;
        this.users = users;
        this.tokens = tokens;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * @param client the authenticated client ({@code /token} already checked it may use this grant)
     * @param ip     the caller's address, for the audit log
     */
    @Transactional
    public ResponseEntity<?> exchange(Client client, MultiValueMap<String, String> form, String ip) {
        // 1. The client
        Optional<Agent> found = agents.agentOf(client.getId());
        if (found.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "unauthorized_client", "Only AI agents may exchange tokens");
        }
        Agent agent = found.get();
        if (!agents.mayAct(agent)) {
            return error(HttpStatus.UNAUTHORIZED, "invalid_client", "Client authentication failed");
        }

        // 2. The fields
        String subjectToken = form.getFirst("subject_token");
        String actorToken = form.getFirst("actor_token");
        String resource = form.getFirst("resource");
        for (String name : List.of("subject_token", "subject_token_type", "actor_token", "actor_token_type",
                "resource")) {
            String value = form.getFirst(name);
            if (value == null || value.isEmpty()) {
                return error(HttpStatus.BAD_REQUEST, "invalid_request", name + " is required");
            }
        }
        for (String name : List.of("subject_token_type", "actor_token_type", "requested_token_type")) {
            String value = form.getFirst(name);
            if (value != null && !ACCESS_TOKEN_TYPE.equals(value)) {
                return error(HttpStatus.BAD_REQUEST, "invalid_request",
                        "Unsupported token type in " + name + "; only " + ACCESS_TOKEN_TYPE);
            }
        }

        // 3. The API the new token is for
        if (form.getFirst("audience") != null) {
            return error(HttpStatus.BAD_REQUEST, "invalid_target", "Use resource; audience is not supported");
        }
        if (!agent.allowsResource(resource)) {
            return error(HttpStatus.BAD_REQUEST, "invalid_target", "This agent may not get tokens for that resource");
        }

        // 4. The actor: this agent's own token, never another agent's, never a delegated one
        if (!(verifier.verify(actorToken) instanceof Verified actorVerified)) {
            return invalidGrant("The actor token is not valid");
        }
        VerifiedAccessToken actor = actorVerified.token();
        if (actor.isDelegated() || !actor.isMachine() || !actor.clientId().equals(agent.getClientId())) {
            return invalidGrant("The actor token must be this agent's own token");
        }

        // 5. The subject: a person's token that this agent got when the person logged in to it
        if (!(verifier.verify(subjectToken) instanceof Verified subjectVerified)) {
            return invalidGrant("The subject token is not valid");
        }
        VerifiedAccessToken subject = subjectVerified.token();
        if (subject.isDelegated()) {
            return invalidGrant("A delegated token cannot be exchanged again");
        }
        Optional<UUID> userId = personOf(subject);
        if (userId.isEmpty() || !users.existsByIdAndDisabledFalse(userId.get())) {
            return invalidGrant("The subject token must belong to a person");
        }
        if (!subject.clientId().equals(agent.getClientId())) {
            return invalidGrant("The subject token was not given to this agent");
        }

        // 6. The person's consent
        Optional<Consent> consent = consents.active(userId.get(), agent.getId());
        if (consent.isEmpty()) {
            return invalidGrant("No consent: the user has not allowed this agent, or the permission has ended");
        }

        // 7. The golden rule
        Set<String> requested = scopes(form.getFirst("scope"));
        Optional<String> risky = ScopePolicy.riskyAsked(requested, agent.getRiskyScopes());
        if (risky.isPresent()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_scope", "use CIBA for " + risky.get());
        }
        List<String> granted = List.copyOf(ScopePolicy.intersect(consent.get().getScopes(),
                agent.getAllowedScopes(), requested));
        if (granted.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_scope",
                    "None of the requested scopes is allowed by both the user and the admin");
        }

        // 8. The new token: never longer than the consent, the agent, or the user's own token
        Instant notAfter = earliest(consent.get().getExpiresAt(), agent.getExpiresAt(), subject.expiresAt());
        if (!tokens.isStillValid(notAfter)) {
            return invalidGrant("The permission has just ended");
        }
        AccessToken token = tokens.issueDelegatedToken(userId.get(), agent.getClientId(), resource, granted,
                consent.get().getId(), null, notAfter);
        audit.record(AuditEvent.of(AuditType.TOKEN_EXCHANGED)
                .withUser(userId.get())
                .withAgent(agent.getId(), agent.getClientId())
                .withScopes(granted)
                .withIp(ip)
                .withDetails(Map.of("consent_id", consent.get().getId().toString(), "resource", resource,
                        "expires_at", clock.instant().plusSeconds(token.expiresIn()).toString())));
        return OAuthResponses.ok(new ExchangeResponse(token.value(), ACCESS_TOKEN_TYPE, "Bearer",
                token.expiresIn(), token.scope()));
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
