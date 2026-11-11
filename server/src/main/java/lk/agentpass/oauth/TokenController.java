package lk.agentpass.oauth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.oauth.ClientAuthentication.Authenticated;
import lk.agentpass.oauth.ClientAuthentication.Failed;
import lk.agentpass.oauth.RefreshResult.Rejected;
import lk.agentpass.oauth.RefreshResult.Rotated;
import lk.agentpass.oauth.RefreshTokenService.IssuedRefreshToken;
import lk.agentpass.oauth.TokenService.AccessToken;
import org.springframework.http.CacheControl;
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
 * {@code POST /token} (RFC 6749, Section 3.2) with three grants:
 * <ul>
 *   <li>{@code authorization_code} (+ PKCE): the app swaps a one-time code for tokens;</li>
 *   <li>{@code refresh_token}: the app swaps its refresh token for new tokens (FR-05);</li>
 *   <li>{@code client_credentials}: a program gets a token for itself, no person involved (FR-06).</li>
 * </ul>
 * The client is always checked first, then whether it may use the grant, then the grant itself.
 *
 * <p>Answers follow OAuth, not the RFC 9457 format of the page API: errors are
 * {@code {"error": "...", "error_description": "..."}}, and every answer carries {@code Cache-Control: no-store}.
 * Descriptions are fixed texts, never parts of the request.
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
    private final AuthorizationCodeStore codes;
    private final TokenService tokens;
    private final RefreshTokenService refreshTokens;
    private final UserRepository users;

    public TokenController(ClientAuthenticator clientAuthenticator, AuthorizationCodeStore codes,
            TokenService tokens, RefreshTokenService refreshTokens, UserRepository users) {
        this.clientAuthenticator = clientAuthenticator;
        this.codes = codes;
        this.tokens = tokens;
        this.refreshTokens = refreshTokens;
        this.users = users;
    }

    @PostMapping(path = "/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<?> token(@RequestBody MultiValueMap<String, String> form,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletRequest request) {
        // Secrets and codes in a URL end up in logs and browser history (OAuth 2.1, Section 3.2).
        if (request.getQueryString() != null) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "Send the parameters in the request body");
        }
        Optional<String> repeated = form.entrySet().stream()
                .filter(entry -> entry.getValue().size() > 1).map(Map.Entry::getKey).findFirst();
        if (repeated.isPresent()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "A parameter is repeated");
        }
        String grantType = form.getFirst("grant_type");
        if (grantType == null || grantType.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "grant_type is missing");
        }

        Client client;
        switch (clientAuthenticator.authenticate(authorization, form)) {
            case Failed failed -> {
                return clientError(failed);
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
        return switch (grantType) {
            case GrantTypes.AUTHORIZATION_CODE -> authorizationCodeGrant(client, form);
            case GrantTypes.REFRESH_TOKEN -> refreshTokenGrant(client, form);
            case GrantTypes.CLIENT_CREDENTIALS -> clientCredentialsGrant(client, form);
            default -> throw new IllegalStateException("unreachable: " + grantType);
        };
    }

    private ResponseEntity<?> authorizationCodeGrant(Client client, MultiValueMap<String, String> form) {
        String code = form.getFirst("code");
        String redirectUri = form.getFirst("redirect_uri");
        String codeVerifier = form.getFirst("code_verifier");
        if (code == null || code.isEmpty() || redirectUri == null || codeVerifier == null) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request",
                    "code, redirect_uri and code_verifier are required");
        }
        if (!CODE_VERIFIER.matcher(codeVerifier).matches()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "code_verifier is malformed");
        }

        // Read and delete in one step: whatever happens next, this code can never be tried again.
        // TODO(day 14): on a reused code, revoke the tokens issued from it (RFC 6749, Section 4.1.2).
        // That needs a "used code" marker kept for the code's lifetime.
        Optional<AuthorizationCode> saved = codes.consume(code);
        if (saved.isEmpty()
                || !saved.get().clientId().equals(client.getId())
                || !saved.get().redirectUri().equals(redirectUri)
                || !Pkce.verify(codeVerifier, saved.get().codeChallenge())) {
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_CODE);
        }
        AuthorizationCode grant = saved.get();

        // The user may have been deleted in the seconds since the code was issued.
        Optional<User> user = users.findById(grant.userId());
        if (user.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_CODE);
        }

        AccessToken token = tokens.issueAccessToken(grant);
        String idToken = grant.scopes().contains(ScopeDescriptions.OPENID)
                ? tokens.issueIdToken(grant, user.get(), token.value())
                : null;
        String refreshToken = null;
        if (client.getGrantTypes().contains(GrantTypes.REFRESH_TOKEN)) {
            IssuedRefreshToken issued = refreshTokens.issue(grant.userId(), client.getId(), grant.scopes(),
                    grant.authTime());
            refreshToken = issued.token();
        }
        return ok(token, idToken, refreshToken);
    }

    private ResponseEntity<?> refreshTokenGrant(Client client, MultiValueMap<String, String> form) {
        String refreshToken = form.getFirst("refresh_token");
        if (refreshToken == null || refreshToken.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "refresh_token is required");
        }
        return switch (refreshTokens.rotate(refreshToken, client, scopes(form))) {
            case Rejected rejected -> error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_REFRESH_TOKEN);
            case Rotated rotated -> {
                RefreshToken row = rotated.row();
                AccessToken token = tokens.issueAccessToken(row.getUserId().toString(), client.getId(),
                        rotated.accessTokenScopes(), row.getAuthTime());
                // No ID token on refresh (OIDC Core 12.2 says "MAY"); the app got one at login.
                yield ok(token, null, rotated.newToken());
            }
        };
    }

    private ResponseEntity<?> clientCredentialsGrant(Client client, MultiValueMap<String, String> form) {
        if (!client.isConfidential()) {
            // A public client cannot prove who it is, so it cannot get a token for itself.
            return error(HttpStatus.BAD_REQUEST, "unauthorized_client",
                    "Only confidential clients may use client_credentials");
        }
        Set<String> requested = scopes(form);
        List<String> granted;
        if (requested.isEmpty()) {
            // No scope asked for: everything the client is allowed, except the scopes that mean "a person".
            granted = client.getAllowedScopes().stream()
                    .filter(scope -> !ScopeDescriptions.USER_ONLY.contains(scope)).toList();
        } else {
            boolean allowed = client.getAllowedScopes().containsAll(requested)
                    && requested.stream().noneMatch(ScopeDescriptions.USER_ONLY::contains);
            if (!allowed) {
                return error(HttpStatus.BAD_REQUEST, "invalid_scope", "The requested scope is not allowed");
            }
            granted = client.getAllowedScopes().stream().filter(requested::contains).toList();
        }
        // sub = the program itself; no auth_time, no refresh token (RFC 6749, Section 4.4.3), no ID token.
        AccessToken token = tokens.issueAccessToken(client.getId(), client.getId(), granted, null);
        return ok(token, null, null);
    }

    private static Set<String> scopes(MultiValueMap<String, String> form) {
        String scope = form.getFirst("scope");
        if (scope == null) {
            return Set.of();
        }
        Set<String> scopes = new LinkedHashSet<>();
        Arrays.stream(scope.split(" ")).filter(part -> !part.isEmpty()).forEach(scopes::add);
        return scopes;
    }

    private static ResponseEntity<?> ok(AccessToken token, String idToken, String refreshToken) {
        return noStore(ResponseEntity.ok()).body(
                new TokenResponse(token.value(), "Bearer", token.expiresIn(), token.scope(), idToken, refreshToken));
    }

    private static ResponseEntity<?> clientError(Failed failed) {
        if (!"invalid_client".equals(failed.error())) {
            return error(HttpStatus.BAD_REQUEST, failed.error(), failed.description());
        }
        ResponseEntity.BodyBuilder builder = noStore(ResponseEntity.status(HttpStatus.UNAUTHORIZED));
        if (failed.usedBasic()) {
            builder.header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"agentpass\"");
        }
        return builder.body(new OAuthError(failed.error(), failed.description()));
    }

    private static ResponseEntity<?> error(HttpStatus status, String error, String description) {
        return noStore(ResponseEntity.status(status)).body(new OAuthError(error, description));
    }

    private static ResponseEntity.BodyBuilder noStore(ResponseEntity.BodyBuilder builder) {
        return builder
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.PRAGMA, "no-cache");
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

    /** RFC 6749, Section 5.2. */
    record OAuthError(
            @JsonProperty("error") String error,
            @JsonProperty("error_description") String errorDescription) {
    }
}
