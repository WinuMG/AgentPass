package lk.agentpass.oauth;

import static lk.agentpass.oauth.OAuthResponses.error;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.ciba.CibaTokenHandler;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.config.ResourceServers.Api;
import lk.agentpass.delegation.TokenExchangeHandler;
import lk.agentpass.oauth.ClientAuthentication.Authenticated;
import lk.agentpass.oauth.ClientAuthentication.Failed;
import lk.agentpass.oauth.RefreshResult.Reason;
import lk.agentpass.oauth.RefreshResult.Rejected;
import lk.agentpass.oauth.RefreshResult.Rotated;
import lk.agentpass.oauth.RefreshTokenService.IssuedRefreshToken;
import lk.agentpass.oauth.TokenService.AccessToken;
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
 * {@code POST /token} (RFC 6749, Section 3.2) with five grants:
 * <ul>
 *   <li>{@code authorization_code} (+ PKCE): the app swaps a one-time code for tokens;</li>
 *   <li>{@code refresh_token}: the app swaps its refresh token for new tokens (FR-05);</li>
 *   <li>{@code client_credentials}: a program gets a token for itself, no person involved (FR-06);</li>
 *   <li>Token Exchange (RFC 8693): an AI agent gets a token to act for a user ({@link TokenExchangeHandler});</li>
 *   <li>CIBA: an AI agent collects the token for one risky action the user approved ({@link CibaTokenHandler}).</li>
 * </ul>
 * The client is always checked first, then whether it may use the grant, then the grant itself. Answers follow
 * {@link OAuthResponses}.
 *
 * <p>A token can be for one API ({@code resource}, RFC 8707, one of {@code agentpass.resources}): its {@code aud} is
 * then that API and it holds only scopes the API accepts ({@link ApiScopes}). A code or refresh token bound to an API
 * gives tokens for that API only; asking for another one is {@code invalid_target}.
 */
@RestController
public class TokenController {

    static final String INVALID_CODE = "The code is invalid, expired, already used, or was issued for another"
            + " client, redirect_uri or code_verifier";
    /** One text for every refresh failure: a thief must not learn why a stolen token did not work. */
    static final String INVALID_REFRESH_TOKEN = "The refresh token is invalid, expired, revoked or already used";

    /** RFC 7636, Section 4.1. */
    private static final Pattern CODE_VERIFIER = Pattern.compile("[A-Za-z0-9._~-]{43,128}");

    private final ClientAuthenticator clientAuthenticator;
    private final AuditService audit;
    private final AuthorizationCodeStore codes;
    private final AuthorizationCodeReuse codeReuse;
    private final TokenService tokens;
    private final RefreshTokenService refreshTokens;
    private final UserRepository users;
    private final AgentAccess agents;
    private final TokenExchangeHandler tokenExchange;
    private final CibaTokenHandler ciba;
    private final ResourceServers resources;

    public TokenController(ClientAuthenticator clientAuthenticator, AuthorizationCodeStore codes,
            AuthorizationCodeReuse codeReuse, TokenService tokens, RefreshTokenService refreshTokens,
            UserRepository users, AgentAccess agents, TokenExchangeHandler tokenExchange, CibaTokenHandler ciba,
            ResourceServers resources, AuditService audit) {
        this.clientAuthenticator = clientAuthenticator;
        this.codes = codes;
        this.codeReuse = codeReuse;
        this.tokens = tokens;
        this.refreshTokens = refreshTokens;
        this.users = users;
        this.agents = agents;
        this.tokenExchange = tokenExchange;
        this.ciba = ciba;
        this.resources = resources;
        this.audit = audit;
    }

    @PostMapping(path = "/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<?> token(@RequestBody(required = false) MultiValueMap<String, String> body,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletRequest request) {
        MultiValueMap<String, String> form = OAuthResponses.formOrEmpty(body);
        Optional<ResponseEntity<?>> malformed = OAuthResponses.malformed(request, form);
        if (malformed.isPresent()) {
            return malformed.get();
        }
        String grantType = form.getFirst("grant_type");
        if (grantType == null || grantType.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "grant_type is missing");
        }

        Client client;
        switch (clientAuthenticator.authenticate(authorization, form)) {
            case Failed failed -> {
                return OAuthResponses.clientError(failed);
            }
            case Authenticated authenticated -> client = authenticated.client();
        }
        if (!GrantTypes.SUPPORTED.contains(grantType)) {
            return error(HttpStatus.BAD_REQUEST, "unsupported_grant_type",
                    "Supported grant types: " + String.join(", ", GrantTypes.SUPPORTED));
        }
        if (!client.getGrantTypes().contains(grantType)) {
            return error(HttpStatus.BAD_REQUEST, "unauthorized_client", "This client may not use this grant type");
        }
        // Agents never hold refresh tokens (they ask again while the consent lasts). Their clients never list the
        // grant; this holds even if one somehow did.
        if (GrantTypes.REFRESH_TOKEN.equals(grantType) && agents.agentOf(client.getId()).isPresent()) {
            return error(HttpStatus.BAD_REQUEST, "unauthorized_client", "AI agents do not use refresh tokens");
        }
        return switch (grantType) {
            case GrantTypes.AUTHORIZATION_CODE -> authorizationCodeGrant(client, form);
            case GrantTypes.REFRESH_TOKEN -> refreshTokenGrant(client, form);
            case GrantTypes.CLIENT_CREDENTIALS -> clientCredentialsGrant(client, form);
            case GrantTypes.TOKEN_EXCHANGE -> tokenExchange.exchange(client, form, request.getRemoteAddr());
            case GrantTypes.CIBA -> ciba.poll(client, form);
            default -> throw new IllegalStateException("unreachable: " + grantType);
        };
    }

    private ResponseEntity<?> authorizationCodeGrant(Client client, MultiValueMap<String, String> form) {
        String code = form.getFirst("code");
        String redirectUri = form.getFirst("redirect_uri");
        String codeVerifier = form.getFirst("code_verifier");
        if (code == null || code.isEmpty() || redirectUri == null) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "code and redirect_uri are required");
        }
        if (codeVerifier != null && !CODE_VERIFIER.matcher(codeVerifier).matches()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "code_verifier is malformed");
        }

        // Read and delete in one step: whatever happens next, this code can never be tried again.
        Optional<AuthorizationCode> saved = codes.consume(code);
        if (saved.isEmpty()) {
            // Used before? Then two parties hold it: revoke what it produced (RFC 6749, Section 4.1.2).
            codes.reuse(code).ifPresent(codeReuse::detected);
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_CODE);
        }
        if (!saved.get().clientId().equals(client.getId())
                || !saved.get().redirectUri().equals(redirectUri)
                || !proofMatches(saved.get(), client, codeVerifier)) {
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_CODE);
        }
        AuthorizationCode grant = saved.get();
        // RFC 8707: the token can only be for the API the user allowed (or, if the app named none, for the app).
        String askedResource = form.getFirst("resource");
        if (askedResource != null && !askedResource.isEmpty() && (grant.resource() == null
                || !resources.find(askedResource).map(Api::uri).orElse("").equals(grant.resource()))) {
            return error(HttpStatus.BAD_REQUEST, "invalid_target", "resource must be the API the user allowed");
        }
        List<String> accessScopes = grant.scopes();
        if (grant.resource() != null) {
            Optional<Api> api = resources.find(grant.resource());
            if (api.isEmpty()) {
                return error(HttpStatus.BAD_REQUEST, "invalid_target", "This API is no longer known");
            }
            switch (ApiScopes.limit(api.get(), grant.scopes())) {
                case ApiScopes.Result.Refused refused -> {
                    return error(HttpStatus.BAD_REQUEST, refused.error(), refused.description());
                }
                case ApiScopes.Result.Granted granted -> accessScopes = granted.scopes();
            }
        }
        // An agent code is good only while the user's consent lasts (its end is stored with the code).
        if (!tokens.isStillValid(grant.notAfter())) {
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_CODE);
        }

        // The user may have been deleted or disabled in the seconds since the code was issued.
        Optional<User> user = users.findById(grant.userId()).filter(found -> !found.isDisabled());
        if (user.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_CODE);
        }

        Optional<Agent> agent = agents.agentOf(client.getId());
        if (agent.isPresent() && !agents.mayAct(agent.get())) {
            // Suspended since the client logged in a moment ago.
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_CODE);
        }

        AccessToken token = tokens.issueAccessToken(grant, accessScopes, agent.orElse(null));
        String idToken = grant.scopes().contains(ScopeDescriptions.OPENID)
                ? tokens.issueIdToken(grant, user.get(), token.value())
                : null;
        String refreshToken = null;
        UUID familyId = null;
        if (client.getGrantTypes().contains(GrantTypes.REFRESH_TOKEN) && agent.isEmpty()) {
            IssuedRefreshToken issued = refreshTokens.issue(grant.userId(), client.getId(), grant.scopes(),
                    grant.authTime(), grant.resource(), token.jti(), token.expiresAt());
            refreshToken = issued.token();
            familyId = issued.row().getFamilyId();
        }
        // Remembered for a later reuse; if the code came back while this request ran, these tokens never leave.
        if (!codes.recordIssued(code, familyId, token.jti(), token.expiresAt())) {
            codeReuse.revokeJustIssued(familyId, token);
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_CODE);
        }
        issued(client, grant.userId(), accessScopes, GrantTypes.AUTHORIZATION_CODE);
        return ok(token, idToken, refreshToken);
    }

    /** Writes {@code token.issued}; an agent's tokens also carry the agent, so its trail is complete. */
    private void issued(Client client, UUID userId, List<String> scopes, String grantType) {
        audit.record(AuditEvent.of(AuditEventType.TOKEN_ISSUED)
                .withUser(userId)
                .withAgent(agents.agentOf(client.getId()).map(Agent::getId).orElse(null), client.getId())
                .withScopes(scopes)
                .withDetails(Map.of("grant_type", grantType)));
    }

    /**
     * PKCE at the token endpoint. The code itself records whether it was issued with a challenge; this never
     * guesses. A code with a challenge needs the matching verifier. A code without one (an app with "Require PKCE"
     * off, see {@link AuthorizeRequestValidator}) is accepted only when no verifier is sent (OAuth 2.1, Section
     * 4.1.3: a verifier without a challenge means someone stripped the challenge, a downgrade), the app is still a
     * confidential app without "Require PKCE", and the code carries a nonce.
     */
    private static boolean proofMatches(AuthorizationCode code, Client client, String codeVerifier) {
        if (code.codeChallenge() != null) {
            return Pkce.verify(codeVerifier, code.codeChallenge());
        }
        return codeVerifier == null && client.isConfidential() && !client.requiresPkce() && code.nonce() != null;
    }

    private ResponseEntity<?> refreshTokenGrant(Client client, MultiValueMap<String, String> form) {
        String refreshToken = form.getFirst("refresh_token");
        if (refreshToken == null || refreshToken.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "refresh_token is required");
        }
        String askedResource = form.getFirst("resource");
        String resource = null;
        if (askedResource != null && !askedResource.isEmpty()) {
            Optional<Api> api = resources.find(askedResource);
            if (api.isEmpty()) {
                return error(HttpStatus.BAD_REQUEST, "invalid_target", "Unknown resource");
            }
            resource = api.get().uri();
        }
        // Chosen first, so the new refresh token row remembers the access token issued with it (a revoked family
        // then stops that access token too).
        String accessTokenJti = UUID.randomUUID().toString();
        return switch (refreshTokens.rotate(refreshToken, client, scopes(form), resource, accessTokenJti)) {
            // RFC 6749, Section 6: asking for more than the token holds is invalid_scope; every other refusal
            // gets the same invalid_grant text.
            case Rejected rejected when rejected.reason() == Reason.SCOPE_EXCEEDED ->
                    error(HttpStatus.BAD_REQUEST, "invalid_scope", "The requested scope is not allowed");
            case Rejected rejected when rejected.reason() == Reason.WRONG_RESOURCE ->
                    error(HttpStatus.BAD_REQUEST, "invalid_target", "resource must be the API this login is for");
            case Rejected rejected -> error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_REFRESH_TOKEN);
            case Rotated rotated -> {
                RefreshToken row = rotated.row();
                List<String> accessScopes = forFamilyApi(row, rotated.accessTokenScopes());
                if (accessScopes.isEmpty()) {
                    yield error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_REFRESH_TOKEN);
                }
                AccessToken token = tokens.issueAccessToken(row.getUserId().toString(), client.getId(),
                        accessScopes, row.getAuthTime(), row.getResource(), accessTokenJti);
                // No ID token on refresh (OIDC Core 12.2 says "MAY"); the app got one at login.
                issued(client, row.getUserId(), accessScopes, GrantTypes.REFRESH_TOKEN);
                yield ok(token, null, rotated.newToken());
            }
        };
    }

    /**
     * For a family bound to an API: only the scopes that API (still) accepts, without the login scopes. The client
     * did not ask for anything new here, so nothing is refused; an API that accepts none of them any more ends with
     * an empty list (the refresh is then refused).
     */
    private List<String> forFamilyApi(RefreshToken row, List<String> scopes) {
        if (row.getResource() == null) {
            return scopes;
        }
        return resources.find(row.getResource())
                .map(api -> scopes.stream().filter(api.scopes()::contains).toList())
                .orElse(List.of());
    }

    private ResponseEntity<?> clientCredentialsGrant(Client client, MultiValueMap<String, String> form) {
        if (!client.isConfidential()) {
            // A public client cannot prove who it is, so it cannot get a token for itself.
            return error(HttpStatus.BAD_REQUEST, "unauthorized_client",
                    "Only confidential clients may use client_credentials");
        }
        Set<String> requested = scopes(form);
        Optional<Agent> agent = agents.agentOf(client.getId());
        if (agent.isPresent() && !agents.mayAct(agent.get())) {
            // Suspended since the client logged in a moment ago: the same answer as from the next request on.
            return error(HttpStatus.UNAUTHORIZED, "invalid_client", "Client authentication failed");
        }
        // RFC 8707: a machine token may be for one API; an agent only for one of its own APIs.
        Optional<Api> api = Optional.empty();
        String askedResource = form.getFirst("resource");
        if (askedResource != null && !askedResource.isEmpty()) {
            api = resources.find(askedResource)
                    .filter(found -> agent.map(a -> a.allowsResource(found.uri())).orElse(true));
            if (api.isEmpty()) {
                return error(HttpStatus.BAD_REQUEST, "invalid_target", "This client may not get tokens for that"
                        + " resource");
            }
        }
        // An agent acting as itself never gets its risky scopes: each risky action needs the user's own approval
        // (CIBA), and a token for the agent alone would skip it.
        List<String> risky = agent.map(Agent::getRiskyScopes).orElse(List.of());
        List<String> granted;
        if (requested.isEmpty()) {
            // No scope asked for: everything the client is allowed, except the scopes that mean "a person".
            granted = client.getAllowedScopes().stream()
                    .filter(scope -> !ScopeDescriptions.USER_ONLY.contains(scope))
                    .filter(scope -> !risky.contains(scope)).toList();
        } else {
            boolean allowed = client.getAllowedScopes().containsAll(requested)
                    && requested.stream().noneMatch(ScopeDescriptions.USER_ONLY::contains)
                    && requested.stream().noneMatch(risky::contains);
            if (!allowed) {
                return error(HttpStatus.BAD_REQUEST, "invalid_scope", "The requested scope is not allowed");
            }
            granted = client.getAllowedScopes().stream().filter(requested::contains).toList();
        }
        if (api.isPresent()) {
            if (requested.isEmpty()) {
                // Nothing asked: everything above that the API accepts.
                granted = granted.stream().filter(api.get().scopes()::contains).toList();
            }
            switch (ApiScopes.limit(api.get(), granted)) {
                case ApiScopes.Result.Refused refused -> {
                    return error(HttpStatus.BAD_REQUEST, refused.error(), refused.description());
                }
                case ApiScopes.Result.Granted forApi -> granted = forApi.scopes();
            }
        }
        // sub = the program itself; no auth_time, no refresh token (RFC 6749, Section 4.4.3), no ID token.
        AccessToken token = tokens.issueMachineToken(client.getId(), granted, api.map(Api::uri).orElse(null),
                agent.orElse(null));
        issued(client, null, granted, GrantTypes.CLIENT_CREDENTIALS);
        return ok(token, null, null);
    }

    private static Set<String> scopes(MultiValueMap<String, String> form) {
        return ScopeDescriptions.split(form.getFirst("scope"));
    }

    private static ResponseEntity<?> ok(AccessToken token, String idToken, String refreshToken) {
        return OAuthResponses.ok(
                new TokenResponse(token.value(), "Bearer", token.expiresIn(), token.scope(), idToken, refreshToken));
    }

    /**
     * RFC 6749, Section 5.1, plus {@code id_token} when {@code openid} was granted (OIDC Core 3.1.3.3) and
     * {@code refresh_token} when the client may refresh. Absent fields are not sent.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TokenResponse(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") long expiresIn,
            @JsonProperty("scope") String scope,
            @JsonProperty("id_token") String idToken,
            @JsonProperty("refresh_token") String refreshToken) {

        @Override
        public String toString() {
            return "TokenResponse[tokenType=" + tokenType + ", expiresIn=" + expiresIn + ", scope=" + scope + "]";
        }
    }
}
