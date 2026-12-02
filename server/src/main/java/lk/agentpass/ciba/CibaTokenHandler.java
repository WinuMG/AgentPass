package lk.agentpass.ciba;

import static lk.agentpass.oauth.OAuthResponses.error;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.ciba.CibaRequests.Poll;
import lk.agentpass.consents.AgentConsentService;
import lk.agentpass.consents.Consent;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.GrantTypes;
import lk.agentpass.oauth.OAuthResponses;
import lk.agentpass.oauth.TokenService;
import lk.agentpass.oauth.TokenService.AccessToken;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;

/**
 * The CIBA grant at {@code /token} (CIBA Core 10–11, poll mode): the agent asks "approved yet?" with its
 * {@code auth_req_id}.
 *
 * <ul>
 *   <li>still waiting: {@code authorization_pending}; asked again too soon: {@code slow_down} (and the interval
 *       grows by 5 seconds);</li>
 *   <li>denied: {@code access_denied}, once (the ticket is gone);</li>
 *   <li>unknown, expired or already collected: {@code expired_token}; another client's ticket:
 *       {@code invalid_grant};</li>
 *   <li>approved: a token for that one action, collected once. {@code sub} = the user, {@code act} = the agent,
 *       {@code aud} = the API, {@code cid} = the consent (revoking it stops the token at once), the approved scopes,
 *       for {@code agentpass.ciba-token-ttl} (5 minutes) and never past the consent or the agent, and
 *       {@code "single_use": true}: {@code /introspect} calls it active once only. No refresh token, no ID
 *       token.</li>
 * </ul>
 * Before issuing, the agent, the account and the very consent the request stood on are checked again; if any has
 * ended since the approval, the answer is {@code access_denied}.
 */
@Component
public class CibaTokenHandler {

    private final CibaRequests requests;
    private final AgentAccess agents;
    private final UserRepository users;
    private final AgentConsentService consents;
    private final TokenService tokens;
    private final AuditService audit;
    private final Duration tokenTtl;

    public CibaTokenHandler(CibaRequests requests, AgentAccess agents, UserRepository users,
            AgentConsentService consents, TokenService tokens, AuditService audit,
            @Value("${agentpass.ciba-token-ttl:5m}") Duration tokenTtl) {
        this.requests = requests;
        this.agents = agents;
        this.users = users;
        this.consents = consents;
        this.tokens = tokens;
        this.audit = audit;
        this.tokenTtl = tokenTtl;
    }

    /**
     * @param client the authenticated client ({@code /token} already checked it may use this grant)
     */
    public ResponseEntity<?> poll(Client client, MultiValueMap<String, String> form) {
        String authReqId = form.getFirst("auth_req_id");
        if (authReqId == null || authReqId.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "auth_req_id is required");
        }
        return switch (requests.poll(authReqId, client.getId())) {
            case Poll.Expired expired -> error(HttpStatus.BAD_REQUEST, "expired_token",
                    "The auth_req_id is unknown, has expired, or was already used");
            case Poll.OtherClient other -> error(HttpStatus.BAD_REQUEST, "invalid_grant",
                    "The auth_req_id was issued to another client");
            case Poll.Pending pending -> error(HttpStatus.BAD_REQUEST, "authorization_pending",
                    "The user has not decided yet");
            case Poll.SlowDown slowDown -> error(HttpStatus.BAD_REQUEST, "slow_down",
                    "Polling too often: wait 5 seconds longer between requests");
            case Poll.Denied denied -> error(HttpStatus.BAD_REQUEST, "access_denied", "The user denied the request");
            case Poll.Approved approved -> issue(client, approved.request());
        };
    }

    private ResponseEntity<?> issue(Client client, CibaRequest request) {
        Optional<Agent> agent = agents.agentOf(client.getId())
                .filter(found -> found.getId().equals(request.agentId()) && agents.mayAct(found));
        Optional<Consent> consent = consents.active(request.userId(), request.agentId())
                .filter(found -> found.getId().equals(request.consentId()));
        if (agent.isEmpty() || consent.isEmpty() || !users.existsByIdAndDisabledFalse(request.userId())) {
            return ended();
        }
        Instant notAfter = earlier(consent.get().getExpiresAt(), agent.get().getExpiresAt());
        if (!tokens.isStillValid(notAfter)) {
            return ended();
        }
        AccessToken token = tokens.issueSingleUseToken(request.userId(), request.clientId(), request.resource(),
                request.scopes(), request.consentId(), notAfter, tokenTtl,
                request.payment() == null ? null : request.payment().asClaim());
        audit.record(AuditEvent.of(AuditEventType.TOKEN_ISSUED)
                .withUser(request.userId())
                .withAgent(request.agentId(), request.clientId())
                .withScopes(request.scopes())
                .withDetails(Map.of("grant_type", GrantTypes.CIBA, "request_id", request.requestId())));
        return OAuthResponses.ok(new CibaTokenResponse(token.value(), "Bearer", token.expiresIn(), token.scope()));
    }

    private static ResponseEntity<?> ended() {
        return error(HttpStatus.BAD_REQUEST, "access_denied", "The permission behind this request has ended");
    }

    private static Instant earlier(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }

    /** CIBA Core 11.1 without {@code id_token} and {@code refresh_token}: one action, one short token. */
    record CibaTokenResponse(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") long expiresIn,
            @JsonProperty("scope") String scope) {

        @Override
        public String toString() {
            return "CibaTokenResponse[expiresIn=" + expiresIn + ", scope=" + scope + "]";
        }
    }
}
