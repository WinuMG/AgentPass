package lk.agentpass.oauth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.oauth.ClientAuthentication.Authenticated;
import lk.agentpass.oauth.ClientAuthentication.Failed;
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
 * {@code POST /token} (RFC 6749, Section 3.2): the app's server swaps a one-time code for an access token.
 * Today only {@code grant_type=authorization_code} (with PKCE).
 *
 * <p>Answers follow OAuth, not the RFC 9457 format of the page API: errors are
 * {@code {"error": "...", "error_description": "..."}}, and every answer carries {@code Cache-Control: no-store}.
 * Descriptions are fixed texts, never parts of the request.
 */
@RestController
public class TokenController {

    static final String INVALID_GRANT = "The code is invalid, expired, already used, or was issued for another"
            + " client, redirect_uri or code_verifier";

    /** RFC 7636, Section 4.1. */
    private static final Pattern CODE_VERIFIER = Pattern.compile("[A-Za-z0-9._~-]{43,128}");

    private final ClientAuthenticator clientAuthenticator;
    private final AuthorizationCodeStore codes;
    private final TokenService tokens;
    private final UserRepository users;

    public TokenController(ClientAuthenticator clientAuthenticator, AuthorizationCodeStore codes,
            TokenService tokens, UserRepository users) {
        this.clientAuthenticator = clientAuthenticator;
        this.codes = codes;
        this.tokens = tokens;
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
        if (!AuthorizeRequestValidator.AUTHORIZATION_CODE.equals(grantType)) {
            return error(HttpStatus.BAD_REQUEST, "unsupported_grant_type", "Only authorization_code is supported");
        }

        Client client;
        switch (clientAuthenticator.authenticate(authorization, form)) {
            case Failed failed -> {
                return clientError(failed);
            }
            case Authenticated authenticated -> client = authenticated.client();
        }
        if (!client.getGrantTypes().contains(AuthorizeRequestValidator.AUTHORIZATION_CODE)) {
            return error(HttpStatus.BAD_REQUEST, "unauthorized_client",
                    "This client may not use the authorization code grant");
        }
        return authorizationCodeGrant(client, form);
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
        // TODO(refresh tokens): on a reused code, revoke the tokens issued from it (RFC 6749, Section 4.1.2).
        // That needs a "used code" marker kept for the code's lifetime.
        Optional<AuthorizationCode> saved = codes.consume(code);
        if (saved.isEmpty()
                || !saved.get().clientId().equals(client.getId())
                || !saved.get().redirectUri().equals(redirectUri)
                || !Pkce.verify(codeVerifier, saved.get().codeChallenge())) {
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_GRANT);
        }

        // The user may have been deleted in the seconds since the code was issued.
        Optional<User> user = users.findById(saved.get().userId());
        if (user.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", INVALID_GRANT);
        }

        AccessToken token = tokens.issueAccessToken(saved.get());
        String idToken = saved.get().scopes().contains(ScopeDescriptions.OPENID)
                ? tokens.issueIdToken(saved.get(), user.get(), token.value())
                : null;
        return noStore(ResponseEntity.ok())
                .body(new TokenResponse(token.value(), "Bearer", token.expiresIn(), token.scope(), idToken));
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

    /** RFC 6749, Section 5.1, plus {@code id_token} when {@code openid} was granted (OIDC Core 3.1.3.3). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TokenResponse(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") long expiresIn,
            @JsonProperty("scope") String scope,
            @JsonProperty("id_token") String idToken) {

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
