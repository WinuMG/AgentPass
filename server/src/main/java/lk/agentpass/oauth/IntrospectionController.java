package lk.agentpass.oauth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.authn.AccountStatus;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import lk.agentpass.oauth.ClientAuthentication.Authenticated;
import lk.agentpass.oauth.ClientAuthentication.Failed;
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
 * {@code POST /introspect} (RFC 7662): an API asks "is this access token still good right now, and what is in it?".
 * Unlike checking the signature locally, this also sees tokens cancelled through {@code /revoke}.
 *
 * <p>Only the {@link TrustedApis} may ask, with their client secret: the answer reveals who a token belongs to.
 * Everything that is not a live access token gets {@code {"active": false}}, with no further detail.
 *
 * <p>A single-use token (CIBA, {@code "single_use": true}) is active for its first introspection only: the API that
 * asks first may do the one approved action, and every later answer is inactive ({@link UsedTokens}).
 */
@RestController
public class IntrospectionController {

    static final Map<String, Object> INACTIVE = Map.of("active", false);

    private final ClientAuthenticator clientAuthenticator;
    private final AccessTokenVerifier verifier;
    private final TrustedApis trustedApis;
    private final String issuer;
    private final AccountStatus accounts;
    private final AgentAccess agents;
    private final UsedTokens usedTokens;

    public IntrospectionController(ClientAuthenticator clientAuthenticator, AccessTokenVerifier verifier,
            TrustedApis trustedApis, AgentPassProperties properties, AccountStatus accounts, AgentAccess agents,
            UsedTokens usedTokens) {
        this.clientAuthenticator = clientAuthenticator;
        this.verifier = verifier;
        this.accounts = accounts;
        this.agents = agents;
        this.usedTokens = usedTokens;
        this.trustedApis = trustedApis;
        this.issuer = properties.issuer();
    }

    @PostMapping(path = "/introspect", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<?> introspect(@RequestBody(required = false) MultiValueMap<String, String> body,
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
        if (!trustedApis.isTrusted(client)) {
            return OAuthResponses.error(HttpStatus.FORBIDDEN, "unauthorized_client",
                    "This client may not introspect tokens");
        }
        String token = form.getFirst("token");
        if (token == null || token.isEmpty()) {
            return OAuthResponses.error(HttpStatus.BAD_REQUEST, "invalid_request", "token is required");
        }
        if (!(verifier.verify(token) instanceof Verified verified) || !ownerIsActive(verified.token())
                || agents.isBlocked(verified.token().clientId())) {
            return OAuthResponses.ok(INACTIVE);
        }
        VerifiedAccessToken accessToken = verified.token();
        // Last, when everything else says active: a single-use token is used up by this answer. Only by the API it is
        // for, so another API that sees the token can neither act on it nor spoil it.
        if (accessToken.singleUse() && (!trustedApis.mayUseUp(client, accessToken)
                || !usedTokens.useOnce(accessToken.jti(), accessToken.expiresAt()))) {
            return OAuthResponses.ok(INACTIVE);
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("active", true);
        answer.put("token_type", "Bearer");
        answer.put("scope", String.join(" ", accessToken.scopes()));
        answer.put("client_id", accessToken.clientId());
        answer.put("sub", accessToken.subject());
        answer.put("aud", accessToken.audience().size() == 1 ? accessToken.audience().getFirst()
                : accessToken.audience());
        answer.put("iss", issuer);
        answer.put("iat", accessToken.issuedAt().getEpochSecond());
        answer.put("exp", accessToken.expiresAt().getEpochSecond());
        answer.put("jti", accessToken.jti());
        if (accessToken.isDelegated()) {
            // RFC 8693, Section 4.4: who is acting for the subject.
            answer.put("act", Map.of("sub", accessToken.actor()));
        }
        if (accessToken.singleUse()) {
            answer.put("single_use", true);
        }
        if (accessToken.authorizationDetails() != null) {
            // RFC 9396, Section 9.2: what exactly was approved, for the API to compare with what it is asked to do.
            answer.put(TokenService.AUTHORIZATION_DETAILS, accessToken.authorizationDetails());
        }
        return OAuthResponses.ok(answer);
    }

    /**
     * A token of a suspended, revoked or expired agent is never active (checked above). A user's token stops being
     * active when the account is disabled or deleted. A machine token (client
     * credentials: {@code sub} is the client itself) has no user to look up.
     */
    private boolean ownerIsActive(VerifiedAccessToken token) {
        if (token.subject().equals(token.clientId())) {
            return true;
        }
        try {
            return accounts.isActive(UUID.fromString(token.subject()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
